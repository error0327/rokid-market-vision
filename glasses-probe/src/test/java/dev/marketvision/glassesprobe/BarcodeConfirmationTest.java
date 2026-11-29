package dev.marketvision.glassesprobe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Map;
import org.junit.Test;

public class BarcodeConfirmationTest {
    private static final String CODE = "7290000072753";
    private static final String OTHER = "7290000100128";
    private static final BarcodeProbeAnalyzer.Observation LEFT = reading(CODE, .35);
    private static final BarcodeProbeAnalyzer.Observation RIGHT = reading(CODE, .65);

    @Test
    public void confirmsNewPositionAfterOneMissedDecode() {
        var confirmation = new BarcodeProbeAnalyzer.Confirmation();
        assertNull(confirmation.observe(Map.of(CODE, LEFT), 0).single());
        assertNull(confirmation.observe(Map.of(), 100).single());
        assertEquals(RIGHT, confirmation.observe(Map.of(CODE, RIGHT), 200).single());
    }

    @Test
    public void requiresNewEvidenceAfterGapAndDoesNotReuseOtherBarcode() {
        var confirmation = new BarcodeProbeAnalyzer.Confirmation();
        confirmation.observe(Map.of(CODE, LEFT), 0);
        assertNull(confirmation.observe(Map.of(CODE, RIGHT), 700).single());
        assertNull(confirmation.observe(Map.of(OTHER, reading(OTHER, .65)), 725).single());
        assertEquals(0, confirmation.observe(Map.of(), 750).confirmed().size());
    }

    private static BarcodeProbeAnalyzer.Observation reading(String code, double x) {
        return new BarcodeProbeAnalyzer.Observation(code, new HudCalibration.Point(x, .5));
    }
}
