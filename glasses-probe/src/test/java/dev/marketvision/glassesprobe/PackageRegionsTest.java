package dev.marketvision.glassesprobe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class PackageRegionsTest {
    @Test
    public void groupsEachLabelWithoutWaitingForACatalogMatch() {
        var regions = PackageRegions.find(List.of(
            line("BABY", .13, .40, .27, .46),
            line("King", .17, .47, .33, .57),
            line("Xiaomi", .66, .20, .75, .23),
            line("212W HyperCharge Power Bank 25000", .65, .24, .89, .27)), List.of());

        assertEquals(2, regions.size());
        assertTrue(regions.get(0).queries().contains("BABY King"));
        assertTrue(regions.get(1).queries().contains("Xiaomi 212W HyperCharge Power Bank 25000"));
        assertTrue(regions.get(0).bounds().center().x() < regions.get(1).bounds().center().x());
    }

    @Test
    public void exposesSeparateBoxesWhenOnlyOneHasReadableText() {
        var regions = PackageRegions.find(List.of(line("A readable name", .20, .30, .40, .34)),
            List.of(new PackageRegions.Proposal(new PackageRegions.Box(.10, .20, .50, .65), 3),
                    new PackageRegions.Proposal(new PackageRegions.Box(.58, .19, .88, .71), 4)));
        assertEquals(2, regions.size());
        assertEquals("A readable name", regions.get(0).title());
        assertEquals(Integer.valueOf(3), regions.get(0).detectorId());
        assertTrue(regions.get(1).queries().isEmpty());
    }

    private static PackageRegions.Line line(String text, double left, double top, double right, double bottom) {
        return new PackageRegions.Line(text, new PackageRegions.Box(left, top, right, bottom));
    }
}
