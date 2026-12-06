package dev.marketvision.link;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

public record HotspotOffer(Hotspot hotspot, String code) {
    private static final String PREFIX = "marketvision:1:";

    public HotspotOffer {
        if (!RelayProtocol.credential(code)) throw new IllegalArgumentException("Invalid pairing code");
    }

    public String encode() {
        return hotspot.encode() + "." + code;
    }

    public static HotspotOffer parse(String text) {
        if (text == null || text.length() > 400) return null;
        int separator = text.lastIndexOf('.');
        if (separator < 0) return null;
        Hotspot hotspot = Hotspot.parse(text.substring(0, separator));
        String code = text.substring(separator + 1);
        return hotspot != null && RelayProtocol.credential(code) ? new HotspotOffer(hotspot, code) : null;
    }

    @Override public String toString() { return "HotspotOffer"; }

    public record Hotspot(String ssid, String passphrase, boolean wpa3, int port, String pin) {
        public Hotspot {
            if (ssid.trim().isEmpty() || ssid.getBytes(StandardCharsets.UTF_8).length > 32
                    || ssid.indexOf('\0') != -1 || !passphrase.matches("[ -~]{8,63}")
                    || port < 1024 || port > 65535 || !RelayProtocol.credential(pin)) {
                throw new IllegalArgumentException("Invalid hotspot credentials");
            }
        }

        public String encode() {
            return PREFIX + encodeText(ssid) + "." + encodeText(passphrase) + "."
                + (wpa3 ? "3" : "2") + "." + port + "." + pin;
        }

        public static Hotspot parse(String text) {
            if (text == null || text.length() > 350 || !text.startsWith(PREFIX)) return null;
            String[] fields = text.substring(PREFIX.length()).split("\\.", -1);
            if (fields.length != 5 || (!"2".equals(fields[2]) && !"3".equals(fields[2]))) return null;
            try {
                return new Hotspot(decodeText(fields[0]), decodeText(fields[1]), "3".equals(fields[2]),
                    Integer.parseInt(fields[3]), fields[4]);
            } catch (IllegalArgumentException error) {
                return null;
            }
        }

        @Override public String toString() { return "Hotspot"; }
    }

    public static String encodeBytes(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    public static boolean matches(String expected, String actual) {
        return expected != null && actual != null && MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.US_ASCII), actual.getBytes(StandardCharsets.US_ASCII));
    }

    private static String encodeText(String value) {
        return encodeBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeText(String value) {
        byte[] bytes = Base64.getUrlDecoder().decode(value);
        String decoded = new String(bytes, StandardCharsets.UTF_8);
        if (!encodeText(decoded).equals(value)) throw new IllegalArgumentException("Invalid encoded text");
        return decoded;
    }
}
