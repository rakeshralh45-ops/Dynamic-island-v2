package com.rkvisuals.dynamicisland

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Live battery info. [seq] goes up by one every time a charger is plugged in. */
data class ChargingInfo(
    val plugged: Boolean,
    val percent: Int,
    val seq: Long
)

object ChargingState {
    private val _info = MutableStateFlow(ChargingInfo(plugged = false, percent = 0, seq = 0L))
    val info: StateFlow<ChargingInfo> = _info.asStateFlow()

    internal fun update(plugged: Boolean, percent: Int, announce: Boolean) {
        val cur = _info.value
        val nextSeq = if (announce && plugged && !cur.plugged) cur.seq + 1 else cur.seq
        _info.value = ChargingInfo(plugged = plugged, percent = percent, seq = nextSeq)
    }
}

/**
 * The settings screen sets this to true while it is open, so the pill stays
 * visible for calibration even when "Auto-hide when idle" is on.
 */
object OverlayControl {
    private val _calibrating = MutableStateFlow(false)
    val calibrating: StateFlow<Boolean> = _calibrating.asStateFlow()

    fun setCalibrating(value: Boolean) {
        _calibrating.value = value
    }
}

/** Lifecycle + SavedState + ViewModelStore owner that lets Compose live inside a Service window. */
private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    private val registry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override val viewModelStore: ViewModelStore = ViewModelStore()
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun start() {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

class DynamicIslandService : Service() {

    companion object {
        private const val CHANNEL_ID = "island_service"
        private const val NOTIFICATION_ID = 1001

        private val _running = MutableStateFlow(false)

        /** True while the overlay service is alive. */
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, DynamicIslandService::class.java)
                )
            } catch (t: Throwable) {
                CrashLogger.record(context, "Service start", t)
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, DynamicIslandService::class.java))
            } catch (t: Throwable) {
                CrashLogger.record(context, "Service stop", t)
            }
        }
    }

    private val lifecycleOwner = OverlayLifecycleOwner()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var windowManager: WindowManager? = null
    private var overlayView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var batteryReceiver: BroadcastReceiver? = null
    private var settingsJob: Job? = null
    private var failed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        IslandPreferences.init(this)

        if (!startAsForeground()) {
            failed = true
            stopSelf()
            return
        }
        _running.value = true
        registerBattery()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (failed) return START_NOT_STICKY
        if (overlayView == null) addOverlay()
        return if (failed) START_NOT_STICKY else START_STICKY
    }

    override fun onDestroy() {
        settingsJob?.cancel()
        scope.cancel()
        unregisterBattery()
        removeOverlay()
        lifecycleOwner.destroy()
        _running.value = false
        super.onDestroy()
    }

    // ------------------------------------------------------------------ Foreground

    private fun startAsForeground(): Boolean {
        return try {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Dynamic Island running",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Keeps the Dynamic Island overlay alive"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)

            val openIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Dynamic Island is running")
                .setContentText("Tap to open settings")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setContentIntent(openIntent)
                .build()

            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (t: Throwable) {
            CrashLogger.record(this, "startForeground", t)
            false
        }
    }

    // ------------------------------------------------------------------ Overlay window

    private fun addOverlay() {
        if (overlayView != null) return
        if (!Settings.canDrawOverlays(this)) {
            failed = true
            stopSelf()
            return
        }
        try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowManager = wm

            lifecycleOwner.start()

            val view = ComposeView(this).apply {
                setViewTreeLifecycleOwner(lifecycleOwner)
                setViewTreeViewModelStoreOwner(lifecycleOwner)
                setViewTreeSavedStateRegistryOwner(lifecycleOwner)
                setContent { DynamicIslandOverlay() }
            }

            val density = resources.displayMetrics.density
            val s = IslandPreferences.settings.value
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = (s.xOffsetDp * density).toInt()
                y = (s.yOffsetDp * density).toInt()
                title = "DynamicIsland"
                if (Build.VERSION.SDK_INT >= 30) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else if (Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            wm.addView(view, lp)
            overlayView = view
            layoutParams = lp

            settingsJob = scope.launch {
                IslandPreferences.settings.collect { applyPosition(it) }
            }
        } catch (t: Throwable) {
            CrashLogger.record(this, "addOverlay", t)
            failed = true
            stopSelf()
        }
    }

    private fun applyPosition(s: IslandSettings) {
        val lp = layoutParams ?: return
        val view = overlayView ?: return
        val density = resources.displayMetrics.density
        val newX = (s.xOffsetDp * density).toInt()
        val newY = (s.yOffsetDp * density).toInt()
        if (lp.x == newX && lp.y == newY) return
        lp.x = newX
        lp.y = newY
        try {
            windowManager?.updateViewLayout(view, lp)
        } catch (t: Throwable) {
            CrashLogger.record(this, "updateViewLayout", t)
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Throwable) {
            // Window may already be gone.
        }
        overlayView = null
        layoutParams = null
    }

    // ------------------------------------------------------------------ Battery

    private fun registerBattery() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent != null) handleBattery(intent, announce = true)
            }
        }
        batteryReceiver = receiver
        try {
            val sticky = ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            if (sticky != null) handleBattery(sticky, announce = false)
        } catch (t: Throwable) {
            CrashLogger.record(this, "registerBattery", t)
            batteryReceiver = null
        }
    }

    private fun unregisterBattery() {
        val receiver = batteryReceiver ?: return
        try {
            unregisterReceiver(receiver)
        } catch (_: Throwable) {
        }
        batteryReceiver = null
    }

    private fun handleBattery(intent: Intent, announce: Boolean) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val percent = if (level >= 0 && scale > 0) {
            (level * 100 / scale).coerceIn(0, 100)
        } else {
            0
        }
        ChargingState.update(plugged = plugged, percent = percent, announce = announce)
    }
}
