package dev.marketvision.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductTracksTest {
    private val first = BarcodeAnchor("72940754", AnchorBounds(.2f, .3f, .4f, .5f))
    private val second = BarcodeAnchor("7290000072753", AnchorBounds(.6f, .3f, .8f, .5f))

    @Test
    fun twoCodesMoveIndependentlyAndDisappearAfterMisses() {
        val tracks = ProductTracks()
        val original = tracks.update(listOf(first, second), 0)
        assertEquals(2, original.size)
        val moved = tracks.update(listOf(first.copy(bounds = first.bounds.copy(left = .3f, right = .5f)), second), 80)
        assertTrue(moved.getValue(first.key).bounds.left > original.getValue(first.key).bounds.left)
        assertEquals(original.getValue(second.key), moved.getValue(second.key))
        assertEquals(2, tracks.update(emptyList(), 150).size)
        assertTrue(tracks.update(emptyList(), 600).isEmpty())
    }

    @Test
    fun paddedAliasesShareOneTrackAndFarJumpSnapsToNewLocation() {
        val tracks = ProductTracks()
        tracks.update(listOf(first), 10)
        val other = first.copy(code = "0000072940754", bounds = AnchorBounds(.7f, .3f, .85f, .5f))
        val updated = tracks.update(listOf(other), 20)
        assertEquals(setOf(first.key), updated.keys)
        assertEquals(other.bounds, updated.getValue(first.key).bounds)
    }

    @Test
    fun boundedLabelsAvoidOverlapAndStayInViewport() {
        val bounds = AnchorBounds(.03f, .05f, .25f, .15f)
        val first = placeLabel(bounds, 180, 64, 480, 398)
        val next = placeLabel(bounds, 180, 64, 480, 398, first)
        assertTrue(first.left >= 0 && next.left >= 0)
        assertTrue(first.bottom <= 398 && next.bottom <= 398)
        assertTrue(first.right <= 480 && next.right <= 480)
        assertTrue(!first.overlaps(next))
    }
}
