package com.soham.skydive.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import com.soham.skydive.R
import com.soham.skydive.session.OrbState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Lightweight, GPU-friendly custom Canvas view for the draggable 7-state SKYDIVE MOBILE orb.
 *
 * Performance & battery guarantees:
 * - Zero object allocations inside [onDraw].
 * - Continuous animation loop is strictly STOPPED in [OrbState.IDLE] and when detached/hidden.
 * - Shows the cached `R.drawable.skydive_logo` accent in [OrbState.IDLE] (with clean chevron
 *   fallback if absent) while preserving distinct rings, glyphs, and motion across all 7 states.
 */
class FloatingOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var onTap: (() -> Unit)? = null
    var onDoubleTap: (() -> Unit)? = null
    var onDragDelta: ((deltaRawX: Float, deltaRawY: Float) -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null
    var onLongPressDismiss: (() -> Unit)? = null

    private var currentState: OrbState = OrbState.IDLE
    private var animPhase: Float = 0f
    private var rmsLevel: Float = 0f

    private var animator: ValueAnimator? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    // Preallocated paints and geometry to keep onDraw allocation-free.
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val logoMatrix = Matrix()
    private var logoBitmap: Bitmap? = null
    private var logoShader: BitmapShader? = null
    private var logoLoadAttempted: Boolean = false
    private val coreHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val secondaryRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val arcRect = RectF()
    private val innerArcRect = RectF()
    private val glyphPath = Path()

    private var centerX: Float = 0f
    private var centerY: Float = 0f
    private var coreRadius: Float = 0f
    private var outerRadius: Float = 0f
    private var accentColor: Int = COLOR_SKY
    private var secondaryColor: Int = COLOR_CYAN

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressTimeoutMs: Long = ViewConfiguration.getLongPressTimeout().toLong()
    private val doubleTapTimeoutMs: Long = ViewConfiguration.getDoubleTapTimeout().toLong()
    private var downRawX: Float = 0f
    private var downRawY: Float = 0f
    private var lastRawX: Float = 0f
    private var lastRawY: Float = 0f
    private var lastTapUpTimeMs: Long = 0L
    private var isDragging: Boolean = false
    private var longPressTriggered: Boolean = false

    private val longPressRunnable = Runnable {
        if (!isDragging && isPressed) {
            longPressTriggered = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLongPressDismiss?.invoke()
        }
    }

    private val singleTapRunnable = Runnable {
        performClick()
    }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = currentState.accessibilityLabel
        setLayerType(LAYER_TYPE_HARDWARE, null)
        applyStatePalette(currentState)
    }

    fun getOrbState(): OrbState = currentState

    fun setOrbState(state: OrbState) {
        if (currentState == state) return
        currentState = state
        if (state != OrbState.LISTENING) {
            rmsLevel = 0f
        }
        contentDescription = state.accessibilityLabel
        applyStatePalette(state)
        rebuildShaders()
        updateAnimationLoop()
        invalidate()
    }

    fun setRmsLevel(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        if (abs(rmsLevel - clamped) < 0.02f) return
        rmsLevel = clamped
        if (currentState == OrbState.LISTENING) {
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        centerX = w / 2f
        centerY = h / 2f
        val minDim = min(w, h).toFloat()
        outerRadius = minDim * 0.48f
        coreRadius = minDim * 0.34f
        ringPaint.strokeWidth = maxOf(2.5f, minDim * 0.045f)
        secondaryRingPaint.strokeWidth = maxOf(2f, minDim * 0.03f)
        glyphPaint.strokeWidth = maxOf(2.5f, minDim * 0.048f)
        coreHighlightPaint.strokeWidth = maxOf(1.2f, minDim * 0.018f)
        rebuildShaders()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationLoop()
    }

    override fun onDetachedFromWindow() {
        stopAnimationLoop()
        mainHandler.removeCallbacks(longPressRunnable)
        mainHandler.removeCallbacks(singleTapRunnable)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            updateAnimationLoop()
        } else {
            stopAnimationLoop()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                isDragging = false
                longPressTriggered = false
                isPressed = true
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.postDelayed(longPressRunnable, longPressTimeoutMs)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val totalDx = event.rawX - downRawX
                val totalDy = event.rawY - downRawY
                if (!isDragging && (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop)) {
                    isDragging = true
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.removeCallbacks(singleTapRunnable)
                }
                if (isDragging) {
                    val deltaX = event.rawX - lastRawX
                    val deltaY = event.rawY - lastRawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    onDragDelta?.invoke(deltaX, deltaY)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPressRunnable)
                isPressed = false
                if (isDragging) {
                    isDragging = false
                    lastTapUpTimeMs = 0L
                    onDragEnd?.invoke()
                } else if (!longPressTriggered) {
                    val now = event.eventTime
                    val doubleTapHandler = onDoubleTap
                    if (doubleTapHandler != null && lastTapUpTimeMs > 0L && (now - lastTapUpTimeMs) <= doubleTapTimeoutMs) {
                        mainHandler.removeCallbacks(singleTapRunnable)
                        lastTapUpTimeMs = 0L
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        doubleTapHandler.invoke()
                    } else if (doubleTapHandler != null) {
                        lastTapUpTimeMs = now
                        mainHandler.removeCallbacks(singleTapRunnable)
                        mainHandler.postDelayed(singleTapRunnable, doubleTapTimeoutMs)
                    } else {
                        performClick()
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.removeCallbacks(singleTapRunnable)
                isPressed = false
                if (isDragging) {
                    isDragging = false
                    onDragEnd?.invoke()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        onTap?.invoke()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return

        val phase = animPhase
        val pulse = 0.5f + 0.5f * sin(phase * TWO_PI).toFloat()

        // 1. Soft outer aura (subtle and static in IDLE)
        val glowScale = when (currentState) {
            OrbState.IDLE -> 0.88f
            OrbState.LISTENING -> 0.90f + pulse * 0.10f + rmsLevel * 0.12f
            OrbState.THINKING -> 0.94f + pulse * 0.06f
            OrbState.EXECUTING -> 0.95f + pulse * 0.09f
            OrbState.PAUSED -> 0.88f + pulse * 0.04f
            OrbState.COMPLETED -> 0.92f + pulse * 0.07f
            OrbState.ERROR -> 0.90f + pulse * 0.10f
        }
        canvas.drawCircle(centerX, centerY, outerRadius * glowScale, glowPaint)

        // 2. State-specific outer orbital rings
        when (currentState) {
            OrbState.IDLE -> drawIdleRings(canvas)
            OrbState.LISTENING -> drawListeningRings(canvas, phase)
            OrbState.THINKING -> drawThinkingRings(canvas, phase)
            OrbState.EXECUTING -> drawExecutingRings(canvas, phase)
            OrbState.PAUSED -> drawPausedRings(canvas, pulse)
            OrbState.COMPLETED -> drawCompletedRings(canvas, pulse)
            OrbState.ERROR -> drawErrorRings(canvas, pulse)
        }

        // 3. Obsidian core disc
        val coreScale = when {
            isPressed -> 0.94f
            currentState == OrbState.LISTENING -> 0.98f + pulse * 0.04f
            currentState == OrbState.EXECUTING -> 0.98f + pulse * 0.03f
            else -> 1f
        }
        val drawnCoreRadius = coreRadius * coreScale
        canvas.drawCircle(centerX, centerY, drawnCoreRadius, corePaint)
        canvas.drawCircle(centerX, centerY, drawnCoreRadius, coreHighlightPaint)

        // 4. Clean-room inner glyph for each of the 7 states
        drawStateGlyph(canvas, drawnCoreRadius, phase)
    }

    private fun drawIdleRings(canvas: Canvas) {
        val ringR = coreRadius * 1.18f
        ringPaint.color = withAlpha(COLOR_SKY, 135)
        canvas.drawCircle(centerX, centerY, ringR, ringPaint)

        // Resting orbital satellite dot at top-right (static — no loop in IDLE).
        val angle = -Math.PI / 4.0
        val dotX = centerX + (ringR * cos(angle)).toFloat()
        val dotY = centerY + (ringR * sin(angle)).toFloat()
        dotPaint.color = COLOR_CYAN
        canvas.drawCircle(dotX, dotY, maxOf(3f, outerRadius * 0.085f), dotPaint)
    }

    private fun drawListeningRings(canvas: Canvas, phase: Float) {
        val wave1 = phase
        val wave2 = (phase + 0.5f) % 1f
        val baseR = coreRadius * 1.06f
        val maxExpand = outerRadius - baseR

        ringPaint.color = withAlpha(COLOR_SKY, ((1f - wave1) * 210f).toInt())
        canvas.drawCircle(centerX, centerY, baseR + wave1 * maxExpand, ringPaint)

        secondaryRingPaint.color = withAlpha(COLOR_CYAN, ((1f - wave2) * 190f).toInt())
        canvas.drawCircle(centerX, centerY, baseR + wave2 * maxExpand, secondaryRingPaint)
    }

    private fun drawThinkingRings(canvas: Canvas, phase: Float) {
        val r = coreRadius * 1.22f
        arcRect.set(centerX - r, centerY - r, centerX + r, centerY + r)
        val sweepStart = phase * 360f

        ringPaint.color = withAlpha(COLOR_SKY, 235)
        canvas.drawArc(arcRect, sweepStart, 110f, false, ringPaint)

        secondaryRingPaint.color = withAlpha(COLOR_INDIGO, 220)
        canvas.drawArc(arcRect, sweepStart + 180f, 95f, false, secondaryRingPaint)

        val rad = Math.toRadians((sweepStart + 110f).toDouble())
        val dotX = centerX + (r * cos(rad)).toFloat()
        val dotY = centerY + (r * sin(rad)).toFloat()
        dotPaint.color = COLOR_CYAN
        canvas.drawCircle(dotX, dotY, maxOf(3.2f, outerRadius * 0.09f), dotPaint)
    }

    private fun drawExecutingRings(canvas: Canvas, phase: Float) {
        val r = coreRadius * 1.22f
        arcRect.set(centerX - r, centerY - r, centerX + r, centerY + r)
        val baseAngle = phase * 360f

        ringPaint.color = withAlpha(COLOR_CYAN, 240)
        secondaryRingPaint.color = withAlpha(COLOR_EMERALD, 225)
        for (i in 0 until 3) {
            val start = baseAngle + i * 120f
            val paint = if (i == 0) secondaryRingPaint else ringPaint
            canvas.drawArc(arcRect, start, 68f, false, paint)
        }
    }

    private fun drawPausedRings(canvas: Canvas, pulse: Float) {
        val r = coreRadius * 1.18f
        ringPaint.color = withAlpha(COLOR_AMBER, (170 + pulse * 60).toInt())
        canvas.drawCircle(centerX, centerY, r, ringPaint)
    }

    private fun drawCompletedRings(canvas: Canvas, pulse: Float) {
        val r = coreRadius * (1.16f + pulse * 0.05f)
        ringPaint.color = withAlpha(COLOR_EMERALD, (195 + pulse * 55).toInt())
        canvas.drawCircle(centerX, centerY, r, ringPaint)
    }

    private fun drawErrorRings(canvas: Canvas, pulse: Float) {
        val r = coreRadius * (1.16f + pulse * 0.06f)
        ringPaint.color = withAlpha(COLOR_CORAL, (185 + pulse * 65).toInt())
        canvas.drawCircle(centerX, centerY, r, ringPaint)
    }

    private fun drawStateGlyph(canvas: Canvas, radius: Float, phase: Float) {
        glyphPaint.color = accentColor
        when (currentState) {
            OrbState.IDLE -> {
                val shader = logoShader
                if (shader != null) {
                    canvas.drawCircle(centerX, centerY, radius * 0.90f, logoPaint)
                } else {
                    val w = radius * 0.42f
                    val h = radius * 0.28f
                    glyphPath.reset()
                    glyphPath.moveTo(centerX - w, centerY + h * 0.45f)
                    glyphPath.lineTo(centerX, centerY - h * 0.9f)
                    glyphPath.lineTo(centerX + w, centerY + h * 0.45f)
                    canvas.drawPath(glyphPath, glyphPaint)

                    dotPaint.color = secondaryColor
                    canvas.drawCircle(centerX, centerY + h * 0.85f, maxOf(2.4f, radius * 0.11f), dotPaint)
                }
            }

            OrbState.THINKING -> {
                // Clean-room orbital dive chevron pointing upward-forward inside the spinning arcs.
                val w = radius * 0.42f
                val h = radius * 0.28f
                glyphPath.reset()
                glyphPath.moveTo(centerX - w, centerY + h * 0.45f)
                glyphPath.lineTo(centerX, centerY - h * 0.9f)
                glyphPath.lineTo(centerX + w, centerY + h * 0.45f)
                canvas.drawPath(glyphPath, glyphPaint)

                dotPaint.color = secondaryColor
                canvas.drawCircle(centerX, centerY + h * 0.85f, maxOf(2.4f, radius * 0.11f), dotPaint)
            }

            OrbState.LISTENING -> {
                // 3 balanced vertical waveform bars
                val barGap = radius * 0.28f
                val b1 = radius * (0.20f + 0.22f * abs(sin(phase * TWO_PI)).toFloat())
                val b2 = radius * (0.32f + 0.26f * abs(sin((phase + 0.25f) * TWO_PI)).toFloat())
                val b3 = radius * (0.20f + 0.22f * abs(sin((phase + 0.5f) * TWO_PI)).toFloat())
                canvas.drawLine(centerX - barGap, centerY - b1, centerX - barGap, centerY + b1, glyphPaint)
                canvas.drawLine(centerX, centerY - b2, centerX, centerY + b2, glyphPaint)
                canvas.drawLine(centerX + barGap, centerY - b3, centerX + barGap, centerY + b3, glyphPaint)
            }

            OrbState.EXECUTING -> {
                // Crisp double dive-arrow signifying active task execution
                val w = radius * 0.36f
                val h = radius * 0.26f
                glyphPaint.color = COLOR_EMERALD
                glyphPath.reset()
                glyphPath.moveTo(centerX - w, centerY + h * 0.15f)
                glyphPath.lineTo(centerX, centerY - h * 0.8f)
                glyphPath.lineTo(centerX + w, centerY + h * 0.15f)
                glyphPath.moveTo(centerX - w * 0.72f, centerY + h * 0.95f)
                glyphPath.lineTo(centerX, centerY + h * 0.18f)
                glyphPath.lineTo(centerX + w * 0.72f, centerY + h * 0.95f)
                canvas.drawPath(glyphPath, glyphPaint)
            }

            OrbState.PAUSED -> {
                val dx = radius * 0.22f
                val dy = radius * 0.34f
                canvas.drawLine(centerX - dx, centerY - dy, centerX - dx, centerY + dy, glyphPaint)
                canvas.drawLine(centerX + dx, centerY - dy, centerX + dx, centerY + dy, glyphPaint)
            }

            OrbState.COMPLETED -> {
                val s = radius * 0.38f
                glyphPath.reset()
                glyphPath.moveTo(centerX - s * 0.95f, centerY + s * 0.05f)
                glyphPath.lineTo(centerX - s * 0.20f, centerY + s * 0.78f)
                glyphPath.lineTo(centerX + s * 0.98f, centerY - s * 0.65f)
                canvas.drawPath(glyphPath, glyphPaint)
            }

            OrbState.ERROR -> {
                val top = centerY - radius * 0.40f
                val mid = centerY + radius * 0.12f
                canvas.drawLine(centerX, top, centerX, mid, glyphPaint)
                dotPaint.color = COLOR_CORAL
                canvas.drawCircle(centerX, centerY + radius * 0.38f, maxOf(2.6f, radius * 0.11f), dotPaint)
            }
        }
    }

    private fun applyStatePalette(state: OrbState) {
        when (state) {
            OrbState.IDLE -> {
                accentColor = COLOR_SKY
                secondaryColor = COLOR_CYAN
            }
            OrbState.LISTENING -> {
                accentColor = COLOR_CYAN
                secondaryColor = COLOR_SKY
            }
            OrbState.THINKING -> {
                accentColor = COLOR_SKY
                secondaryColor = COLOR_INDIGO
            }
            OrbState.EXECUTING -> {
                accentColor = COLOR_EMERALD
                secondaryColor = COLOR_CYAN
            }
            OrbState.PAUSED -> {
                accentColor = COLOR_AMBER
                secondaryColor = COLOR_AMBER
            }
            OrbState.COMPLETED -> {
                accentColor = COLOR_EMERALD
                secondaryColor = COLOR_EMERALD
            }
            OrbState.ERROR -> {
                accentColor = COLOR_CORAL
                secondaryColor = COLOR_CORAL
            }
        }
        coreHighlightPaint.color = withAlpha(accentColor, 175)
        innerArcRect.setEmpty()
    }

    private fun rebuildShaders() {
        if (width <= 0 || height <= 0 || outerRadius <= 0f || coreRadius <= 0f) return
        glowPaint.shader = RadialGradient(
            centerX,
            centerY,
            outerRadius,
            intArrayOf(
                withAlpha(accentColor, 95),
                withAlpha(accentColor, 32),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0.45f, 0.78f, 1f),
            Shader.TileMode.CLAMP,
        )
        corePaint.shader = RadialGradient(
            centerX - coreRadius * 0.25f,
            centerY - coreRadius * 0.28f,
            coreRadius * 1.4f,
            intArrayOf(COLOR_SLATE, COLOR_OBSIDIAN),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )

        if (!logoLoadAttempted) {
            logoLoadAttempted = true
            val decoded = runCatching {
                BitmapFactory.decodeResource(resources, R.drawable.skydive_logo)
            }.getOrNull()
            logoBitmap = decoded
            logoShader = decoded?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        }
        val bmp = logoBitmap
        val shader = logoShader
        if (bmp != null && shader != null && bmp.width > 0 && bmp.height > 0) {
            val targetDiameter = coreRadius * 1.80f
            val scale = targetDiameter / min(bmp.width, bmp.height).toFloat()
            val dx = centerX - (bmp.width * scale) / 2f
            val dy = centerY - (bmp.height * scale) / 2f
            logoMatrix.reset()
            logoMatrix.setScale(scale, scale)
            logoMatrix.postTranslate(dx, dy)
            shader.setLocalMatrix(logoMatrix)
            logoPaint.shader = shader
        }
    }

    private fun updateAnimationLoop() {
        val shouldAnimate = currentState != OrbState.IDLE &&
            isAttachedToWindow &&
            visibility == VISIBLE &&
            isSystemAnimationEnabled()

        if (!shouldAnimate) {
            stopAnimationLoop()
            animPhase = 0f
            invalidate()
            return
        }

        val durationMs = when (currentState) {
            OrbState.LISTENING -> 1400L
            OrbState.THINKING -> 1600L
            OrbState.EXECUTING -> 1150L
            OrbState.PAUSED -> 2600L
            OrbState.COMPLETED -> 2000L
            OrbState.ERROR -> 1500L
            OrbState.IDLE -> 0L
        }

        val existing = animator
        if (existing != null && existing.isRunning && existing.duration == durationMs) {
            return
        }

        stopAnimationLoop()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                animPhase = va.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimationLoop() {
        animator?.cancel()
        animator = null
    }

    private fun isSystemAnimationEnabled(): Boolean {
        return runCatching {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
            scale > 0f
        }.getOrDefault(true)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private companion object {
        const val TWO_PI = (Math.PI * 2.0)

        val COLOR_OBSIDIAN = Color.rgb(11, 18, 33)
        val COLOR_SLATE = Color.rgb(24, 38, 63)
        val COLOR_SKY = Color.rgb(56, 189, 248)
        val COLOR_CYAN = Color.rgb(34, 211, 238)
        val COLOR_INDIGO = Color.rgb(129, 140, 248)
        val COLOR_EMERALD = Color.rgb(16, 185, 129)
        val COLOR_AMBER = Color.rgb(245, 158, 11)
        val COLOR_CORAL = Color.rgb(239, 68, 68)
    }
}
