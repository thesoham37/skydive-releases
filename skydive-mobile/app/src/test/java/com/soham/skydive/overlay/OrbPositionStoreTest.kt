package com.soham.skydive.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbPositionStoreTest {

    @Test
    fun computeSafeBounds_respectsSystemBarsAndImeInset() {
        val insets = SystemInsetsPx(
            left = 12,
            top = 80,
            right = 20,
            bottom = 120,
            imeBottom = 720,
        )
        val bounds = OrbPositionStore.computeSafeBounds(
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            orbSizePx = 160,
            insets = insets,
            marginPx = 24,
        )

        assertEquals(36, bounds.minX) // 12 + 24
        assertEquals(104, bounds.minY) // 80 + 24
        assertEquals(876, bounds.maxX) // 1080 - (20 + 24) - 160
        assertEquals(1496, bounds.maxY) // 2400 - (max(120,720) + 24) - 160
    }

    @Test
    fun computeSafeBounds_tinyScreenNeverProducesInvertedBounds() {
        val bounds = OrbPositionStore.computeSafeBounds(
            screenWidthPx = 100,
            screenHeightPx = 100,
            orbSizePx = 200,
            insets = SystemInsetsPx(left = 20, top = 30, right = 20, bottom = 30),
            marginPx = 10,
        )

        assertEquals(bounds.minX, bounds.maxX)
        assertEquals(bounds.minY, bounds.maxY)
        assertEquals(0, bounds.widthSpan)
        assertEquals(0, bounds.heightSpan)
    }

    @Test
    fun clamp_restrictsCoordinatesToSafeBounds() {
        val bounds = OrbBounds(minX = 24, minY = 100, maxX = 880, maxY = 1900)
        assertEquals(OrbPositionPx(24, 100), OrbPositionStore.clamp(-50, -10, bounds))
        assertEquals(OrbPositionPx(880, 1900), OrbPositionStore.clamp(1200, 2600, bounds))
        assertEquals(OrbPositionPx(400, 750), OrbPositionStore.clamp(400, 750, bounds))
    }

    @Test
    fun snapToEdge_snapsLeftOrRightAndClampsY() {
        val bounds = OrbBounds(minX = 20, minY = 80, maxX = 900, maxY = 2000)

        val leftResult = OrbPositionStore.snapToEdge(x = 300, y = 20, bounds = bounds)
        assertEquals(SnapEdge.LEFT, leftResult.edge)
        assertEquals(OrbPositionPx(20, 80), leftResult.position)

        val rightResult = OrbPositionStore.snapToEdge(x = 600, y = 2500, bounds = bounds)
        assertEquals(SnapEdge.RIGHT, rightResult.edge)
        assertEquals(OrbPositionPx(900, 2000), rightResult.position)

        // Exact midpoint breaks ties deterministically to LEFT
        val midResult = OrbPositionStore.snapToEdge(x = 460, y = 1000, bounds = bounds)
        assertEquals(SnapEdge.LEFT, midResult.edge)
        assertEquals(20, midResult.position.x)
    }

    @Test
    fun fractionRoundTrip_preservesNormalizedPositionAcrossScreenSizes() {
        val phoneBounds = OrbPositionStore.computeSafeBounds(
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            orbSizePx = 160,
            insets = SystemInsetsPx(top = 80, bottom = 120),
            marginPx = 24,
        )
        val original = OrbPositionPx(x = phoneBounds.maxX, y = phoneBounds.minY + (phoneBounds.heightSpan * 0.42f).toInt())
        val fraction = OrbPositionStore.toFraction(original, phoneBounds)
        val restored = OrbPositionStore.fromFraction(fraction, phoneBounds)

        assertEquals(original.x, restored.x)
        assertTrue(kotlin.math.abs(original.y - restored.y) <= 1)

        // Restoring on a rotated/tablet layout keeps orb inside new safe bounds and snapped to right edge.
        val tabletBounds = OrbPositionStore.computeSafeBounds(
            screenWidthPx = 2560,
            screenHeightPx = 1600,
            orbSizePx = 160,
            insets = SystemInsetsPx(top = 60, bottom = 80),
            marginPx = 24,
        )
        val snappedTablet = OrbPositionStore.fromFractionAndSnap(fraction, tabletBounds)
        assertEquals(SnapEdge.RIGHT, snappedTablet.edge)
        assertEquals(tabletBounds.maxX, snappedTablet.position.x)
        assertTrue(snappedTablet.position.y in tabletBounds.minY..tabletBounds.maxY)
    }

    @Test
    fun fromFraction_handlesOutOfRangeAndNaNValuesSafely() {
        val bounds = OrbBounds(minX = 24, minY = 96, maxX = 896, maxY = 2000)

        assertEquals(
            OrbPositionPx(bounds.minX, bounds.minY),
            OrbPositionStore.fromFraction(OrbPositionFraction(-1.2f, -0.5f), bounds),
        )
        assertEquals(
            OrbPositionPx(bounds.maxX, bounds.maxY),
            OrbPositionStore.fromFraction(OrbPositionFraction(3.0f, 1.9f), bounds),
        )

        val nanPos = OrbPositionStore.fromFraction(OrbPositionFraction(Float.NaN, Float.POSITIVE_INFINITY), bounds)
        assertTrue(nanPos.x in bounds.minX..bounds.maxX)
        assertTrue(nanPos.y in bounds.minY..bounds.maxY)
    }

    @Test
    fun toFraction_zeroSpanBoundsReturnsZeroWithoutNaN() {
        val collapsed = OrbBounds(minX = 50, minY = 50, maxX = 50, maxY = 50)
        val fraction = OrbPositionStore.toFraction(OrbPositionPx(50, 50), collapsed)
        assertEquals(0f, fraction.xFraction, 0f)
        assertEquals(0f, fraction.yFraction, 0f)
    }
}
