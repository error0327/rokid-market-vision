package dev.marketvision.glassesprobe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

import java.util.List;
import org.junit.Test;

public class PackageTracksTest {
    private static final PackageRegions.Box LEFT = new PackageRegions.Box(.10, .20, .40, .65);
    private static final PackageRegions.Box RIGHT = new PackageRegions.Box(.60, .20, .90, .65);

    @Test
    public void sendsAUsableNameToLookupFromOneReadableSample() {
        var tracks = new PackageTracks();
        tracks.observe(List.of(read(3, LEFT, "Oat drink")), 100, true);

        assertEquals("Oat drink", tracks.visible().get(0).query().title());
    }

    @Test
    public void keepsTimedCardsAfterCameraTracksGoAwayAndRoutesLateResultsByProduct() {
        var tracks = new PackageTracks();
        var cards = new ProductCards();
        tracks.observe(List.of(read(3, LEFT, "Oat drink")), 100, true);
        var first = tracks.visible().get(0);
        cards.show(first, 100, 20_000);
        tracks.expire(8_100);

        tracks.observe(List.of(read(5, LEFT, "Dark chocolate")), 9_000, true);
        var second = tracks.visible().get(0);
        cards.show(second, 9_000, 20_000);
        cards.resolve(new LensMarket.SceneCard(first.id(), "72940754", "Oat drink", 0, null));

        assertEquals(List.of(0, 1), cards.visible().stream().map(ProductCards.Slot::position).toList());
        assertEquals("72940754", cards.visible().get(0).track().code());
        assertNull(cards.visible().get(1).track().code());
        cards.show(first, 19_900, 20_000);
        cards.expire(20_100);
        cards.show(first, 20_101, 20_000);
        assertEquals(List.of(second), cards.visible().stream().map(ProductCards.Slot::track).toList());
    }

    @Test
    public void replacesTheOldestCardWhenAThirdProductArrives() {
        var tracks = new PackageTracks();
        var cards = new ProductCards();
        tracks.observe(List.of(read(3, LEFT, "Oat drink"), read(5, RIGHT, "Dark chocolate")), 100, true);
        var first = tracks.visible().get(0);
        var second = tracks.visible().get(1);
        cards.show(first, 100, 20_000);
        cards.show(second, 100, 20_000);

        tracks.observe(List.of(read(9, LEFT, "Orange juice"), read(5, RIGHT, "Dark chocolate")), 200, true);
        var third = tracks.visible().get(0);
        cards.show(third, 200, 20_000);
        cards.resolve(new LensMarket.SceneCard(first.id(), "72940754", "Oat drink", 0, null));

        assertEquals(List.of(third, second), cards.visible().stream().map(ProductCards.Slot::track).toList());
        assertNull(third.code());
    }

    @Test
    public void keepsAnItemWhenItsOutlineMovesAndSuccessiveReadsSeeDifferentWords() {
        var tracks = new PackageTracks();
        tracks.observe(List.of(read(7, LEFT, "BABY")), 100, true);
        long id = tracks.visible().get(0).id();

        tracks.observe(List.of(read(7, RIGHT, "King")), 800, true);
        tracks.observe(List.of(read(7, RIGHT, "")), 1_500, true);
        tracks.observe(List.of(read(7, RIGHT, "baby")), 2_800, true);

        assertEquals(1, tracks.visible().size());
        var track = tracks.visible().get(0);
        assertEquals(id, track.id());
        assertEquals(RIGHT, track.bounds());
        assertEquals("BABY", track.title());
        assertEquals(List.of("BABY", "King"), track.readings());
    }

    @Test
    public void combinesNearbyTextFragmentsWhenTheObjectDetectorIsUnavailable() {
        var tracks = new PackageTracks();
        var brand = new PackageRegions.Box(.15, .27, .39, .40);
        var size = new PackageRegions.Box(.17, .43, .36, .55);
        tracks.observe(List.of(read(null, brand, "Oat drink")), 100, true);
        long id = tracks.visible().get(0).id();

        tracks.observe(List.of(read(null, size, "One litre")), 800, true);

        assertEquals(1, tracks.visible().size());
        assertEquals(id, tracks.visible().get(0).id());
        assertEquals(List.of("Oat drink", "One litre"), tracks.visible().get(0).readings());
    }

    @Test
    public void waitsForSlowCameraSamplesBeforeDiscardingAnItem() {
        var tracks = new PackageTracks();
        tracks.observe(List.of(read(null, LEFT, "BABY")), 100, true);
        long id = tracks.visible().get(0).id();
        tracks.expire(2_600);
        tracks.observe(List.of(read(null, LEFT, "King")), 3_800, true);

        assertEquals(id, tracks.visible().get(0).id());
        assertEquals(List.of("BABY", "King"), tracks.visible().get(0).readings());
    }

    @Test
    public void leavesTwoPackagesSeparateWhenTheirPositionsSwap() {
        var tracks = new PackageTracks();
        tracks.observe(List.of(read(3, LEFT, "Oat drink"), read(5, RIGHT, "Dark chocolate")), 100, true);
        tracks.observe(List.of(read(5, LEFT, "70% cocoa"), read(3, RIGHT, "One litre")), 800, true);

        assertEquals(List.of("Dark chocolate", "70% cocoa"), tracks.visible().get(0).readings());
        assertEquals(List.of("Oat drink", "One litre"), tracks.visible().get(1).readings());
    }

    @Test
    public void keepsNeighboringTextOnlyPackagesSeparate() {
        var tracks = new PackageTracks();
        tracks.observe(List.of(read(null, LEFT, "Oat drink"), read(null, RIGHT, "Dark chocolate")), 100, true);
        long left = tracks.visible().get(0).id();
        long right = tracks.visible().get(1).id();
        tracks.observe(List.of(read(null, RIGHT, "70% cocoa"), read(null, LEFT, "One litre")), 800, true);

        assertEquals(left, tracks.visible().get(0).id());
        assertEquals(right, tracks.visible().get(1).id());
        assertEquals(List.of("Oat drink", "One litre"), tracks.visible().get(0).readings());
        assertEquals(List.of("Dark chocolate", "70% cocoa"), tracks.visible().get(1).readings());
    }

    @Test
    public void ignoresALateLookupWhenAnotherPackageReplacesTheOriginal() {
        var tracks = new PackageTracks();
        var cards = new ProductCards();
        tracks.observe(List.of(read(3, LEFT, "Oat drink")), 100, true);
        var first = tracks.visible().get(0);
        cards.show(first, 100, 20_000);
        tracks.observe(List.of(read(5, LEFT, "Dark chocolate")), 800, true);
        cards.show(tracks.visible().get(0), 800, 20_000);

        cards.resolve(new LensMarket.SceneCard(first.id(), "72940754", "Oat drink", 0, null));

        assertEquals(1, tracks.visible().size());
        assertNotEquals(first.id(), tracks.visible().get(0).id());
        assertEquals(List.of("Dark chocolate"), tracks.visible().get(0).readings());
        assertNull(tracks.visible().get(0).code());
    }

    @Test
    public void keepsVerifiedIdentityThroughUnreadableFramesUntilTheItemLeaves() {
        var tracks = new PackageTracks();
        tracks.observe(List.of(read(3, LEFT, "Oat drink")), 100, true);
        var card = tracks.visible().get(0);
        card.resolve(new LensMarket.SceneCard(card.id(), "72940754", "Oat drink", 0, null));
        tracks.observe(List.of(read(3, LEFT, "")), 1_500, true);
        card.resolve(new LensMarket.SceneCard(card.id(), "3017620422003", "Other", 0, null));
        tracks.observe(List.of(), 2_200, true);
        tracks.observe(List.of(), 2_900, true);
        tracks.expire(3_800);

        assertEquals("72940754", tracks.visible().get(0).code());
        tracks.expire(4_000);
        assertEquals(List.of(), tracks.visible());
    }

    @Test
    public void addsABarcodeToTheSameTrackAndStartsFreshWhenItReadsADifferentBarcode() {
        var tracks = new PackageTracks();
        tracks.observe(List.of(read(3, LEFT, "Oat drink")), 100, true);
        var before = tracks.visible().get(0);
        var point = LEFT.center();
        tracks.confirmBarcodes(List.of(new BarcodeProbeAnalyzer.Observation("72940754", point)), 200, true);

        assertEquals(before.id(), tracks.visible().get(0).id());
        assertEquals(List.of("Oat drink"), tracks.visible().get(0).readings());
        assertEquals("72940754", tracks.visible().get(0).code());

        tracks.confirmBarcodes(List.of(new BarcodeProbeAnalyzer.Observation("3017620422003", point)), 1_000, true);
        assertNotEquals(before.id(), tracks.visible().get(0).id());
        assertEquals(List.of(), tracks.visible().get(0).readings());
        assertEquals("3017620422003", tracks.visible().get(0).code());
    }

    @Test
    public void doesNotAssignAnAmbiguousBarcodeToAPackage() {
        var tracks = new PackageTracks();
        tracks.observe(List.of(read(3, LEFT, "Oat drink")), 100, true);
        tracks.confirmBarcodes(List.of(new BarcodeProbeAnalyzer.Observation("72940754", LEFT.center()),
            new BarcodeProbeAnalyzer.Observation("3017620422003", LEFT.center())), 200, true);

        assertNull(tracks.visible().get(0).code());
    }

    private static PackageRegions.Region read(Integer detectorId, PackageRegions.Box box, String text) {
        return new PackageRegions.Region(box, text, text.isBlank() ? List.of() : List.of(text), detectorId,
            text.isBlank() ? List.of() : List.of(text));
    }
}
