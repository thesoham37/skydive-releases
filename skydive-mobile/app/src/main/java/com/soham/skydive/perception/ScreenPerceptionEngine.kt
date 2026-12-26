package com.soham.skydive.perception

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.soham.skydive.R
import com.soham.skydive.capture.CapabilityDescriptor
import com.soham.skydive.capture.CapabilityStatus
import com.soham.skydive.capture.ScreenCaptureProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

enum class ScreenCaptureState {
    STOPPED,
    ACTIVE,
    PAUSED,
    ERROR,
}

data class ScreenFrameSnapshot(
    val widthPx: Int,
    val heightPx: Int,
    val capturedAtMs: Long,
    val changeScore: Float,
    val lumaFingerprint: Long,
    val bitmapCopyVolatile: Bitmap? = null,
)

data class ScreenPerceptionSnapshot(
    val state: ScreenCaptureState = ScreenCaptureState.STOPPED,
    val frameCount: Long = 0L,
    val droppedDuplicates: Long = 0L,
    val latestFrame: ScreenFrameSnapshot? = null,
    val lastError: String? = null,
    val samplingIntervalMs: Long = 1000L, // Blueprint initial goal: 1 fps adaptive
)

/**
 * Shared volatile-RAM state bridge for [ScreenCaptureService] & [ScreenPerceptionEngine].
 * Frames are NEVER written to persistent storage by default.
 */
object ScreenPerceptionBridge {
    private val _state = MutableStateFlow(ScreenPerceptionSnapshot())
    val state: StateFlow<ScreenPerceptionSnapshot> = _state.asStateFlow()

    @Volatile
    private var lastFrameMs: Long = 0L

    @Volatile
    private var lastFingerprint: Long = 0L

    fun updateState(newState: ScreenCaptureState, error: String? = null) {
        _state.value = _state.value.copy(
            state = newState,
            lastError = error,
            latestFrame = if (newState == ScreenCaptureState.STOPPED) null else _state.value.latestFrame,
        )
    }

    fun onCandidateFrame(width: Int, height: Int, lumaFingerprint: Long, bitmapVolatile: Bitmap?) {
        val now = System.currentTimeMillis()
        val snap = _state.value
        if (snap.state != ScreenCaptureState.ACTIVE) return
        if (now - lastFrameMs < snap.samplingIntervalMs) return

        val change = computeHammingRatio(lastFingerprint, lumaFingerprint)
        if (snap.frameCount > 0L && change < MIN_CHANGE_RATIO) {
            _state.value = snap.copy(droppedDuplicates = snap.droppedDuplicates + 1L)
            bitmapVolatile?.recycle()
            return
        }

        lastFrameMs = now
        lastFingerprint = lumaFingerprint
        // Release previous volatile frame immediately to stay lean on 2GB-4GB RAM phones.
        snap.latestFrame?.bitmapCopyVolatile?.let { old -> if (!old.isRecycled) old.recycle() }
        _state.value = snap.copy(
            frameCount = snap.frameCount + 1L,
            latestFrame = ScreenFrameSnapshot(
                widthPx = width,
                heightPx = height,
                capturedAtMs = now,
                changeScore = change,
                lumaFingerprint = lumaFingerprint,
                bitmapCopyVolatile = bitmapVolatile,
            ),
        )
    }

    fun clearVolatileFrame() {
        _state.value.latestFrame?.bitmapCopyVolatile?.let { old -> if (!old.isRecycled) old.recycle() }
        lastFrameMs = 0L
        lastFingerprint = 0L
        _state.value = ScreenPerceptionSnapshot()
    }

    private fun computeHammingRatio(a: Long, b: Long): Float {
        if (a == 0L && b == 0L) return 0f
        return java.lang.Long.bitCount(a xor b).toFloat() / 64f
    }

    private const val MIN_CHANGE_RATIO = 0.04f
}

/**
 * Real Android `MediaProjection`-backed Screen Perception Engine (explicit per-session OS consent).
 *
 * Security & privacy invariants:
 * - Zero hidden recording; per-session user consent required (Android 14+ one-use token compliant).
 * - Persistent visible foreground notification with Stop action while active.
 * - Releases virtual display, ImageReader, projection, and volatile RAM bitmaps immediately on stop.
 */
class ScreenPerceptionEngine(
    private val context: Context,
) : ScreenCaptureProvider {
    private val appContext = context.applicationContext

    val state: StateFlow<ScreenPerceptionSnapshot> = ScreenPerceptionBridge.state

    override val descriptor: CapabilityDescriptor
        get() = CapabilityDescriptor(
            id = "screen_capture",
            displayName = "Screen Perception (MediaProjection)",
            status = when (state.value.state) {
                ScreenCaptureState.ACTIVE -> CapabilityStatus.ACTIVE
                ScreenCaptureState.PAUSED -> CapabilityStatus.DISABLED
                ScreenCaptureState.STOPPED -> CapabilityStatus.REQUIRES_PERMISSION
                ScreenCaptureState.ERROR -> CapabilityStatus.UNAVAILABLE
            },
            detail = "Explicit per-session OS consent required. Frames stay volatile in RAM (1 fps adaptive, deduplicated).",
        )

    fun createConsentIntent(): Intent? {
        val manager = appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        return manager?.createScreenCaptureIntent()
    }

    fun startWithConsent(resultCode: Int, consentData: Intent): Boolean {
        if (resultCode != Activity.RESULT_OK) return false
        val serviceIntent = Intent(appContext, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_START
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenCaptureService.EXTRA_CONSENT_DATA, consentData)
        }
        return runCatching {
            ContextCompat.startForegroundService(appContext, serviceIntent)
            true
        }.getOrDefault(false)
    }

    fun pause() {
        val intent = Intent(appContext, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_PAUSE
        }
        runCatching { appContext.startService(intent) }
    }

    fun resume() {
        val intent = Intent(appContext, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_RESUME
        }
        runCatching { appContext.startService(intent) }
    }

    override suspend fun stop() {
        stopImmediate()
    }

    fun stopImmediate() {
        val intent = Intent(appContext, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_STOP
        }
        runCatching { appContext.stopService(intent) }
        ScreenPerceptionBridge.clearVolatileFrame()
    }
}

/**
 * Visible foreground service (`foregroundServiceType="mediaProjection"`) owning the
 * one-use Android 14/15 `MediaProjection` token, `VirtualDisplay`, and `ImageReader`.
 */
class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndRelease()
                return START_NOT_STICKY
            }

            ACTION_PAUSE -> {
                ScreenPerceptionBridge.updateState(ScreenCaptureState.PAUSED)
                updateNotification("Screen sharing paused")
                return START_NOT_STICKY
            }

            ACTION_RESUME -> {
                ScreenPerceptionBridge.updateState(ScreenCaptureState.ACTIVE)
                updateNotification("Screen sharing active (volatile RAM only)")
                return START_NOT_STICKY
            }

            ACTION_START -> {
                ensureChannel()
                startForegroundMediaProjection("Screen sharing active (volatile RAM only)")
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_CONSENT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_CONSENT_DATA)
                }
                if (resultCode != Activity.RESULT_OK || data == null) {
                    ScreenPerceptionBridge.updateState(ScreenCaptureState.ERROR, "Missing MediaProjection consent token")
                    stopAndRelease()
                    return START_NOT_STICKY
                }
                startProjection(resultCode, data)
            }
        }
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager ?: run {
            ScreenPerceptionBridge.updateState(ScreenCaptureState.ERROR, "MediaProjectionManager unavailable")
            stopAndRelease()
            return
        }

        val projection = runCatching { mpm.getMediaProjection(resultCode, data) }.getOrNull() ?: run {
            ScreenPerceptionBridge.updateState(ScreenCaptureState.ERROR, "Could not start MediaProjection")
            stopAndRelease()
            return
        }
        mediaProjection = projection

        val thread = HandlerThread("skydive-screen-capture").also { it.start() }
        captureThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler

        projection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    stopAndRelease()
                }
            },
            handler,
        )

        val dm = resources.displayMetrics
        // Adaptive downscale (max 720px wide) to minimize RAM/CPU/thermal impact on 2GB-8GB+ phones.
        val targetW = minOf(dm.widthPixels, 720).coerceAtLeast(320)
        val scale = targetW.toFloat() / dm.widthPixels.coerceAtLeast(1).toFloat()
        val targetH = (dm.heightPixels * scale).toInt().coerceAtLeast(320)

        val reader = ImageReader.newInstance(targetW, targetH, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ ir ->
            val image = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                if (ScreenPerceptionBridge.state.value.state != ScreenCaptureState.ACTIVE) return@setOnImageAvailableListener
                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * image.width
                val fullWidth = image.width + rowPadding / pixelStride.coerceAtLeast(1)

                val fp = computeLumaFingerprint(buffer, image.width, image.height, pixelStride, rowStride)
                buffer.rewind()
                val bmp = runCatching {
                    val tmp = Bitmap.createBitmap(fullWidth, image.height, Bitmap.Config.ARGB_8888)
                    tmp.copyPixelsFromBuffer(buffer)
                    val cropped = if (fullWidth != image.width) {
                        Bitmap.createBitmap(tmp, 0, 0, image.width, image.height).also { tmp.recycle() }
                    } else {
                        tmp
                    }
                    cropped
                }.getOrNull()
                ScreenPerceptionBridge.onCandidateFrame(image.width, image.height, fp, bmp)
            } finally {
                image.close()
            }
        }, handler)

        virtualDisplay = projection.createVirtualDisplay(
            "SkydiveScreenPerception",
            targetW,
            targetH,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler,
        )

        ScreenPerceptionBridge.updateState(ScreenCaptureState.ACTIVE)
    }

    private fun computeLumaFingerprint(
        buffer: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        pixelStride: Int,
        rowStride: Int,
    ): Long {
        if (width < 8 || height < 8) return 0L
        var sum = 0L
        val samples = LongArray(64)
        var idx = 0
        for (gy in 0 until 8) {
            val y = (gy * height) / 8
            for (gx in 0 until 8) {
                val x = (gx * width) / 8
                val offset = y * rowStride + x * pixelStride
                val lum = if (offset + 2 < buffer.capacity()) {
                    val r = buffer.get(offset).toInt() and 0xFF
                    val g = buffer.get(offset + 1).toInt() and 0xFF
                    val b = buffer.get(offset + 2).toInt() and 0xFF
                    (r * 299 + g * 587 + b * 114) / 1000
                } else 0
                samples[idx++] = lum.toLong()
                sum += lum
            }
        }
        val avg = sum / 64L
        var bits = 0L
        for (i in 0 until 64) {
            if (abs(samples[i] - avg) > 2 && samples[i] >= avg) {
                bits = bits or (1L shl i)
            }
        }
        return bits
    }

    private fun stopAndRelease() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
        ScreenPerceptionBridge.clearVolatileFrame()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        stopAndRelease()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Screen Perception",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Visible indicator while SKYDIVE screen capture is active"
            setShowBadge(false)
        }
        mgr.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this, 201, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("SKYDIVE Screen Sharing Active")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    private fun startForegroundMediaProjection(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    private fun updateNotification(text: String) {
        val mgr = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        mgr.notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        const val CHANNEL_ID = "skydive_screen_channel"
        const val NOTIFICATION_ID = 4102
        const val ACTION_START = "com.soham.skydive.perception.ACTION_START"
        const val ACTION_PAUSE = "com.soham.skydive.perception.ACTION_PAUSE"
        const val ACTION_RESUME = "com.soham.skydive.perception.ACTION_RESUME"
        const val ACTION_STOP = "com.soham.skydive.perception.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_CONSENT_DATA = "extra_consent_data"
    }
}
