package dev.marketvision.app

import kotlin.math.abs
import kotlin.math.roundToInt

internal data class AnchorBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f
    val area get() = (right - left) * (bottom - top)

    fun follow(next: AnchorBounds): AnchorBounds {
        if (abs(next.centerX - centerX) > .18f || abs(next.centerY - centerY) > .18f) return next
        fun smooth(old: Float, current: Float) = old + (current - old) * .72f
        return AnchorBounds(
            smooth(left, next.left), smooth(top, next.top),
            smooth(right, next.right), smooth(bottom, next.bottom),
        )
    }
}

internal data class BarcodeAnchor(val code: String, val bounds: AnchorBounds) {
    val key get() = code.padStart(14, '0')
}

internal class ProductTracks {
    private data class Track(val anchor: BarcodeAnchor, val seenAt: Long)
    private val tracks = mutableMapOf<String, Track>()

    fun update(detections: List<BarcodeAnchor>, now: Long): Map<String, BarcodeAnchor> {
        removeExpired(now)
        val visible = detections.sortedByDescending { it.bounds.area }.distinctBy { it.key }.take(2)
        for (anchor in visible) {
            val previous = tracks[anchor.key]?.anchor
            val bounds = previous?.bounds?.follow(anchor.bounds) ?: anchor.bounds
            tracks[anchor.key] = Track(anchor.copy(bounds = bounds), now)
        }
        // Keep a track through short decode gaps, while giving current observations priority.
        val kept = (visible.map { it.key } + tracks.keys).distinct().take(2)
        tracks.keys.retainAll(kept.toSet())
        return snapshot()
    }

    fun expire(now: Long): Map<String, BarcodeAnchor> {
        removeExpired(now)
        return snapshot()
    }

    private fun snapshot() = tracks.mapValues { it.value.anchor }

    private fun removeExpired(now: Long) {
        tracks.values.removeAll { now - it.seenAt >= 350 }
    }
}

internal data class LabelBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun overlaps(other: LabelBounds) =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top
}

internal fun placeLabel(
    anchor: AnchorBounds,
    width: Int,
    height: Int,
    viewportWidth: Int,
    viewportHeight: Int,
    occupied: LabelBounds? = null,
): LabelBounds {
    val padding = (viewportWidth * .02f).roundToInt()
    val center = (anchor.centerX * viewportWidth).roundToInt()
    val above = (anchor.top * viewportHeight).roundToInt() - height - padding
    val below = (anchor.bottom * viewportHeight).roundToInt() + padding
    val x = center - width / 2
    val maxX = (viewportWidth - width).coerceAtLeast(0)
    val maxY = (viewportHeight - height).coerceAtLeast(0)
    fun box(left: Int, top: Int): LabelBounds {
        val safeX = left.coerceIn(0, maxX)
        val safeY = top.coerceIn(0, maxY)
        return LabelBounds(safeX, safeY, safeX + width, safeY + height)
    }

    val besideOther = occupied?.let {
        listOf(it.right + padding, it.left - width - padding)
            .sortedBy { offset -> abs(offset - x) }
            .flatMap { offset -> listOf(offset to above, offset to below) }
    }.orEmpty()
    val candidates = listOf(x to above, x to below) + besideOther + listOf(
        (anchor.right * viewportWidth).roundToInt() + padding to above,
        (anchor.left * viewportWidth).roundToInt() - padding - width to above,
        0 to maxY, maxX to maxY, 0 to 0, maxX to 0,
    )
    return candidates.asSequence()
        .filter { (_, top) -> top in 0..maxY }
        .map { (left, top) -> box(left, top) }
        .firstOrNull { occupied == null || !it.overlaps(occupied) }
        ?: box(x, if (above >= 0) above else below)
}
