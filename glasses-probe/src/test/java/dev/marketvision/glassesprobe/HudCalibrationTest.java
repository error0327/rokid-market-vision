package dev.marketvision.glassesprobe;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;

public class HudCalibrationTest {
    private static final HudCalibration.Geometry GEOMETRY =
        new HudCalibration.Geometry(640, 480, 90, 480, 398);
    private static final HudCalibration.Point CENTER = new HudCalibration.Point(.46, .58);
    private static final HudCalibration.Point RIGHT = new HudCalibration.Point(.61, .57);
    private static final HudCalibration.Point UPPER = new HudCalibration.Point(.45, .43);

    @Test
    public void fitsMeasuredAnchorsAndFollowsMotionBetweenThem() {
        HudCalibration calibration = HudCalibration.fit(GEOMETRY, List.of(CENTER, RIGHT, UPPER));
        assertNotNull(calibration);
        assertPoint(HudCalibration.TARGETS.get(0), calibration.map(CENTER));
        assertPoint(HudCalibration.TARGETS.get(1), calibration.map(RIGHT));
        assertPoint(HudCalibration.TARGETS.get(2), calibration.map(UPPER));

        HudCalibration.Point halfway = new HudCalibration.Point(.535, .575);
        HudCalibration.Point target0 = HudCalibration.TARGETS.get(0);
        HudCalibration.Point target1 = HudCalibration.TARGETS.get(1);
        assertPoint(new HudCalibration.Point((target0.x() + target1.x()) / 2, target0.y()), calibration.map(halfway));
    }

    @Test
    public void rejectsUnmovedAndCollinearTargets() {
        assertNull(HudCalibration.fit(GEOMETRY, List.of(CENTER, CENTER, UPPER)));
        assertNull(HudCalibration.fit(GEOMETRY, List.of(CENTER, RIGHT, new HudCalibration.Point(.76, .56))));
    }

    @Test
    public void savedMappingRoundTripsAndRequiresSameGeometry() {
        HudCalibration calibration = HudCalibration.fit(GEOMETRY, List.of(CENTER, RIGHT, UPPER));
        HudCalibration restored = HudCalibration.decode(calibration.encode());
        assertNotNull(restored);
        assertPoint(calibration.map(UPPER), restored.map(UPPER));
        assertTrue(restored.geometry().equals(GEOMETRY));
        assertFalse(restored.geometry().equals(new HudCalibration.Geometry(640, 480, 0, 480, 398)));
        assertFalse(restored.geometry().equals(new HudCalibration.Geometry(640, 480, 90, 480, 640)));
        assertNull(HudCalibration.decode("broken"));
        assertNull(HudCalibration.decode(calibration.encode().replace("0.", "NaN.")));
    }

    private static void assertPoint(HudCalibration.Point expected, HudCalibration.Point actual) {
        assertEquals(expected.x(), actual.x(), 1e-8);
        assertEquals(expected.y(), actual.y(), 1e-8);
    }
}
