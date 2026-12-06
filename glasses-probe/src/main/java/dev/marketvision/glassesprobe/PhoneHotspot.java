package dev.marketvision.glassesprobe;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Handler;
import dev.marketvision.link.HotspotOffer;
import dev.marketvision.link.RelayProtocol;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.function.Consumer;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class PhoneHotspot implements AutoCloseable {
    private record Endpoint(Network network, InetAddress address) {}

    private final ConnectivityManager connectivity;
    private final Handler handler;
    private final HotspotOffer.Hotspot hotspot;
    private final SSLSocketFactory tls;
    private volatile Endpoint endpoint;
    private ConnectivityManager.NetworkCallback request;

    PhoneHotspot(Context context, Handler handler, HotspotOffer.Hotspot hotspot) throws GeneralSecurityException {
        connectivity = context.getSystemService(ConnectivityManager.class);
        this.handler = handler;
        this.hotspot = hotspot;
        var sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, new TrustManager[]{new PhoneTrust(hotspot.pin())}, null);
        tls = sslContext.getSocketFactory();
    }

    void connect(Consumer<Boolean> ready) {
        var wifi = new WifiNetworkSpecifier.Builder().setSsid(hotspot.ssid());
        if (hotspot.wpa3()) wifi.setWpa3Passphrase(hotspot.passphrase());
        else wifi.setWpa2Passphrase(hotspot.passphrase());
        var networkRequest = new NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(wifi.build()).build();
        var callback = new ConnectivityManager.NetworkCallback() {
            private boolean connected;

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                if (request != this) return;
                InetAddress phone = properties.getDhcpServerAddress();
                if (phone == null) {
                    for (RouteInfo route : properties.getRoutes()) {
                        if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
                            phone = route.getGateway();
                            break;
                        }
                    }
                }
                if (phone == null) return;
                endpoint = new Endpoint(network, phone);
                if (!connected) {
                    connected = true;
                    handler.removeCallbacksAndMessages(this);
                    ready.accept(true);
                }
            }

            @Override
            public void onUnavailable() {
                if (request != this) return;
                close();
                ready.accept(false);
            }

            @Override
            public void onLost(Network network) {
                Endpoint previous = endpoint;
                if (request == this && previous != null && previous.network().equals(network)) endpoint = null;
            }
        };
        request = callback;
        try {
            connectivity.requestNetwork(networkRequest, callback, handler);
            handler.postDelayed(callback::onUnavailable, callback, 45_000);
        } catch (RuntimeException error) {
            request = null;
            throw error;
        }
    }

    RelayProtocol.Response exchange(RelayProtocol.Request message) throws IOException {
        var connected = endpoint;
        if (connected == null) throw new IOException("Phone hotspot unavailable");
        try (Socket socket = connected.network().getSocketFactory().createSocket()) {
            socket.connect(new InetSocketAddress(connected.address(), hotspot.port()), 3_000);
            try (var secure = (SSLSocket) tls.createSocket(socket, connected.address().getHostAddress(),
                    hotspot.port(), true)) {
                secure.setSoTimeout(message.pairing() ? 40_000 : 20_000);
                secure.startHandshake();
                message.write(secure.getOutputStream());
                return RelayProtocol.Response.read(secure.getInputStream());
            }
        }
    }

    @Override
    public void close() {
        var current = request;
        request = null;
        endpoint = null;
        if (current != null) {
            handler.removeCallbacksAndMessages(current);
            try {
                connectivity.unregisterNetworkCallback(current);
            } catch (IllegalArgumentException ignored) {
                // Android can release the callback when the user denies the join request.
            }
        }
    }

    private static final class PhoneTrust implements X509TrustManager {
        private final String pin;

        PhoneTrust(String pin) {
            this.pin = pin;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] certificates, String auth) throws CertificateException {
            if (certificates == null || certificates.length == 0) throw new CertificateException("Phone certificate missing");
            try {
                byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(certificates[0].getEncoded());
                if (!HotspotOffer.matches(pin, HotspotOffer.encodeBytes(fingerprint))) {
                    throw new CertificateException("Phone certificate changed");
                }
            } catch (GeneralSecurityException error) {
                throw new CertificateException("Unable to authenticate phone", error);
            }
        }

        @Override
        public void checkClientTrusted(X509Certificate[] certificates, String auth) throws CertificateException {
            throw new CertificateException("Client certificates unsupported");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
