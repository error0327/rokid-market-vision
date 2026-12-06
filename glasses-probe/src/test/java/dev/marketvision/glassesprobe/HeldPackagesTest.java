package dev.marketvision.glassesprobe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class HeldPackagesTest {
    private static final String CODE = "3017620422003";

    @Test
    public void recognizesOneReadableFrameWithFingersAroundThePackage() {
        var filter = new HeldPackages();
        var item = product(1, 0, CODE, point(.36, .46));
        var around = new HeldPackages.Grip("left", point(.20, .64), point(.27, .57),
            point(.29, .47), List.of(point(.48, .49)));

        var found = filter.observe(List.of(around), List.of(item), 100);

        assertEquals(1, found.size());
        assertEquals("Sample Pack 1", found.get(0).region().title());
        assertEquals(CODE, found.get(0).code());
    }

    @Test
    public void readsOneBarcodeBetweenTheFingersWithoutAnObjectBox() {
        var filter = new HeldPackages();
        var box = new PackageRegions.Box(.28, .25, .49, .58);
        var barcode = new HeldPackages.Candidate(PackageRegions.region(box, List.of(), null),
            box.center(), CODE, box.center());
        var around = new HeldPackages.Grip("left", point(.20, .64), point(.27, .57),
            point(.29, .47), List.of(point(.48, .49)));

        assertEquals(CODE, filter.observe(List.of(around), List.of(barcode), 100).get(0).code());
    }

    @Test
    public void ignoresShelfProductsAndAdsWithoutAGrip() {
        var filter = new HeldPackages();
        var shelf = product(1, 0, CODE, point(.36, .46));
        var ad = product(2, .32, null, null);

        assertTrue(filter.observe(List.of(), List.of(shelf, ad), 100).isEmpty());
        assertTrue(filter.observe(List.of(), List.of(shelf, ad), 400).isEmpty());
    }

    @Test
    public void aHandPassingOverAStationaryProductDoesNotConfirmIt() {
        var filter = new HeldPackages();
        var shelf = product(1, 0, CODE, point(.36, .46));

        filter.observe(List.of(grip("left", 0)), List.of(shelf), 100);
        assertTrue(filter.observe(List.of(grip("left", .035)), List.of(shelf), 400).isEmpty());
    }

    @Test
    public void rejectsApparentMotionSharedByTheGroceriesAndTheBackground() {
        var filter = new HeldPackages();
        var first = List.of(product(1, 0, CODE, point(.36, .46)), product(2, .32, null, null),
            product(3, .53, null, null));
        var panned = List.of(product(1, .035, CODE, point(.395, .46)), product(2, .355, null, null),
            product(3, .565, null, null));

        filter.observe(List.of(grip("left", 0)), first, 100);
        assertTrue(filter.observe(List.of(grip("left", .035)), panned, 400).isEmpty());
    }

    @Test
    public void admitsAProductAndBarcodeThatMoveWithTheGrip() {
        var filter = new HeldPackages();
        assertTrue(filter.observe(List.of(grip("left", 0)),
            List.of(product(1, 0, CODE, point(.36, .46))), 100).isEmpty());

        var found = filter.observe(List.of(grip("left", .035)),
            List.of(product(1, .035, CODE, point(.395, .46)), product(2, .36, null, null)), 410);

        assertEquals(1, found.size());
        assertEquals(CODE, found.get(0).code());
    }

    @Test
    public void holdsTheProductButDoesNotReadAStationaryBarcodeBehindIt() {
        var filter = new HeldPackages();
        filter.observe(List.of(grip("left", 0)), List.of(product(1, 0, CODE, point(.36, .46))), 100);

        var found = filter.observe(List.of(grip("left", .035)),
            List.of(product(1, .035, CODE, point(.36, .46))), 400);

        assertEquals(1, found.size());
        assertNull(found.get(0).code());
    }

    @Test
    public void allowsLaterBarcodeEvidenceWhenPackagingWasReadFirst() {
        var filter = new HeldPackages();
        filter.observe(List.of(grip("left", 0)), List.of(product(1, 0, null, null)), 100);
        var first = filter.observe(List.of(grip("left", .035)),
            List.of(product(1, .035, null, null)), 400).get(0);
        filter.observe(List.of(grip("left", .05)),
            List.of(product(1, .05, CODE, point(.41, .46))), 600);
        var next = filter.observe(List.of(grip("left", .08)),
            List.of(product(1, .08, CODE, point(.44, .46))), 800).get(0);

        assertEquals(first.region().detectorId(), next.region().detectorId());
        assertEquals(CODE, next.code());
    }

    @Test
    public void keepsTwoCardSlotsWhenProductsCrossAndOneHandIsBrieflyObscured() {
        var filter = new HeldPackages();
        var tracks = new PackageTracks();
        var cards = new ProductCards();
        filter.observe(List.of(grip("left", 0), grip("right", .42)),
            List.of(product(1, 0, null, null), product(2, .42, null, null)), 100);
        var found = filter.observe(List.of(grip("left", .035), grip("right", .46)),
            List.of(product(1, .035, null, null), product(2, .46, null, null)), 400);
        tracks.observe(found.stream().map(HeldPackages.Detection::region).toList(), 400, true);
        tracks.visible().forEach(track -> cards.show(track, 400, 20_000));
        assertEquals(List.of("Sample Pack 1", "Sample Pack 2"), cards.visible().stream()
            .map(slot -> slot.track().title()).toList());

        tracks.observe(List.of(), 550, true);
        var crossed = filter.observe(List.of(grip("left", .47), grip("right", .03)),
            List.of(product(1, .47, null, null), product(2, .03, null, null)), 750);
        tracks.observe(crossed.stream().map(HeldPackages.Detection::region).toList(), 750, true);
        tracks.visible().forEach(track -> cards.show(track, 750, 20_000));

        assertEquals(List.of("Sample Pack 2", "Sample Pack 1"), tracks.visible().stream()
            .map(PackageTracks.Track::title).toList());
        assertEquals(List.of("Sample Pack 1", "Sample Pack 2"), cards.visible().stream()
            .map(slot -> slot.track().title()).toList());
    }

    @Test
    public void acceptsBarcodeEvidenceWithoutAnObjectDetector() {
        var filter = new HeldPackages();
        var a = new PackageRegions.Box(.28, .25, .49, .58);
        var b = new PackageRegions.Box(.315, .25, .525, .58);
        var first = new HeldPackages.Candidate(PackageRegions.region(a, List.of(), null),
            a.center(), CODE, a.center());
        var second = new HeldPackages.Candidate(PackageRegions.region(b, List.of(), null),
            b.center(), CODE, b.center());

        filter.observe(List.of(grip("left", 0)), List.of(first), 100);

        assertEquals(CODE, filter.observe(List.of(grip("left", .035)), List.of(second), 400).get(0).code());
    }

    @Test
    public void retainsARecognizedPackageDuringAnOcrOnlyHandoff() {
        var filter = new HeldPackages();
        var a = product(null, 0, null, null);
        var b = product(null, .035, null, null);
        filter.observe(List.of(grip("left", 0)), List.of(a), 100);
        var held = filter.observe(List.of(grip("left", .035)), List.of(b), 400).get(0);

        var handedOff = filter.observe(List.of(grip("right", .035)), List.of(b), 600).get(0);

        assertEquals(held.region().detectorId(), handedOff.region().detectorId());
    }

    private static HeldPackages.Grip grip(String hand, double x) {
        return new HeldPackages.Grip(hand, point(.14 + x, .60), point(.22 + x, .56),
            point(.29 + x, .49), List.of(point(.34 + x, .50)));
    }

    private static HeldPackages.Candidate product(Integer id, double x, String code, HudCalibration.Point barcode) {
        var box = new PackageRegions.Box(.28 + x, .25, .49 + x, .58);
        String name = id == null ? "Oat drink" : "Sample Pack " + id;
        var region = new PackageRegions.Region(box, name, List.of(name), id, List.of());
        return new HeldPackages.Candidate(region, box.center(), code, barcode);
    }

    private static HudCalibration.Point point(double x, double y) {
        return new HudCalibration.Point(x, y);
    }
}
