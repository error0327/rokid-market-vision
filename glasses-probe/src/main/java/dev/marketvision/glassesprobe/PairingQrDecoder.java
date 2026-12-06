package dev.marketvision.glassesprobe;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import dev.marketvision.link.HotspotOffer;
import java.util.Map;

final class PairingQrDecoder {
    private static final Map<DecodeHintType, Boolean> HINTS = Map.of(DecodeHintType.TRY_HARDER, true);

    private PairingQrDecoder() {}

    static HotspotOffer decode(byte[] luma, int width, int height) {
        var source = new PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false);
        var offer = decode(new BinaryBitmap(new HybridBinarizer(source)));
        return offer == null ? decode(new BinaryBitmap(new HybridBinarizer(source.invert()))) : offer;
    }

    private static HotspotOffer decode(BinaryBitmap image) {
        try {
            return HotspotOffer.parse(new QRCodeReader().decode(image, HINTS).getText());
        } catch (NotFoundException | com.google.zxing.ChecksumException | com.google.zxing.FormatException ignored) {
            return null;
        }
    }
}
