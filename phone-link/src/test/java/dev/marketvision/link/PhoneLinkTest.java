package dev.marketvision.link;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.Assert.*;

public class PhoneLinkTest {
    private static final String PIN = "A".repeat(43);
    private static final String CODE = "B".repeat(43);

    @Test
    public void qrPairingIsConfirmedLocallyAndCannotBeReused() {
        var grant = new LocalPairing(CODE, PIN, 1000);
        assertNull(grant.redeem(PIN, 100));
        assertFalse(grant.confirm(PIN, 100));
        assertEquals(PIN, grant.redeem(CODE, 101));
        assertEquals(PIN, grant.redeem(CODE, 102));
        assertTrue(grant.confirm(PIN, 103));
        assertNull(grant.redeem(CODE, 104));
        assertTrue(grant.confirm(PIN, 1100));
        assertFalse(grant.confirm(CODE, 1100));
    }

    @Test
    public void unconfirmedLocalPairingExpires() {
        var grant = new LocalPairing(CODE, PIN, 1000);
        assertEquals(PIN, grant.redeem(CODE, 999));
        assertNull(grant.redeem(CODE, 1000));
        assertFalse(grant.confirm(PIN, 1000));
    }

    @Test
    public void qrPreservesNetworkCredentialsWithoutExposingThemInDebugStrings() {
        var hotspot = new HotspotOffer.Hotspot("Market: שוק", "pass.\\with:punctuation", false, 43210, PIN);
        var offer = new HotspotOffer(hotspot, CODE);
        assertEquals(offer, HotspotOffer.parse(offer.encode()));
        assertEquals(hotspot, HotspotOffer.Hotspot.parse(hotspot.encode()));
        assertFalse(offer.toString().contains(CODE));
        assertFalse(hotspot.toString().contains(hotspot.passphrase()));
        assertNull(HotspotOffer.parse(hotspot.encode()));
        assertNull(HotspotOffer.parse(offer.encode() + ".extra"));
        assertNull(HotspotOffer.parse("https://example.com"));
    }

    @Test
    public void relayOnlyAcceptsWearableRoutesWithExpectedMethodAndBody() {
        assertTrue(new RelayProtocol.Request("GET", "/lookup/72940754?details=false", CODE, "").wearable());
        assertTrue(new RelayProtocol.Request("POST", "/identify", CODE, "{\"names\":[]}").wearable());
        assertTrue(new RelayProtocol.Request("POST", "/activity", CODE, "{\"events\":[]}").wearable());
        assertFalse(new RelayProtocol.Request("GET", "/activity", CODE, "").wearable());
        assertFalse(new RelayProtocol.Request("POST", "/activity", "bad", "{}").wearable());
        assertFalse(new RelayProtocol.Request("GET", "/lookup/72940754?details=false&other=true", CODE, "").wearable());
        assertFalse(new RelayProtocol.Request("POST", "/pairings", CODE, "{}").wearable());
        assertFalse(new RelayProtocol.Request("GET", "/session", CODE, "{}").wearable());
        assertFalse(new RelayProtocol.Request("DELETE", "/../session", CODE, "").wearable());
        assertFalse(new RelayProtocol.Request("GET", "/session", "bad", "").wearable());
    }

    @Test
    public void relayPreservesUtf8AndSupportsResponsesLargerThanWriteUtf() throws Exception {
        var output = new ByteArrayOutputStream();
        var response = new RelayProtocol.Response(200, "معلومات".repeat(6000));
        response.write(output);
        assertEquals(response, RelayProtocol.Response.read(new ByteArrayInputStream(output.toByteArray())));
    }
}
