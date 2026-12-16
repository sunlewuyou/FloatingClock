package io.github.amchii.floatingclock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat

/** Executes one scheduled tap and stores an on-device timing breakdown. */
class ScheduledClickExecutionService : Service() {
    private var executionWakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var gestureTimeout: Runnable? = null
    private var earlyAlarmRunnable: Runnable? = null
    private var serviceStartElapsed = 0L
    private var serviceStartEpoch = 0L
    private var alarmReceivedElapsed = 0L
    private var alarmReceivedEpoch = 0L
    private var targetElapsed = 0L
    private var targetEpoch = 0L
    private var dispatchElapsed = 0L
    private var dispatchEpoch = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        serviceStartElapsed = SystemClock.elapsedRealtime()
        serviceStartEpoch = System.currentTimeMillis()
        try {
            startForegroundCompat()
        } catch (error: Exception) {
            Log.e(TAG, "Unable to start click foreground service", error)
            finish("前台服务启动失败：${error.javaClass.simpleName}", false)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val target = intent?.getLongExtra("targetSystemEpochMs", 0L) ?: 0L
        targetEpoch = target
        targetElapsed = intent?.getLongExtra("targetElapsedRealtime", 0L) ?: 0L
        val x = intent?.getIntExtra("x", 0) ?: 0
        val y = intent?.getIntExtra("y", 0) ?: 0
        val savedWidth = intent?.getIntExtra("screenWidth", 0) ?: 0
        val savedHeight = intent?.getIntExtra("screenHeight", 0) ?: 0
        val savedDensity = intent?.getIntExtra("densityDpi", 0) ?: 0
        val savedRotation = intent?.getIntExtra("rotation", -1) ?: -1
        val prefs = getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
        alarmReceivedElapsed = prefs.getLong("alarmReceivedElapsedRealtime", 0L)
        alarmReceivedEpoch = prefs.getLong("alarmReceivedEpochMs", 0L)

        if (targetEpoch <= 0L || targetElapsed <= 0L) {
            finish("目标时间无效", false)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        executionWakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:scheduled-click"
        ).also { lock ->
            try {
                // Covers the short early-alarm guard, gesture dispatch and callback.
                lock.acquire(30_000L)
            } catch (error: Exception) {
                Log.w(TAG, "Unable to acquire execution wake lock", error)
            }
        }

        // Validate the saved screen geometry before waiting and again immediately
        // before dispatch, so a rotation during the guard interval cannot mis-tap.
        if (!isDisplayValid(x, y, savedWidth, savedHeight, savedDensity, savedRotation)) {
            failAndStop("执行前屏幕方向或显示参数发生变化，已取消以避免误点", startId)
            return START_NOT_STICKY
        }

        val remaining = targetElapsed - SystemClock.elapsedRealtime()
        if (remaining > 0L) {
            // Do not busy-spin. A Handler wait keeps the main thread responsive;
            // the short PARTIAL_WAKE_LOCK keeps it runnable while the display sleeps.
            Log.i(TAG, "Alarm arrived early by ${remaining}ms; delaying dispatch until target")
            val runnable = Runnable {
                earlyAlarmRunnable = null
                dispatchAtTarget(x, y, savedWidth, savedHeight, savedDensity, savedRotation, startId)
            }
            earlyAlarmRunnable = runnable
            mainHandler.postDelayed(runnable, remaining)
        } else {
            dispatchAtTarget(x, y, savedWidth, savedHeight, savedDensity, savedRotation, startId)
        }
        return START_NOT_STICKY
    }

    private fun dispatchAtTarget(
        x: Int,
        y: Int,
        savedWidth: Int,
        savedHeight: Int,
        savedDensity: Int,
        savedRotation: Int,
        startId: Int
    ) {
        // Handler scheduling itself can run slightly early; never dispatch before target.
        val remaining = targetElapsed - SystemClock.elapsedRealtime()
        if (remaining > 0L) {
            val runnable = Runnable {
                earlyAlarmRunnable = null
                dispatchAtTarget(x, y, savedWidth, savedHeight, savedDensity, savedRotation, startId)
            }
            earlyAlarmRunnable = runnable
            mainHandler.postDelayed(runnable, remaining)
            return
        }

        if (!isDisplayValid(x, y, savedWidth, savedHeight, savedDensity, savedRotation)) {
            failAndStop("执行时屏幕方向或显示参数发生变化，已取消以避免误点", startId)
            return
        }

        val accessibility = ScheduledClickAccessibilityService.instance
        if (accessibility == null) {
            failAndStop("无障碍服务未连接，未执行点击", startId)
            return
        }

        dispatchElapsed = SystemClock.elapsedRealtime()
        dispatchEpoch = System.currentTimeMillis()
        val dispatchError = dispatchElapsed - targetElapsed
        val timeoutRunnable = Runnable {
            finish(
                buildDiagnosticStatus("无障碍手势派发回调超时，执行结果未知", dispatchError, null),
                false,
                dispatchEpoch,
                System.currentTimeMillis()
            )
            releaseExecutionWakeLock()
            stopSelf(startId)
        }
        gestureTimeout = timeoutRunnable
        mainHandler.postDelayed(timeoutRunnable, GESTURE_TIMEOUT_MS)

        try {
            accessibility.dispatchTap(x.toFloat(), y.toFloat()) { success ->
                mainHandler.removeCallbacks(timeoutRunnable)
                gestureTimeout = null
                val completedElapsed = SystemClock.elapsedRealtime()
                val completedEpoch = System.currentTimeMillis()
                val status = buildDiagnosticStatus(
                    if (success) "手势执行完成" else "无障碍手势被取消或未接受",
                    dispatchError,
                    completedElapsed
                )
                Log.i(TAG, status)
                finish(status, success, dispatchEpoch, completedEpoch)
                releaseExecutionWakeLock()
                stopSelf(startId)
            }
        } catch (error: Exception) {
            mainHandler.removeCallbacks(timeoutRunnable)
            gestureTimeout = null
            Log.e(TAG, "Accessibility gesture dispatch failed", error)
            finish(
                buildDiagnosticStatus("无障碍手势派发异常：${error.javaClass.simpleName}", dispatchError, null),
                false,
                dispatchEpoch,
                System.currentTimeMillis()
            )
            releaseExecutionWakeLock()
            stopSelf(startId)
        }
    }

    private fun buildDiagnosticStatus(prefix: String, dispatchErrorMs: Long, completedElapsed: Long?): String {
        val alarmDelay = if (alarmReceivedElapsed > 0L) alarmReceivedElapsed - targetElapsed else null
        val serviceDelay = if (alarmReceivedElapsed > 0L) serviceStartElapsed - alarmReceivedElapsed else null
        val completionDelay = completedElapsed?.minus(targetElapsed)
        fun value(value: Long?): String = value?.let { if (it >= 0L) "+${it}" else it.toString() } ?: "未知"
        return "$prefix；派发${value(dispatchErrorMs)}ms；闹钟${value(alarmDelay)}ms；服务启动${value(serviceDelay)}ms；手势回调${value(completionDelay)}ms"
    }

    private fun failAndStop(message: String, startId: Int) {
        finish(message, false)
        releaseExecutionWakeLock()
        stopSelf(startId)
    }

    @Suppress("DEPRECATION")
    private fun isDisplayValid(
        x: Int,
        y: Int,
        savedWidth: Int,
        savedHeight: Int,
        savedDensity: Int,
        savedRotation: Int
    ): Boolean {
        val metrics = android.util.DisplayMetrics()
        val display = (getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay
        display.getRealMetrics(metrics)
        return metrics.widthPixels == savedWidth && metrics.heightPixels == savedHeight &&
            metrics.densityDpi == savedDensity && display.rotation == savedRotation &&
            x >= 0 && y >= 0 && x < metrics.widthPixels && y < metrics.heightPixels
    }

    private fun startForegroundCompat() {
        val channelId = "scheduled_click_channel"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(channelId, "定时点击任务", NotificationManager.IMPORTANCE_LOW))
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("定时点击任务")
            .setContentText("正在执行预定点击")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else startForeground(NOTIFICATION_ID, notification)
    }

    private fun finish(status: String, success: Boolean, dispatchEpoch: Long = 0L, completedEpoch: Long = 0L) {
        getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("active", false).putString("status", status)
            .putLong("dispatchEpochMs", dispatchEpoch).putLong("completedEpochMs", completedEpoch)
            .putLong("alarmReceivedElapsedRealtime", alarmReceivedElapsed)
            .putLong("alarmReceivedEpochMs", alarmReceivedEpoch)
            .putLong("serviceStartElapsedRealtime", serviceStartElapsed)
            .putLong("serviceStartEpochMs", serviceStartEpoch)
            .putLong("dispatchElapsedRealtime", dispatchElapsed)
            .putLong("dispatchEpochMs", dispatchEpoch)
            .putLong("completedEpochMs", completedEpoch)
            .apply()
        val update = Intent(ACTION_TASK_FINISHED).setPackage(packageName)
            .putExtra("success", success).putExtra("status", status)
            .putExtra("dispatchEpochMs", dispatchEpoch).putExtra("completedEpochMs", completedEpoch)
        sendBroadcast(update)
        stopForegroundCompat()
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else stopForeground(true)
    }

    private fun releaseExecutionWakeLock() {
        try {
            executionWakeLock?.let { if (it.isHeld) it.release() }
        } catch (error: Exception) {
            Log.w(TAG, "Unable to release execution wake lock", error)
        } finally {
            executionWakeLock = null
        }
    }

    override fun onDestroy() {
        earlyAlarmRunnable?.let { mainHandler.removeCallbacks(it) }
        earlyAlarmRunnable = null
        gestureTimeout?.let { mainHandler.removeCallbacks(it) }
        gestureTimeout = null
        releaseExecutionWakeLock()
        stopForegroundCompat()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScheduledClickExec"
        private const val NOTIFICATION_ID = 42
        private const val GESTURE_TIMEOUT_MS = 3_000L
        const val ACTION_TASK_FINISHED = "io.github.amchii.floatingclock.SCHEDULED_CLICK_FINISHED"
    }
}
