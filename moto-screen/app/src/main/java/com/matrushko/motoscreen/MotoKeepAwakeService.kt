package com.matrushko.motoscreen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.math.abs

class MotoKeepAwakeService : Service() {

    private lateinit var prefs: MotoPrefs
    private lateinit var windowManager: WindowManager
    private var wakeLock: PowerManager.WakeLock? = null

    private var keepAwakeView: View? = null
    private var keepAwakeParams: WindowManager.LayoutParams? = null

    private var floatingView: View? = null
    private var floatingParams: WindowManager.LayoutParams? = null

    private var blackoutView: View? = null
    private var blackoutParams: WindowManager.LayoutParams? = null

    private val handler = Handler(Looper.getMainLooper())
    private var hintFadeRunnable: Runnable? = null
    private var longPressRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        prefs = MotoPrefs(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMotoMode()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_BLACKOUT -> {
                if (!MotoState.isRunning) {
                    startMotoMode()
                }
                if (blackoutView != null) {
                    hideBlackoutOverlay()
                } else {
                    showBlackoutOverlay()
                }
                return START_STICKY
            }
            ACTION_CYCLE_BRIGHTNESS -> {
                if (!MotoState.isRunning) {
                    startMotoMode()
                } else {
                    applyBrightness(MotoState.currentBrightness.next())
                }
                return START_STICKY
            }
            ACTION_SET_BRIGHTNESS -> {
                val level = BrightnessLevel.fromName(intent.getStringExtra(EXTRA_BRIGHTNESS))
                prefs.brightnessLevel = level
                if (MotoState.isRunning) {
                    applyBrightness(level)
                } else {
                    MotoState.update(brightness = level)
                }
                return START_STICKY
            }
            ACTION_REFRESH_OVERLAY -> {
                if (MotoState.isRunning) {
                    refreshOverlays()
                }
                return START_STICKY
            }
            else -> {
                startMotoMode()
                return START_STICKY
            }
        }
    }

    private fun startMotoMode() {
        val initialBrightness = if (prefs.maxBrightnessOnStart) {
            BrightnessLevel.MAX
        } else {
            prefs.brightnessLevel
        }
        prefs.brightnessLevel = initialBrightness
        MotoState.update(running = true, blackout = false, brightness = initialBrightness)

        val notification = buildNotification(initialBrightness)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }

        acquireFallbackWakeLock()
        refreshOverlays()
        requestTileUpdate()
    }

    private fun stopMotoMode() {
        hideBlackoutOverlay()
        removeFloatingOverlay()
        removeKeepAwakeOverlay()
        releaseFallbackWakeLock()
        MotoState.update(running = false, blackout = false)
        requestTileUpdate()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun refreshOverlays() {
        if (Settings.canDrawOverlays(this)) {
            attachOrUpdateKeepAwakeOverlay()
            if (prefs.showFloatingPill) {
                attachOrUpdateFloatingOverlay()
            } else {
                removeFloatingOverlay()
            }
            if (blackoutView != null) {
                updateBlackoutHintText()
            }
        } else {
            removeKeepAwakeOverlay()
            removeFloatingOverlay()
        }
    }

    private fun applyBrightness(level: BrightnessLevel) {
        prefs.brightnessLevel = level
        MotoState.update(brightness = level)

        if (keepAwakeView != null && keepAwakeParams != null) {
            keepAwakeParams!!.screenBrightness = level.value
            try {
                windowManager.updateViewLayout(keepAwakeView, keepAwakeParams)
            } catch (_: Exception) {
            }
        }

        if (floatingView != null && floatingParams != null) {
            floatingParams!!.screenBrightness = level.value
            floatingView?.findViewById<TextView>(R.id.tvFloatBrightness)?.text = level.label
            try {
                windowManager.updateViewLayout(floatingView, floatingParams)
            } catch (_: Exception) {
            }
        }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(level))
    }

    private fun attachOrUpdateKeepAwakeOverlay() {
        val brightness = MotoState.currentBrightness.value
        if (keepAwakeView != null && keepAwakeParams != null) {
            keepAwakeParams!!.screenBrightness = brightness
            try {
                windowManager.updateViewLayout(keepAwakeView, keepAwakeParams)
            } catch (_: Exception) {
            }
            return
        }

        val view = View(this)
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            screenBrightness = brightness
        }

        try {
            windowManager.addView(view, params)
            keepAwakeView = view
            keepAwakeParams = params
        } catch (_: Exception) {
        }
    }

    private fun removeKeepAwakeOverlay() {
        keepAwakeView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        keepAwakeView = null
        keepAwakeParams = null
    }

    private fun attachOrUpdateFloatingOverlay() {
        val brightness = MotoState.currentBrightness
        if (floatingView != null && floatingParams != null) {
            floatingParams!!.screenBrightness = brightness.value
            floatingView?.findViewById<TextView>(R.id.tvFloatBrightness)?.text = brightness.label
            try {
                windowManager.updateViewLayout(floatingView, floatingParams)
            } catch (_: Exception) {
            }
            return
        }

        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.overlay_floating_pill, null)
        val dm = resources.displayMetrics
        val marginPx = (8 * dm.density).toInt()
        val pillWidthPx = (46 * dm.density).toInt()
        val startX = if (prefs.floatingOnRight) dm.widthPixels - pillWidthPx - marginPx else marginPx
        val startY = prefs.floatingY.coerceIn(marginPx, (dm.heightPixels * 0.8f).toInt())

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
            screenBrightness = brightness.value
        }

        val tvBright = view.findViewById<TextView>(R.id.tvFloatBrightness)
        tvBright.text = brightness.label

        val btnBlackout = view.findViewById<View>(R.id.btnFloatBlackout)
        val btnBrightness = view.findViewById<View>(R.id.btnFloatBrightness)

        btnBlackout.setOnTouchListener(createPillTouchListener(view, params) {
            showBlackoutOverlay()
        })
        btnBrightness.setOnTouchListener(createPillTouchListener(view, params) {
            applyBrightness(MotoState.currentBrightness.next())
        })

        try {
            windowManager.addView(view, params)
            floatingView = view
            floatingParams = params
        } catch (_: Exception) {
        }
    }

    private fun createPillTouchListener(
        rootView: View,
        params: WindowManager.LayoutParams,
        onClick: () -> Unit
    ): View.OnTouchListener {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        return View.OnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val dm = resources.displayMetrics
                        params.x = (initialX + dx).coerceIn(0, dm.widthPixels - rootView.width)
                        params.y = (initialY + dy).coerceIn(48, dm.heightPixels - rootView.height - 48)
                        try {
                            windowManager.updateViewLayout(rootView, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        val dm = resources.displayMetrics
                        val marginPx = (8 * dm.density).toInt()
                        val snapRight = (params.x + rootView.width / 2) >= dm.widthPixels / 2
                        params.x = if (snapRight) {
                            dm.widthPixels - rootView.width - marginPx
                        } else {
                            marginPx
                        }
                        prefs.floatingOnRight = snapRight
                        prefs.floatingY = params.y
                        try {
                            windowManager.updateViewLayout(rootView, params)
                        } catch (_: Exception) {
                        }
                    } else {
                        onClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun removeFloatingOverlay() {
        floatingView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        floatingView = null
        floatingParams = null
    }

    private fun showBlackoutOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.toast_need_overlay, Toast.LENGTH_LONG).show()
            return
        }
        if (blackoutView != null) return

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_blackout, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        ).apply {
            screenBrightness = 0.01f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val hintContainer = view.findViewById<View>(R.id.blackoutHintContainer)
        var lastTapTime = 0L

        view.setOnTouchListener { _, event ->
            val gesture = prefs.wakeGesture
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (gesture == WakeGesture.DOUBLE_TAP) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTime <= 450L) {
                            hideBlackoutOverlay()
                        } else {
                            lastTapTime = now
                            flashBlackoutHint(hintContainer)
                        }
                    } else {
                        flashBlackoutHint(hintContainer)
                        cancelLongPress()
                        val runnable = Runnable { hideBlackoutOverlay() }
                        longPressRunnable = runnable
                        handler.postDelayed(runnable, 900L)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelLongPress()
                    true
                }
                else -> true
            }
        }

        try {
            windowManager.addView(view, params)
            blackoutView = view
            blackoutParams = params
            updateBlackoutHintText()
            flashBlackoutHint(hintContainer, delayMs = 2200L)
            MotoState.update(blackout = true)
        } catch (_: Exception) {
        }
    }

    private fun updateBlackoutHintText() {
        val tvHint = blackoutView?.findViewById<TextView>(R.id.blackoutHintText) ?: return
        tvHint.setText(
            if (prefs.wakeGesture == WakeGesture.DOUBLE_TAP) {
                R.string.blackout_hint_double
            } else {
                R.string.blackout_hint_long
            }
        )
    }

    private fun flashBlackoutHint(hintContainer: View, delayMs: Long = 1600L) {
        hintFadeRunnable?.let { handler.removeCallbacks(it) }
        hintContainer.animate().cancel()
        hintContainer.alpha = 1f
        val runnable = Runnable {
            hintContainer.animate().alpha(0f).setDuration(350L).start()
        }
        hintFadeRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun cancelLongPress() {
        longPressRunnable?.let { handler.removeCallbacks(it) }
        longPressRunnable = null
    }

    private fun hideBlackoutOverlay() {
        cancelLongPress()
        hintFadeRunnable?.let { handler.removeCallbacks(it) }
        hintFadeRunnable = null
        blackoutView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        blackoutView = null
        blackoutParams = null
        MotoState.update(blackout = false)
        // Re-apply active moto brightness immediately on remaining overlays
        if (MotoState.isRunning) {
            applyBrightness(MotoState.currentBrightness)
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireFallbackWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
            "MotoScreen::KeepAwake"
        ).apply {
            setReferenceCounted(false)
            acquire(8 * 60 * 60 * 1000L) // 8h safety cap
        }
    }

    private fun releaseFallbackWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun buildNotification(brightness: BrightnessLevel): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val blackoutIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MotoKeepAwakeService::class.java).setAction(ACTION_TOGGLE_BLACKOUT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val brightnessIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, MotoKeepAwakeService::class.java).setAction(ACTION_CYCLE_BRIGHTNESS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, MotoKeepAwakeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_moto_tile)
            .setContentTitle(getString(R.string.notif_title, brightness.label))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notif_action_blackout), blackoutIntent)
            .addAction(0, "${getString(R.string.notif_action_brightness)}: ${brightness.label}", brightnessIntent)
            .addAction(0, getString(R.string.notif_action_stop), stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun requestTileUpdate() {
        try {
            TileService.requestListeningState(
                this,
                ComponentName(this, MotoQuickTileService::class.java)
            )
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        hideBlackoutOverlay()
        removeFloatingOverlay()
        removeKeepAwakeOverlay()
        releaseFallbackWakeLock()
        MotoState.update(running = false, blackout = false)
        requestTileUpdate()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "moto_screen_active_channel"
        private const val NOTIF_ID = 1001

        const val ACTION_START = "com.matrushko.motoscreen.ACTION_START"
        const val ACTION_STOP = "com.matrushko.motoscreen.ACTION_STOP"
        const val ACTION_TOGGLE_BLACKOUT = "com.matrushko.motoscreen.ACTION_TOGGLE_BLACKOUT"
        const val ACTION_CYCLE_BRIGHTNESS = "com.matrushko.motoscreen.ACTION_CYCLE_BRIGHTNESS"
        const val ACTION_SET_BRIGHTNESS = "com.matrushko.motoscreen.ACTION_SET_BRIGHTNESS"
        const val ACTION_REFRESH_OVERLAY = "com.matrushko.motoscreen.ACTION_REFRESH_OVERLAY"
        const val EXTRA_BRIGHTNESS = "extra_brightness"
    }
}
