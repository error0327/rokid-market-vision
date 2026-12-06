package dev.marketvision.link;

/** A one-use QR offer. The caller serializes access and supplies monotonic time. */
public final class LocalPairing {
    private final String code;
    private final String token;
    private final long expiresAt;
    private boolean issued;
    private boolean confirmed;

    public LocalPairing(String code, String token, long expiresAt) {
        this.code = code;
        this.token = token;
        this.expiresAt = expiresAt;
    }

    public String redeem(String supplied, long now) {
        if (confirmed || now >= expiresAt || !HotspotOffer.matches(code, supplied)) return null;
        issued = true;
        return token;
    }

    public boolean confirm(String supplied, long now) {
        if (!issued || !HotspotOffer.matches(token, supplied) || (!confirmed && now >= expiresAt)) return false;
        confirmed = true;
        return true;
    }

    public boolean authorizes(String supplied) {
        return confirmed && HotspotOffer.matches(token, supplied);
    }

    public boolean confirmed() {
        return confirmed;
    }
}
