package dev.marketvision.glassesprobe;

import java.nio.ByteBuffer;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import dev.marketvision.link.HotspotOffer;
import org.junit.Test;

import static org.junit.Assert.*;

public class PairingCameraFrameTest {
    @Test
    public void decodesPhoneOfferFromCameraLuminanceIncludingInvertedContrast() throws Exception {
        var hotspot = new HotspotOffer.Hotspot("MarketQA", "TestPassword", false, 43210, "A".repeat(43));
        var offer = new HotspotOffer(hotspot, "B".repeat(43));
        var code = new QRCodeWriter().encode(offer.encode(), BarcodeFormat.QR_CODE, 139, 139);
        int width = 640;
        int height = 480;
        byte[] pixels = new byte[width * height];
        java.util.Arrays.fill(pixels, (byte) 230);
        for (int row = 0; row < code.getHeight(); row++) {
            for (int column = 0; column < code.getWidth(); column++) {
                pixels[(row + 103) * width + column + 251] = (byte) (code.get(column, row) ? 20 : 230);
            }
        }
        assertEquals(offer, PairingQrDecoder.decode(pixels, width, height));
        for (int i = 0; i < pixels.length; i++) pixels[i] = (byte) ~pixels[i];
        assertEquals(offer, PairingQrDecoder.decode(pixels, width, height));
    }

    @Test
    public void previewShowsCenterCropFromPaddedCameraRows() {
        ByteBuffer padded = ByteBuffer.wrap(new byte[] {1, 20, 40, 2, 0, 3, 60, 80, 4, 0});
        int[] preview = new int[4];
        PairingCameraFrame.preview(padded, 5, 1, 4, 2, 0, preview, 2);
        assertArrayEquals(gray(20, 40, 60, 80), preview);
    }

    @Test
    public void previewUsesCameraRotationAndPixelStride() {
        ByteBuffer interleaved = ByteBuffer.wrap(new byte[] {20, 0, 40, 0, 60, 0, 80, 0});
        int[] preview = new int[4];
        PairingCameraFrame.preview(interleaved, 4, 2, 2, 2, 90, preview, 2);
        assertArrayEquals(gray(60, 20, 80, 40), preview);
        PairingCameraFrame.preview(interleaved, 4, 2, 2, 2, 180, preview, 2);
        assertArrayEquals(gray(80, 60, 40, 20), preview);
        PairingCameraFrame.preview(interleaved, 4, 2, 2, 2, 270, preview, 2);
        assertArrayEquals(gray(40, 80, 20, 60), preview);
    }

    private static int[] gray(int... values) {
        for (int i = 0; i < values.length; i++) values[i] = 0xff000000 | values[i] * 0x010101;
        return values;
    }
}
