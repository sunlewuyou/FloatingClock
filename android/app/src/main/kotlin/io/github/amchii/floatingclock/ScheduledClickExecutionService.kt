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
import android.os.Process
import android.os.SystemClock
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.Locale
import java.util.concurrent.locks.LockSupport

/** Prepares early, then dispatches one scheduled tap against the monotonic target clock. */
class ScheduledClickExecutionService : Service() {
    private var executionWakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var gestureTimeout: Runnable? = null
    private var precisionWaitThread: Thread? = null
    private var executionStarted = false
    private var serviceStartElapsed = 0L
    private var serviceStartEpoch = 0L
    private var alarmReceivedElapsed = 0L
    private var alarmReceivedEpoch = 0L
    private var alarmReceivedElapsedNanos = 0L
    private var serviceStartElapsedNanos = 0L
    private var waitThreadStartElapsedNanos = 0L
    private var precisionWindowElapsedNanos = 0L
    private var precisionWindowSampleStatus = PRECISION_SAMPLE_NOT_RECORDED
    private var targetElapsed = 0L
    private var targetElapsedNanos = 0L
    private var targetEpoch = 0L
    private var dispatchElapsed = 0L
    private var dispatchElapsedNanos = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A duplicate broadcast must not start a second wait thread or a second gesture.
        if (executionStarted) return START_NOT_STICKY
        executionStarted = true
        serviceStartElapsed = SystemClock.elapsedRealtime()
        serviceStartElapsedNanos = SystemClock.elapsedRealtimeNanos()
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
        targetElapsedNanos = targetElapsed * NANOS_PER_MILLI
        val x = intent?.getIntExtra("x", 0) ?: 0
        val y = intent?.getIntExtra("y", 0) ?: 0
        val savedWidth = intent?.getIntExtra("screenWidth", 0) ?: 0
        val savedHeight = intent?.getIntExtra("screenHeight", 0) ?: 0
        val savedDensity = intent?.getIntExtra("densityDpi", 0) ?: 0
        val savedRotation = intent?.getIntExtra("rotation", -1) ?: -1
        val prefs = getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
        alarmReceivedElapsed = prefs.getLong("alarmReceivedElapsedRealtime", 0L)
        alarmReceivedElapsedNanos = prefs.getLong("alarmReceivedElapsedRealtimeNanos", 0L)
        alarmReceivedEpoch = prefs.getLong("alarmReceivedEpochMs", 0L)

        if (targetEpoch <= 0L || targetElapsed <= 0L || !prefs.getBoolean("active", false)) {
            finish("目标时间无效或任务已取消", false)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        executionWakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:scheduled-click"
        ).also { lock ->
            try {
                // The service is started about 300ms early; this covers preparation, wait and callback.
                lock.acquire(30_000L)
            } catch (error: Exception) {
                Log.w(TAG, "Unable to acquire execution wake lock", error)
            }
        }

        if (!isDisplayValid(x, y, savedWidth, savedHeight, savedDensity, savedRotation)) {
            failAndStop("执行前屏幕方向或显示参数发生变化，已取消以避免误点", startId)
            return START_NOT_STICKY
        }

        Log.i(TAG, "Execution service ready; target in ${targetElapsed - SystemClock.elapsedRealtime()}ms")
        startPrecisionWait(x, y, savedWidth, savedHeight, savedDensity, savedRotation, startId)
        return START_NOT_STICKY
    }

    /** Waits off the main thread. Coarse parks reduce wakeups; the final 2ms use bounded short parks. */
    private fun startPrecisionWait(
        x: Int, y: Int, savedWidth: Int, savedHeight: Int,
        savedDensity: Int, savedRotation: Int, startId: Int
    ) {
        precisionWaitThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
                waitThreadStartElapsedNanos = SystemClock.elapsedRealtimeNanos()
                while (!Thread.currentThread().isInterrupted) {
                    if (!getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
                            .getBoolean("active", false)) return@Thread
                    val nowNanos = SystemClock.elapsedRealtimeNanos()
                    val remainingNanos = targetElapsedNanos - nowNanos
                    if (remainingNanos <= 0L) {
                        // The coarse park may wake after the target and skip every sample
                        // inside the final 2ms window. Record that explicitly; never invent
                        // a precision-window timestamp from the dispatch timestamp.
                        if (precisionWindowElapsedNanos == 0L) {
                            precisionWindowSampleStatus = PRECISION_SAMPLE_CROSSED_WITHOUT_SAMPLE
                        }
                        break
                    }
                    if (remainingNanos <= PRECISION_WINDOW_NANOS && precisionWindowElapsedNanos == 0L) {
                        precisionWindowElapsedNanos = nowNanos
                    }
                    // Before the final window, park in bounded chunks of at most 5ms.
                    // Inside the final 2ms, use short 100us parks; no unbounded spin.
                    val parkNanos = if (remainingNanos > PRECISION_WINDOW_NANOS) {
                        minOf(remainingNanos - PRECISION_WINDOW_NANOS, COARSE_PARK_MAX_NANOS)
                    } else {
                        minOf(remainingNanos, FINAL_PARK_NANOS)
                    }
                    LockSupport.parkNanos(parkNanos)
                }
                if (Thread.currentThread().isInterrupted) return@Thread
                if (!getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
                        .getBoolean("active", false)) return@Thread

                // Recheck the display at the last possible point, then call the thread-safe
                // AccessibilityService.dispatchGesture API without another main-queue hop.
                if (!isDisplayValid(x, y, savedWidth, savedHeight, savedDensity, savedRotation)) {
                    mainHandler.post { failAndStop("执行时屏幕方向或显示参数发生变化，已取消以避免误点", startId) }
                    return@Thread
                }
                val accessibility = ScheduledClickAccessibilityService.instance
                if (accessibility == null) {
                    mainHandler.post { failAndStop("无障碍服务未连接，未执行点击", startId) }
                    return@Thread
                }

                dispatchElapsedNanos = SystemClock.elapsedRealtimeNanos()
                dispatchElapsed = dispatchElapsedNanos / NANOS_PER_MILLI
                val dispatchEpoch = System.currentTimeMillis()
                val dispatchErrorNanos = dispatchElapsedNanos - targetElapsedNanos
                val timeoutRunnable = Runnable {
                    finish(
                        buildDiagnosticStatus("无障碍手势派发回调超时，执行结果未知", dispatchErrorNanos, null, null),
                        false, dispatchEpoch, System.currentTimeMillis()
                    )
                    releaseExecutionWakeLock()
                    stopSelf(startId)
                }
                mainHandler.post {
                    gestureTimeout = timeoutRunnable
                    mainHandler.postDelayed(timeoutRunnable, GESTURE_TIMEOUT_MS)
                }

                try {
                    accessibility.dispatchTap(x.toFloat(), y.toFloat()) { success ->
                        val completedElapsedNanos = SystemClock.elapsedRealtimeNanos()
                        val completedEpoch = System.currentTimeMillis()
                        mainHandler.post {
                            mainHandler.removeCallbacks(timeoutRunnable)
                            gestureTimeout = null
                            val status = buildDiagnosticStatus(
                                if (success) "手势执行完成" else "无障碍手势被取消或未接受",
                                dispatchErrorNanos, completedElapsedNanos, completedElapsedNanos - dispatchElapsedNanos
                            )
                            Log.i(TAG, status)
                            finish(status, success, dispatchEpoch, completedEpoch)
                            releaseExecutionWakeLock()
                            stopSelf(startId)
                        }
                    }
                } catch (error: Exception) {
                    Log.e(TAG, "Accessibility gesture dispatch failed", error)
                    mainHandler.post {
                        mainHandler.removeCallbacks(timeoutRunnable)
                        gestureTimeout = null
                        finish(
                            buildDiagnosticStatus("无障碍手势派发异常：${error.javaClass.simpleName}", dispatchErrorNanos, null, null),
                            false, dispatchEpoch, System.currentTimeMillis()
                        )
                        releaseExecutionWakeLock()
                        stopSelf(startId)
                    }
                }
            } catch (error: Exception) {
                Log.e(TAG, "Precision wait failed", error)
                mainHandler.post { failAndStop("定时等待失败：${error.javaClass.simpleName}", startId) }
            }
        }, "ScheduledClickPrecisionWait").apply {
            isDaemon = true
            start()
        }
    }

    private fun buildDiagnosticStatus(
        prefix: String,
        dispatchErrorNanos: Long,
        completedElapsedNanos: Long?,
        callbackDurationNanos: Long?
    ): String {
        val alarmDelayNanos = if (alarmReceivedElapsedNanos > 0L) alarmReceivedElapsedNanos - targetElapsedNanos else null
        val serviceDelayNanos = if (alarmReceivedElapsedNanos > 0L) serviceStartElapsedNanos - alarmReceivedElapsedNanos else null
        val waitThreadDelayNanos = if (waitThreadStartElapsedNanos > 0L) waitThreadStartElapsedNanos - serviceStartElapsedNanos else null
        fun value(nanos: Long?): String = nanos?.let {
            val millis = it.toDouble() / NANOS_PER_MILLI.toDouble()
            String.format(Locale.US, "%+.2f", millis)
        } ?: "未知"
        val precisionWindowDelayNanos = if (precisionWindowElapsedNanos > 0L) precisionWindowElapsedNanos - targetElapsedNanos else null
        val precisionWindowText = if (precisionWindowDelayNanos != null) {
            "${value(precisionWindowDelayNanos)}ms"
        } else when (precisionWindowSampleStatus) {
            PRECISION_SAMPLE_CROSSED_WITHOUT_SAMPLE -> "跨过窗口未采样"
            else -> "未记录"
        }
        val completionDelayNanos = completedElapsedNanos?.minus(targetElapsedNanos)
        return "$prefix；派发${value(dispatchErrorNanos)}ms；预唤醒${value(alarmDelayNanos)}ms；服务启动${value(serviceDelayNanos)}ms；等待线程启动${value(waitThreadDelayNanos)}ms；精度窗口$precisionWindowText；手势回调${value(completionDelayNanos)}ms；回调耗时${value(callbackDurationNanos)}ms"
    }

    private fun failAndStop(message: String, startId: Int) {
        finish(message, false)
        releaseExecutionWakeLock()
        stopSelf(startId)
    }

    @Suppress("DEPRECATION")
    private fun isDisplayValid(
        x: Int, y: Int, savedWidth: Int, savedHeight: Int,
        savedDensity: Int, savedRotation: Int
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
            .setContentText("正在准备预定点击")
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
            .putLong("dispatchElapsedRealtimeNanos", dispatchElapsedNanos)
            .putLong("waitThreadStartElapsedRealtimeNanos", waitThreadStartElapsedNanos)
            .putLong("precisionWindowElapsedRealtimeNanos", precisionWindowElapsedNanos)
            .putString("precisionWindowSampleStatus", precisionWindowSampleStatus)
            .putLong("dispatchEpochMs", dispatchEpoch)
            .putLong("completedEpochMs", completedEpoch)
            .apply()
        val update = Intent(ACTION_TASK_FINISHED).setPackage(packageName)
            .putExtra("success", success).putExtra("status", status)
            .putExtra("dispatchEpochMs", dispatchEpoch).putExtra("completedEpochMs", completedEpoch)
        sendBroadcast(update)
        // The long-lived screen-on lock is no longer needed once the task is terminal.
        stopService(Intent(this, ScheduledTaskKeepAwakeService::class.java))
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
        precisionWaitThread?.interrupt()
        precisionWaitThread = null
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
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val PRECISION_WINDOW_NANOS = 2_000_000L
        private const val COARSE_PARK_MAX_NANOS = 5_000_000L
        private const val FINAL_PARK_NANOS = 100_000L
        private const val PRECISION_SAMPLE_NOT_RECORDED = "not_recorded"
        private const val PRECISION_SAMPLE_CROSSED_WITHOUT_SAMPLE = "crossed_without_sample"
        const val ACTION_TASK_FINISHED = "io.github.amchii.floatingclock.SCHEDULED_CLICK_FINISHED"
    }
}
