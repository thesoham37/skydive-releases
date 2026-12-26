package com.soham.skydive.overlay

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * System bar / display cutout / IME insets in pixels.
 */
data class SystemInsetsPx(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val imeBottom: Int = 0,
)

/**
 * Safe top-left coordinate bounds for the floating orb view.
 */
data class OrbBounds(
    val minX: Int,
    val minY: Int,
    val maxX: Int,
    val maxY: Int,
) {
    val widthSpan: Int get() = max(0, maxX - minX)
    val heightSpan: Int get() = max(0, maxY - minY)
}

data class OrbPositionPx(
    val x: Int,
    val y: Int,
)

data class OrbPositionFraction(
    val xFraction: Float,
    val yFraction: Float,
)

enum class SnapEdge {
    LEFT,
    RIGHT,
}

data class SnapResult(
    val position: OrbPositionPx,
    val edge: SnapEdge,
)

/**
 * Pure math helpers for floating orb bounds clamping, edge-snapping, and fraction persistence.
 * Safe to call in plain JVM unit tests with zero Android framework dependencies.
 */
object OrbPositionStore {

    const val DEFAULT_X_FRACTION: Float = 0.88f
    const val DEFAULT_Y_FRACTION: Float = 0.65f

    fun computeSafeBounds(
        screenWidthPx: Int,
        screenHeightPx: Int,
        orbSizePx: Int,
        insets: SystemInsetsPx = SystemInsetsPx(),
        marginPx: Int = 0,
    ): OrbBounds {
        val safeMargin = max(0, marginPx)
        val safeOrbSize = max(0, orbSizePx)
        val effectiveLeft = max(0, insets.left) + safeMargin
        val effectiveTop = max(0, insets.top) + safeMargin
        val effectiveRight = max(0, insets.right) + safeMargin
        val effectiveBottom = max(max(0, insets.bottom), max(0, insets.imeBottom)) + safeMargin

        val rawMaxX = screenWidthPx - effectiveRight - safeOrbSize
        val rawMaxY = screenHeightPx - effectiveBottom - safeOrbSize

        val maxX = max(effectiveLeft, rawMaxX)
        val maxY = max(effectiveTop, rawMaxY)

        return OrbBounds(
            minX = effectiveLeft,
            minY = effectiveTop,
            maxX = maxX,
            maxY = maxY,
        )
    }

    fun clamp(
        x: Int,
        y: Int,
        bounds: OrbBounds,
    ): OrbPositionPx = OrbPositionPx(
        x = x.coerceIn(bounds.minX, bounds.maxX),
        y = y.coerceIn(bounds.minY, bounds.maxY),
    )

    fun snapToEdge(
        x: Int,
        y: Int,
        bounds: OrbBounds,
    ): SnapResult {
        val clamped = clamp(x, y, bounds)
        val distanceToLeft = clamped.x - bounds.minX
        val distanceToRight = bounds.maxX - clamped.x
        return if (distanceToLeft <= distanceToRight) {
            SnapResult(
                position = OrbPositionPx(x = bounds.minX, y = clamped.y),
                edge = SnapEdge.LEFT,
            )
        } else {
            SnapResult(
                position = OrbPositionPx(x = bounds.maxX, y = clamped.y),
                edge = SnapEdge.RIGHT,
            )
        }
    }

    fun toFraction(
        position: OrbPositionPx,
        bounds: OrbBounds,
    ): OrbPositionFraction {
        val clamped = clamp(position.x, position.y, bounds)
        val xFrac = if (bounds.widthSpan == 0) {
            0f
        } else {
            ((clamped.x - bounds.minX).toFloat() / bounds.widthSpan.toFloat()).coerceIn(0f, 1f)
        }
        val yFrac = if (bounds.heightSpan == 0) {
            0f
        } else {
            ((clamped.y - bounds.minY).toFloat() / bounds.heightSpan.toFloat()).coerceIn(0f, 1f)
        }
        return OrbPositionFraction(xFraction = xFrac, yFraction = yFrac)
    }

    fun fromFraction(
        fraction: OrbPositionFraction,
        bounds: OrbBounds,
    ): OrbPositionPx {
        val safeX = if (fraction.xFraction.isFinite()) fraction.xFraction.coerceIn(0f, 1f) else DEFAULT_X_FRACTION
        val safeY = if (fraction.yFraction.isFinite()) fraction.yFraction.coerceIn(0f, 1f) else DEFAULT_Y_FRACTION
        val x = bounds.minX + (safeX * bounds.widthSpan).roundToInt()
        val y = bounds.minY + (safeY * bounds.heightSpan).roundToInt()
        return clamp(x, y, bounds)
    }

    fun fromFractionAndSnap(
        fraction: OrbPositionFraction,
        bounds: OrbBounds,
    ): SnapResult {
        val pos = fromFraction(fraction, bounds)
        return snapToEdge(pos.x, pos.y, bounds)
    }
}
