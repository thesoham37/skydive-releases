package com.soham.skydive.overlay

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.soham.skydive.R
import com.soham.skydive.session.OrbState
import com.soham.skydive.storage.DataStoreUserPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Thread-safe bridge allowing `SessionEngine` (or any background coroutine) to publish
 * [OrbState] changes to [FloatingOrbService] and Compose UI without holding View references.
 */
object OrbStateBridge {
    private val _orbState = MutableStateFlow(OrbState.IDLE)
    val orbState: StateFlow<OrbState> = _orbState.asStateFlow()

    private val _statusText = MutableStateFlow<String?>(null)
    val statusText: StateFlow<String?> = _statusText.asStateFlow()

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    private val _stopCommandCounter = MutableStateFlow(0L)
    val stopCommandCounter: StateFlow<Long> = _stopCommandCounter.asStateFlow()

    fun updateState(state: OrbState, statusDetail: String? = null) {
        _orbState.value = state
        _statusText.value = statusDetail
        if (state != OrbState.LISTENING) {
            _rmsLevel.value = 0f
        }
    }

    fun updateRmsLevel(level: Float) {
        _rmsLevel.value = level.coerceIn(0f, 1f)
    }

    fun requestStopFromOrb() {
        _stopCommandCounter.value = _stopCommandCounter.value + 1L
    }

    internal fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
    }

    fun reset() {
        _orbState.value = OrbState.IDLE
        _statusText.value = null
        _rmsLevel.value = 0f
    }
}

/**
 * Lifecycle-safe foreground service hosting the visible, draggable 7-state [FloatingOrbView].
 *
 * Manifest requirement (to be declared inside `<application>`):
 * ```xml
 * <service
 *     android:name=".overlay.FloatingOrbService"
 *     android:enabled="true"
 *     android:exported="false"
 *     android:foregroundServiceType="specialUse">
 *     <property
 *         android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
 *         android:value="User-enabled visible floating assistant status orb with explicit dismiss control" />
 * </service>
 * ```
 */
class FloatingOrbService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var windowManager: WindowManager? = null
    private var orbView: FloatingOrbView? = null
    private var menuView: android.view.View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var snapAnimator: ValueAnimator? = null
    private var prefsRepository: DataStoreUserPreferencesRepository? = null
    private var isForegroundStarted: Boolean = false

    private val orbSizePx: Int by lazy {
        (ORB_SIZE_DP * resources.displayMetrics.density).roundToInt().coerceAtLeast(48)
    }
    private val edgeMarginPx: Int by lazy {
        (EDGE_MARGIN_DP * resources.displayMetrics.density).roundToInt()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as? WindowManager
        prefsRepository = DataStoreUserPreferencesRepository(applicationContext)
        ensureNotificationChannel()
        startForegroundSafe(OrbStateBridge.orbState.value, OrbStateBridge.statusText.value)
        OrbStateBridge.setServiceRunning(true)

        if (OverlayPermissionHelper.shouldStopForRevokedPermission(this)) {
            handlePermissionRevoked()
            return
        }

        attachOrbIfNeeded()
        observeOrbState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISMISS -> {
                dismissByUser()
                return START_NOT_STICKY
            }

            ACTION_OPEN_APP -> {
                openHostApp(action = ACTION_HOST_OPEN_ASSISTANT)
            }

            ACTION_CANCEL_COMMAND -> {
                OrbStateBridge.requestStopFromOrb()
                dismissMenuSafely()
            }

            ACTION_UPDATE_STATE -> {
                val rawState = intent.getStringExtra(EXTRA_ORB_STATE)
                val statusDetail = intent.getStringExtra(EXTRA_STATUS_TEXT)
                val parsed = rawState?.let { runCatching { OrbState.valueOf(it) }.getOrNull() }
                if (parsed != null) {
                    OrbStateBridge.updateState(parsed, statusDetail)
                }
            }

            ACTION_START, null -> {
                // Normal start or START_STICKY process restart.
            }
        }

        if (OverlayPermissionHelper.shouldStopForRevokedPermission(this)) {
            handlePermissionRevoked()
            return START_NOT_STICKY
        }

        startForegroundSafe(OrbStateBridge.orbState.value, OrbStateBridge.statusText.value)
        attachOrbIfNeeded()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        dismissMenuSafely()
        val params = layoutParams ?: return
        val view = orbView ?: return
        if (OverlayPermissionHelper.shouldStopForRevokedPermission(this)) {
            handlePermissionRevoked()
            return
        }
        val bounds = computeCurrentSafeBounds()
        val snapped = OrbPositionStore.snapToEdge(params.x, params.y, bounds).position
        params.x = snapped.x
        params.y = snapped.y
        updateViewLayoutSafe(view, params)
        persistPosition(snapped, bounds)
    }

    override fun onDestroy() {
        snapAnimator?.cancel()
        snapAnimator = null
        dismissMenuSafely()
        detachOrbSafely()
        serviceScope.cancel()
        OrbStateBridge.setServiceRunning(false)
        super.onDestroy()
    }

    private fun observeOrbState() {
        serviceScope.launch {
            OrbStateBridge.orbState.collectLatest { state ->
                if (OverlayPermissionHelper.shouldStopForRevokedPermission(this@FloatingOrbService)) {
                    handlePermissionRevoked()
                    return@collectLatest
                }
                orbView?.setOrbState(state)
                updateNotification(state, OrbStateBridge.statusText.value)
            }
        }
        serviceScope.launch {
            OrbStateBridge.statusText.collectLatest { detail ->
                if (isForegroundStarted) {
                    updateNotification(OrbStateBridge.orbState.value, detail)
                }
            }
        }
        serviceScope.launch {
            OrbStateBridge.rmsLevel.collectLatest { level ->
                orbView?.setRmsLevel(level)
            }
        }
    }

    private fun attachOrbIfNeeded() {
        if (orbView != null) return
        val wm = windowManager ?: return
        if (OverlayPermissionHelper.shouldStopForRevokedPermission(this)) {
            handlePermissionRevoked()
            return
        }

        val initialBounds = computeCurrentSafeBounds()
        val defaultPos = OrbPositionStore.fromFractionAndSnap(
            OrbPositionFraction(
                xFraction = OrbPositionStore.DEFAULT_X_FRACTION,
                yFraction = OrbPositionStore.DEFAULT_Y_FRACTION,
            ),
            initialBounds,
        ).position

        val params = WindowManager.LayoutParams(
            orbSizePx,
            orbSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = defaultPos.x
            y = defaultPos.y
            title = "SKYDIVE Floating Orb"
        }

        val view = FloatingOrbView(this).apply {
            setOrbState(OrbStateBridge.orbState.value)
            onTap = { toggleInteractionMenu() }
            onDoubleTap = { startVoiceFromOrb() }
            onDragDelta = { dx, dy ->
                dismissMenuSafely()
                handleDragDelta(dx, dy)
            }
            onDragEnd = { handleDragEnd() }
            onLongPressDismiss = { dismissByUser() }
        }

        val attached = runCatching {
            wm.addView(view, params)
            true
        }.getOrElse {
            // Permission may have been revoked between check and addView.
            false
        }

        if (!attached) {
            handlePermissionRevoked()
            return
        }

        orbView = view
        layoutParams = params

        // Restore persisted position fractions asynchronously.
        serviceScope.launch {
            val prefs = runCatching { prefsRepository?.preferencesFlow?.first() }.getOrNull() ?: return@launch
            val currentParams = layoutParams ?: return@launch
            val currentView = orbView ?: return@launch
            val bounds = computeCurrentSafeBounds()
            val restored = OrbPositionStore.fromFractionAndSnap(
                OrbPositionFraction(prefs.orbXFraction, prefs.orbYFraction),
                bounds,
            ).position
            currentParams.x = restored.x
            currentParams.y = restored.y
            updateViewLayoutSafe(currentView, currentParams)
        }
    }

    private fun handleDragDelta(dx: Float, dy: Float) {
        val params = layoutParams ?: return
        val view = orbView ?: return
        snapAnimator?.cancel()
        val bounds = computeCurrentSafeBounds()
        val clamped = OrbPositionStore.clamp(
            x = (params.x + dx).roundToInt(),
            y = (params.y + dy).roundToInt(),
            bounds = bounds,
        )
        params.x = clamped.x
        params.y = clamped.y
        updateViewLayoutSafe(view, params)
    }

    private fun handleDragEnd() {
        val params = layoutParams ?: return
        val view = orbView ?: return
        val bounds = computeCurrentSafeBounds()
        val target = OrbPositionStore.snapToEdge(params.x, params.y, bounds).position
        val startX = params.x
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(startX, target.x).apply {
            duration = SNAP_ANIMATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                val curParams = layoutParams ?: return@addUpdateListener
                val curView = orbView ?: return@addUpdateListener
                curParams.x = va.animatedValue as Int
                curParams.y = target.y
                updateViewLayoutSafe(curView, curParams)
            }
            start()
        }
        persistPosition(target, bounds)
    }

    private fun persistPosition(position: OrbPositionPx, bounds: OrbBounds) {
        val fraction = OrbPositionStore.toFraction(position, bounds)
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                prefsRepository?.setOrbPosition(fraction.xFraction, fraction.yFraction)
            }
        }
    }

    private fun computeCurrentSafeBounds(): OrbBounds {
        val wm = windowManager
        if (wm == null) {
            return OrbPositionStore.computeSafeBounds(1080, 2400, orbSizePx, SystemInsetsPx(), edgeMarginPx)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.currentWindowMetrics
            val windowBounds = metrics.bounds
            val sysInsets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val imeInsets = metrics.windowInsets.getInsets(WindowInsets.Type.ime())
            OrbPositionStore.computeSafeBounds(
                screenWidthPx = windowBounds.width(),
                screenHeightPx = windowBounds.height(),
                orbSizePx = orbSizePx,
                insets = SystemInsetsPx(
                    left = sysInsets.left,
                    top = sysInsets.top,
                    right = sysInsets.right,
                    bottom = sysInsets.bottom,
                    imeBottom = imeInsets.bottom,
                ),
                marginPx = edgeMarginPx,
            )
        } else {
            @Suppress("DEPRECATION")
            val dm = DisplayMetrics().also { wm.defaultDisplay.getMetrics(it) }
            val statusBarFallback = (28 * resources.displayMetrics.density).roundToInt()
            val navBarFallback = (48 * resources.displayMetrics.density).roundToInt()
            OrbPositionStore.computeSafeBounds(
                screenWidthPx = dm.widthPixels,
                screenHeightPx = dm.heightPixels,
                orbSizePx = orbSizePx,
                insets = SystemInsetsPx(top = statusBarFallback, bottom = navBarFallback),
                marginPx = edgeMarginPx,
            )
        }
    }

    private fun updateViewLayoutSafe(view: FloatingOrbView, params: WindowManager.LayoutParams) {
        if (OverlayPermissionHelper.shouldStopForRevokedPermission(this)) {
            handlePermissionRevoked()
            return
        }
        runCatching {
            windowManager?.updateViewLayout(view, params)
        }
    }

    private fun detachOrbSafely() {
        val view = orbView ?: return
        orbView = null
        layoutParams = null
        runCatching {
            windowManager?.removeViewImmediate(view)
        }.onFailure {
            runCatching { windowManager?.removeView(view) }
        }
    }

    private fun toggleInteractionMenu() {
        if (menuView != null) {
            dismissMenuSafely()
            return
        }
        val wm = windowManager ?: return
        val orbParams = layoutParams ?: return
        if (OverlayPermissionHelper.shouldStopForRevokedPermission(this)) {
            handlePermissionRevoked()
            return
        }

        val density = resources.displayMetrics.density
        val padH = (14 * density).roundToInt()
        val padV = (10 * density).roundToInt()
        val menuWidthPx = (196 * density).roundToInt()
        val radiusPx = 18f * density

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#EE0F172A"))
                cornerRadius = radiusPx
                setStroke((1 * density).roundToInt(), android.graphics.Color.parseColor("#6638BDF8"))
            }
            setPadding((6 * density).roundToInt(), (6 * density).roundToInt(), (6 * density).roundToInt(), (6 * density).roundToInt())
            elevation = 10f * density
        }

        fun addMenuRow(label: String, textColor: Int = android.graphics.Color.parseColor("#F8FAFC"), onClick: () -> Unit) {
            val tv = android.widget.TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(textColor)
                setPadding(padH, padV, padH, padV)
                isClickable = true
                isFocusable = true
                minHeight = (44 * density).roundToInt()
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener {
                    dismissMenuSafely()
                    onClick()
                }
            }
            container.addView(tv)
        }

        val state = OrbStateBridge.orbState.value
        val active = state != OrbState.IDLE && state != OrbState.COMPLETED && state != OrbState.ERROR
        addMenuRow("Assistant") { openHostApp(ACTION_HOST_OPEN_ASSISTANT) }
        addMenuRow("Voice command", android.graphics.Color.parseColor("#38BDF8")) { startVoiceFromOrb() }
        if (active) {
            addMenuRow("Stop active command", android.graphics.Color.parseColor("#F87171")) {
                OrbStateBridge.requestStopFromOrb()
            }
        }
        addMenuRow("Dismiss orb", android.graphics.Color.parseColor("#94A3B8")) { dismissByUser() }

        val bounds = computeCurrentSafeBounds()
        val gapPx = (10 * density).roundToInt()
        val estMenuHeight = (if (active) 204 else 160) * density
        val onRightHalf = orbParams.x > (bounds.maxX / 2)
        val menuX = if (onRightHalf) {
            (orbParams.x - menuWidthPx - gapPx).coerceAtLeast(bounds.minX)
        } else {
            (orbParams.x + orbSizePx + gapPx).coerceAtMost((bounds.maxX + orbSizePx - menuWidthPx).coerceAtLeast(bounds.minX))
        }
        val menuY = orbParams.y.coerceIn(bounds.minY, (bounds.maxY + orbSizePx - estMenuHeight.roundToInt()).coerceAtLeast(bounds.minY))

        val menuParams = WindowManager.LayoutParams(
            menuWidthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = menuX
            y = menuY
            title = "SKYDIVE Orb Menu"
        }

        container.setOnTouchListener { _, ev ->
            if (ev.action == android.view.MotionEvent.ACTION_OUTSIDE) {
                dismissMenuSafely()
                true
            } else {
                false
            }
        }

        val attached = runCatching {
            wm.addView(container, menuParams)
            true
        }.getOrDefault(false)

        if (attached) {
            menuView = container
        }
    }

    private fun dismissMenuSafely() {
        val view = menuView ?: return
        menuView = null
        runCatching { windowManager?.removeViewImmediate(view) }
            .onFailure { runCatching { windowManager?.removeView(view) } }
    }

    private fun startVoiceFromOrb() {
        dismissMenuSafely()
        OrbStateBridge.updateState(OrbState.LISTENING, "Opening voice listener…")
        openHostApp(ACTION_HOST_START_VOICE)
    }

    private fun dismissByUser() {
        dismissMenuSafely()
        detachOrbSafely()
        serviceScope.launch(Dispatchers.IO) {
            runCatching { prefsRepository?.setOrbEnabled(false) }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        isForegroundStarted = false
        stopSelf()
    }

    private fun handlePermissionRevoked() {
        dismissMenuSafely()
        detachOrbSafely()
        OrbStateBridge.updateState(OrbState.IDLE, "Overlay permission revoked")
        serviceScope.launch(Dispatchers.IO) {
            runCatching { prefsRepository?.setOrbEnabled(false) }
        }
        if (isForegroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForegroundStarted = false
        }
        stopSelf()
    }

    private fun openHostApp(action: String = ACTION_HOST_OPEN_ASSISTANT) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        } ?: return
        runCatching { startActivity(launchIntent) }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_orb_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_orb_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(state: OrbState, statusDetail: String?): Notification {
        val openAppIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            action = ACTION_HOST_OPEN_ASSISTANT
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openPendingIntent = openAppIntent?.let {
            PendingIntent.getActivity(
                this,
                REQUEST_OPEN,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val voiceIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            action = ACTION_HOST_START_VOICE
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val voicePendingIntent = voiceIntent?.let {
            PendingIntent.getActivity(
                this,
                REQUEST_VOICE,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val dismissIntent = Intent(this, FloatingOrbService::class.java).apply {
            action = ACTION_DISMISS
        }
        val dismissPendingIntent = PendingIntent.getService(
            this,
            REQUEST_DISMISS,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val contentText = statusDetail?.takeIf { it.isNotBlank() } ?: when (state) {
            OrbState.IDLE -> "Tap for menu • Double-tap for voice • Long-press to dismiss"
            OrbState.LISTENING -> "Listening on device…"
            OrbState.THINKING -> "Understanding & planning locally"
            OrbState.EXECUTING -> "Executing task step"
            OrbState.PAUSED -> "Paused — awaiting your action"
            OrbState.COMPLETED -> "Last task completed"
            OrbState.ERROR -> "Attention needed — tap to inspect"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .apply {
                if (openPendingIntent != null) {
                    setContentIntent(openPendingIntent)
                    addAction(0, getString(R.string.action_open_app), openPendingIntent)
                }
                if (voicePendingIntent != null) {
                    addAction(0, "Voice", voicePendingIntent)
                }
            }
            .addAction(0, getString(R.string.action_dismiss), dismissPendingIntent)
            .build()
    }

    private fun startForegroundSafe(state: OrbState, statusDetail: String?) {
        val notification = buildNotification(state, statusDetail)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
        }.onFailure {
            // If foreground start is rejected (e.g. background launch restriction), shut down cleanly.
            stopSelf()
        }
    }

    private fun updateNotification(state: OrbState, statusDetail: String?) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(state, statusDetail))
    }

    companion object {
        const val CHANNEL_ID = "skydive_orb_channel"
        const val NOTIFICATION_ID = 4101

        const val ACTION_START = "com.soham.skydive.overlay.ACTION_START"
        const val ACTION_DISMISS = "com.soham.skydive.overlay.ACTION_DISMISS"
        const val ACTION_OPEN_APP = "com.soham.skydive.overlay.ACTION_OPEN_APP"
        const val ACTION_CANCEL_COMMAND = "com.soham.skydive.overlay.ACTION_CANCEL_COMMAND"
        const val ACTION_UPDATE_STATE = "com.soham.skydive.overlay.ACTION_UPDATE_STATE"

        const val ACTION_HOST_OPEN_ASSISTANT = "com.soham.skydive.action.OPEN_ASSISTANT"
        const val ACTION_HOST_START_VOICE = "com.soham.skydive.action.START_VOICE"

        const val EXTRA_ORB_STATE = "extra_orb_state"
        const val EXTRA_STATUS_TEXT = "extra_status_text"

        private const val REQUEST_OPEN = 101
        private const val REQUEST_DISMISS = 102
        private const val REQUEST_VOICE = 103
        private const val ORB_SIZE_DP = 56
        private const val EDGE_MARGIN_DP = 12
        private const val SNAP_ANIMATION_MS = 180L

        fun start(context: Context): Boolean {
            if (OverlayPermissionHelper.shouldStopForRevokedPermission(context)) {
                return false
            }
            val intent = Intent(context, FloatingOrbService::class.java).apply {
                action = ACTION_START
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingOrbService::class.java)
            runCatching { context.stopService(intent) }
        }
    }
}
