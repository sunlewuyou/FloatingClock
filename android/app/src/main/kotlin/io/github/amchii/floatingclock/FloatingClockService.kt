package io.github.amchii.floatingclock

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.Toast
import android.text.TextUtils
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import java.util.*

class FloatingClockService : Service() {
    companion object {
        private const val TAG = "FloatingClockService"

        @Volatile
        private var running = false

        /** Reliable for callers in this app process; avoids deprecated service enumeration. */
        fun isServiceRunning(): Boolean = running
    }

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var containerView: View? = null
    private var textView: TextView? = null
    private var targetTimeView: TextView? = null
    private var overlayLayoutParams: WindowManager.LayoutParams? = null
    // offset in milliseconds to apply to system time (ntpTime - systemTime)
    private var offsetMillis: Long = 0L
    private var label: String? = null
    private var displayPrecision = DisplayPrecision.CENTISECOND
    private var updateIntervalMs = 10L
    private var fractionColor: Int = Color.parseColor("#C62828")
    private val handler = Handler(Looper.getMainLooper())
    private var lastPermissionCheckElapsedRealtime = 0L
    private var lastTaskDisplayCheckElapsedRealtime = 0L
    private var cachedTaskActive = false
    private var taskKeepScreenOnApplied = false
    private var cachedTaskTargetLabel: String? = null
    private var stopNotificationSent = false

    // Keep the last requested display configuration so Android can recreate a sticky
    // service after process reclamation without silently reverting to default values.
    private val configPreferences by lazy {
        getSharedPreferences("floating_clock_service", Context.MODE_PRIVATE)
    }

    private val updateRunnable = object : Runnable {
        override fun run() {
            updateTime()
            handler.postDelayed(this, updateIntervalMs)
        }
    }

    private fun hasOverlayPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopNotificationSent = false
        // Apply the latest settings before scheduling updates. Repeated start requests
        // update the existing service instead of creating another overlay or timer.
        if (intent == null) {
            restoreDisplayConfiguration()
        } else {
            // Only replace fields explicitly supplied by the caller. This keeps partial
            // service intents safe and allows an explicit empty label to remain distinct
            // from an omitted label.
            if (intent.hasExtra("offset")) {
                offsetMillis = intent.getLongExtra("offset", offsetMillis)
            }
            if (intent.hasExtra("label")) {
                label = intent.getStringExtra("label")
            }
            if (intent.hasExtra("precision")) {
                applyPrecision(intent.getStringExtra("precision"))
            }
            if (intent.hasExtra("fractionColor")) {
                fractionColor = intent.getIntExtra("fractionColor", fractionColor)
            }
            persistDisplayConfiguration()
        }

        // A foreground service must promote itself promptly. Do this before touching
        // WindowManager so a slow/failing overlay operation cannot delay promotion.
        try {
            startForegroundWithNotification()
        } catch (error: Exception) {
            Log.e(TAG, "Unable to promote overlay service to foreground", error)
            handler.removeCallbacks(updateRunnable)
            running = false
            removeOverlay()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        // Overlay permission can be revoked while the process is alive. Never keep an
        // invisible foreground service running when the required special permission is gone.
        if (!hasOverlayPermission()) {
            Log.w(TAG, "Overlay permission is not granted; stopping service")
            running = false
            stopForegroundCompat()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        if (overlayView == null && !createOverlay()) {
            Log.e(TAG, "Unable to attach overlay window; stopping service")
            running = false
            stopForegroundCompat()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        handler.removeCallbacks(updateRunnable)
        handler.post(updateRunnable)
        running = true
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(updateRunnable)
        removeOverlay()
        if (!stopNotificationSent) notifyOverlayStopped()
        super.onDestroy()
    }

    private fun notifyOverlayStopped() {
        if (stopNotificationSent) return
        stopNotificationSent = true
        sendBroadcast(Intent("io.github.amchii.floatingclock.OVERLAY_STOPPED").setPackage(packageName))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Wait for the overlay view to complete its next layout pass before clamping.
        clampOverlayPosition()
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
    }

    private fun startForegroundWithNotification() {
        val channelId = "floating_clock_channel"
        
        // 创建通知渠道
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, 
                "悬浮时间", 
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "悬浮时钟持续显示时间"
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }

        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) 
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE 
        else 
            PendingIntent.FLAG_UPDATE_CURRENT
        
        val pendingIntent = PendingIntent.getActivity(this, 0, notificationIntent, pendingFlags)
        
        // 根据 Android 版本设置不同的通知内容
        val notificationText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            "悬浮时钟持续运行，用于显示时间信息"
        } else {
            "悬浮时间正在运行"
        }
        
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("悬浮时间")
            .setContentText(notificationText)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        
        // 根据 Android 版本使用不同的 startForeground 方法
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Android 14+ 使用 specialUse 类型
            val serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            startForeground(1, notification, serviceType)
        } else {
            // Android 13 及以下
            startForeground(1, notification)
        }
    }

    private fun createOverlay(): Boolean {
        if (!hasOverlayPermission()) return false

        val taskActiveAtCreation = getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
            .getBoolean("active", false)
        var windowFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (taskActiveAtCreation) windowFlags = windowFlags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            windowFlags,
            PixelFormat.TRANSLUCENT
        )

        layoutParams.gravity = Gravity.START or Gravity.TOP
        val positionPrefs = getSharedPreferences("floating_clock_overlay", Context.MODE_PRIVATE)
        layoutParams.x = positionPrefs.getInt("x", 0).coerceAtLeast(0)
        layoutParams.y = positionPrefs.getInt("y", 200).coerceAtLeast(0)

        // Horizontal layout: alias (small, left), time (center, monospace), close button (right)
        val container = LinearLayout(this)
        container.orientation = LinearLayout.VERTICAL
        val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

        val density = resources.displayMetrics.density
        val bg = GradientDrawable()
        bg.cornerRadius = 8 * density
        // slightly more transparent background so underlying content is readable
        bg.setColor(0x88000000.toInt())
        container.background = bg
        val pad = (8 * density).toInt()
        container.setPadding(pad, (6 * density).toInt(), pad, (6 * density).toInt())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) container.elevation = 6f

        // Alias TextView: small, single line, marquee for long aliases.
        val aliasTv = TextView(this)
        aliasTv.setTextColor(0xFFFFFFFF.toInt())
        aliasTv.textSize = 12f
        aliasTv.isSingleLine = true
        aliasTv.ellipsize = TextUtils.TruncateAt.MARQUEE
        aliasTv.isSelected = true
        aliasTv.setHorizontallyScrolling(true)

        // Restrict alias width so it doesn't push the time display; allow marquee inside.
        val aliasMaxWidth = (120 * density).toInt()
        aliasTv.maxWidth = aliasMaxWidth
        val aliasLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        aliasLp.marginEnd = (8 * density).toInt()
        topRow.addView(aliasTv, aliasLp)

        val tv = TextView(this)
        tv.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        tv.setTextColor(0xFFFFFFFF.toInt())
        tv.setShadowLayer(3f, 0f, 1f, 0x80000000.toInt())
        tv.textSize = 20f
        tv.isSingleLine = true
        tv.ellipsize = TextUtils.TruncateAt.END
        tv.text = currentTimeText()

        val tvLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        tvLp.weight = 1f
        tvLp.marginEnd = (6 * density).toInt()
        topRow.addView(tv, tvLp)

        val closeBtn = TextView(this)
        closeBtn.text = "✕"
        closeBtn.setTextColor(0xFFFFFFFF.toInt())
        closeBtn.textSize = 12f
        val closeSize = (28 * density).toInt()
        closeBtn.setPadding((6 * density).toInt(), (2 * density).toInt(), (6 * density).toInt(), (2 * density).toInt())
        closeBtn.minWidth = closeSize
        closeBtn.minHeight = closeSize
        val closeBg = GradientDrawable()
        closeBg.shape = GradientDrawable.OVAL
        closeBg.setColor(0x99FF4444.toInt())
        closeBtn.background = closeBg
        // Center the '✕' inside the circular background and remove extra font padding
        closeBtn.setGravity(Gravity.CENTER)
        closeBtn.setIncludeFontPadding(false)
        val closeLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        closeLp.gravity = Gravity.CENTER_VERTICAL
        topRow.addView(closeBtn, closeLp)
        container.addView(topRow)

        val targetTv = TextView(this).apply {
            maxWidth = (resources.displayMetrics.widthPixels - (32 * density).toInt()).coerceAtLeast(120)
            setTextColor(0xFFFFD180.toInt())
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        container.addView(targetTv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        closeBtn.setOnClickListener {
            // The visible overlay window is the Android-supported keep-screen-on
            // surface while a scheduled task is pending. Do not detach it mid-task.
            val taskActive = getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
                .getBoolean("active", false)
            if (taskActive) {
                Toast.makeText(this, "定时点击任务运行中，请先取消或等待任务完成", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Make the native stopped state authoritative immediately, rather than
            // waiting for onDestroy while Flutter may still query the service.
            running = false
            handler.removeCallbacks(updateRunnable)
            removeOverlay()
            notifyOverlayStopped()
            stopForegroundCompat()
            stopSelf()
        }

        // Dragging handler on the whole container
        container.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f

            override fun onTouch(v: View?, event: MotionEvent?): Boolean {
                when (event?.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = layoutParams.x
                        initialY = layoutParams.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - initialTouchX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        val metrics = resources.displayMetrics
                        val maxX = (metrics.widthPixels - container.width).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - container.height).coerceAtLeast(0)
                        layoutParams.x = (initialX + dx).coerceIn(0, maxX)
                        layoutParams.y = (initialY + dy).coerceIn(0, maxY)
                        try {
                            windowManager.updateViewLayout(container, layoutParams)
                        } catch (error: Exception) {
                            // A revoked overlay permission or invalid window token makes
                            // the overlay unusable; stop cleanly and notify the host.
                            Log.e(TAG, "WindowManager.updateViewLayout failed during drag", error)
                            running = false
                            stopSelf()
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        positionPrefs.edit()
                            .putInt("x", layoutParams.x)
                            .putInt("y", layoutParams.y)
                            .apply()
                        return true
                    }
                }
                return false
            }
        })

        // Keep the alias view attached to the container. Publish references only after
        // addView succeeds, otherwise later updates could target a detached view.
        container.tag = aliasTv
        try {
            windowManager.addView(container, layoutParams)
        } catch (error: Exception) {
            Log.e(TAG, "WindowManager.addView failed", error)
            return false
        }
        textView = tv
        targetTimeView = targetTv
        containerView = container
        overlayView = container
        overlayLayoutParams = layoutParams
        taskKeepScreenOnApplied = taskActiveAtCreation
        getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("overlayScreenOnFlagApplied", taskKeepScreenOnApplied)
            .putString("screenKeepAwakeStatus", if (taskKeepScreenOnApplied) "悬浮窗 FLAG_KEEP_SCREEN_ON 已应用" else "等待定时任务")
            .apply()
        lastPermissionCheckElapsedRealtime = SystemClock.elapsedRealtime()
        clampOverlayPosition()
        return true
    }

    private fun clampOverlayPosition() {
        val view = overlayView ?: return
        val params = overlayLayoutParams ?: return
        view.post {
            if (overlayView !== view || overlayLayoutParams !== params) return@post

            val viewWidth = if (view.width > 0) view.width else view.measuredWidth
            val viewHeight = if (view.height > 0) view.height else view.measuredHeight
            if (viewWidth <= 0 || viewHeight <= 0) return@post

            val metrics = resources.displayMetrics
            val maxX = (metrics.widthPixels - viewWidth).coerceAtLeast(0)
            val maxY = (metrics.heightPixels - viewHeight).coerceAtLeast(0)
            val clampedX = params.x.coerceIn(0, maxX)
            val clampedY = params.y.coerceIn(0, maxY)
            if (clampedX == params.x && clampedY == params.y) return@post

            params.x = clampedX
            params.y = clampedY
            try {
                windowManager.updateViewLayout(view, params)
                getSharedPreferences("floating_clock_overlay", Context.MODE_PRIVATE)
                    .edit()
                    .putInt("x", clampedX)
                    .putInt("y", clampedY)
                    .apply()
            } catch (error: Exception) {
                Log.e(TAG, "Unable to reposition overlay after display change", error)
                running = false
                stopSelf()
            }
        }
    }

    private fun removeOverlay() {
        try {
            overlayView?.let { windowManager.removeView(it) }
        } catch (error: Exception) {
            Log.w(TAG, "Unable to remove overlay window cleanly", error)
        }
        overlayView = null
        textView = null
        targetTimeView = null
        containerView = null
        overlayLayoutParams = null
    }

    private fun updateTaskKeepScreenOn(enabled: Boolean) {
        if (taskKeepScreenOnApplied == enabled) return
        val view = overlayView ?: return
        val params = overlayLayoutParams ?: return
        val oldFlags = params.flags
        params.flags = if (enabled) {
            oldFlags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            oldFlags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        try {
            // FLAG_KEEP_SCREEN_ON belongs to a visible Window, not a background
            // Service WakeLock. This overlay remains visible while other apps are foreground.
            windowManager.updateViewLayout(view, params)
            taskKeepScreenOnApplied = enabled
            getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("overlayScreenOnFlagApplied", enabled)
                .putString("screenKeepAwakeStatus", if (enabled) "悬浮窗 FLAG_KEEP_SCREEN_ON 已应用" else "屏幕常亮保护已释放")
                .apply()
            Log.i(TAG, "Scheduled-task FLAG_KEEP_SCREEN_ON ${if (enabled) "enabled" else "disabled"} on overlay window")
        } catch (error: Exception) {
            params.flags = oldFlags
            Log.e(TAG, "Unable to update overlay keep-screen-on flag", error)
            getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("overlayScreenOnFlagApplied", false)
                .putString("screenKeepAwakeStatus", "悬浮窗常亮标志应用失败：${error.javaClass.simpleName}")
                .apply()
        }
    }

    private fun updateTime() {
        // updateRunnable and WindowManager callbacks run on the main thread. Updating
        // views directly avoids enqueueing an additional View.post every 10 ms.
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - lastPermissionCheckElapsedRealtime >= 1_000L) {
            lastPermissionCheckElapsedRealtime = nowElapsed
            if (!hasOverlayPermission()) {
                Log.w(TAG, "Overlay permission was revoked while service was running")
                running = false
                stopSelf()
                return
            }
        }

        val timeView = textView ?: return
        timeView.text = currentTimeText()
        val aliasTv = containerView?.tag as? TextView
        aliasTv?.text = label ?: ""
        aliasTv?.isSelected = true
        if (nowElapsed - lastTaskDisplayCheckElapsedRealtime >= 250L) {
            lastTaskDisplayCheckElapsedRealtime = nowElapsed
            val taskPrefs = getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
            cachedTaskActive = taskPrefs.getBoolean("active", false)
            cachedTaskTargetLabel = taskPrefs.getString("targetLabel", null)
            updateTaskKeepScreenOn(cachedTaskActive)
        }
        val targetLabel = cachedTaskTargetLabel
        targetTimeView?.apply {
            visibility = if (cachedTaskActive && !targetLabel.isNullOrBlank()) View.VISIBLE else View.GONE
            text = if (cachedTaskActive && !targetLabel.isNullOrBlank()) "点击目标：$targetLabel" else ""
        }
    }

    private fun restoreDisplayConfiguration() {
        offsetMillis = configPreferences.getLong("offset", offsetMillis)
        label = if (configPreferences.contains("label")) {
            configPreferences.getString("label", null)
        } else {
            label
        }
        applyPrecision(configPreferences.getString("precision", null))
        fractionColor = configPreferences.getInt("fractionColor", fractionColor)
        Log.i(TAG, "Restored saved overlay display configuration after service recreation")
    }

    private fun persistDisplayConfiguration() {
        configPreferences.edit()
            .putLong("offset", offsetMillis)
            .putString("label", label)
            .putString(
                "precision",
                if (displayPrecision == DisplayPrecision.CENTISECOND) "centisecond" else "decisecond"
            )
            .putInt("fractionColor", fractionColor)
            .apply()
    }

    private fun currentTimeText(): CharSequence {
        val nowMs = System.currentTimeMillis() + offsetMillis
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMs
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val m = cal.get(Calendar.MINUTE)
        val s = cal.get(Calendar.SECOND)
        val base = String.format(Locale.getDefault(), "%02d:%02d:%02d", h, m, s)
        val fraction = if (displayPrecision == DisplayPrecision.CENTISECOND) {
            String.format(Locale.getDefault(), "%02d", cal.get(Calendar.MILLISECOND) / 10)
        } else {
            (cal.get(Calendar.MILLISECOND) / 100).toString()
        }
        val display = "$base.$fraction"
        val spannable = SpannableString(display)
        val dotIndex = display.lastIndexOf('.')
        if (dotIndex in 0 until display.length - 1) {
            spannable.setSpan(
                ForegroundColorSpan(fractionColor),
                dotIndex + 1,
                display.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        // Overlay should show only the time (no alias), keep it compact.
        return spannable
    }

    private fun applyPrecision(raw: String?) {
        val newPrecision = when (raw) {
            "decisecond" -> DisplayPrecision.DECISECOND
            else -> DisplayPrecision.CENTISECOND
        }
        displayPrecision = newPrecision
        updateIntervalMs = if (newPrecision == DisplayPrecision.CENTISECOND) 10L else 100L
    }
}

private enum class DisplayPrecision {
    CENTISECOND,
    DECISECOND
}
