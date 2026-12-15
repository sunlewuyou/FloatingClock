package io.github.amchii.floatingclock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.locks.LockSupport

/**
 * Long-lived, pre-warmed executor. The foreground service and display/CPU wake locks are
 * acquired when the task is created, not when the target instant has already arrived.
 */
class ScheduledClickExecutionService : Service() {
    private var executionWakeLock: PowerManager.WakeLock? = null
    private var scheduledTargetElapsed: Long = 0L
    private var waitThread: HandlerThread? = null
    private var waitHandler: Handler? = null
    private val mainHandler = Handler(android.os.Looper.getMainLooper())
    private var gestureTimeout: Runnable? = null
    @Volatile private var dispatchStarted = false
    @Volatile private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android may restart a START_STICKY service with a null Intent. Treat that as
        // an invalid/recovered start instead of dereferencing a nullable Intent below.
        val startIntent = intent ?: run {
            finish("任务启动参数丢失，未执行点击", false)
            releaseTaskWakeLocks()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val target = startIntent.getLongExtra("targetSystemEpochMs", 0L)
        val targetElapsed = startIntent.getLongExtra("targetElapsedRealtime", 0L)
        if (target <= 0L || targetElapsed <= 0L) {
            finish("目标时间无效", false)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // The alarm receiver may deliver the same task as a fallback. Never schedule it twice.
        if (scheduledTargetElapsed == targetElapsed && waitThread?.isAlive == true) return START_STICKY
        if (dispatchStarted) return START_STICKY
        scheduledTargetElapsed = targetElapsed
        cancelled = false
        try {
            startForegroundCompat()
            acquireTaskWakeLocks()
        } catch (error: Exception) {
            Log.e(TAG, "Unable to initialize foreground execution", error)
            finish("执行服务初始化失败：${error.javaClass.simpleName}", false)
            releaseTaskWakeLocks()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val x = startIntent.getIntExtra("x", 0)
        val y = startIntent.getIntExtra("y", 0)
        val savedWidth = startIntent.getIntExtra("screenWidth", 0)
        val savedHeight = startIntent.getIntExtra("screenHeight", 0)
        val savedDensity = startIntent.getIntExtra("densityDpi", 0)
        val savedRotation = startIntent.getIntExtra("rotation", -1)

        // Validate static prerequisites while there is still time to fix the task.
        val display = currentDisplaySignature()
        if (display.width != savedWidth || display.height != savedHeight ||
            display.densityDpi != savedDensity || display.rotation != savedRotation ||
            x < 0 || y < 0 || x >= display.width || y >= display.height) {
            finish("屏幕方向或显示参数发生变化，已取消以避免误点", false)
            releaseTaskWakeLocks()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (ScheduledClickAccessibilityService.instance == null) {
            finish("无障碍服务未连接，未执行点击", false)
            releaseTaskWakeLocks()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        waitThread = HandlerThread("ScheduledClickPrecision", Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
        waitHandler = Handler(waitThread!!.looper)
        waitHandler?.post {
            // Sleep for the coarse interval, then spin only for the final 1.5 ms.
            // This avoids burning a CPU core throughout the entire waiting period.
            while (!cancelled && !Thread.currentThread().isInterrupted) {
                val remainingNanos = targetElapsed * 1_000_000L - SystemClock.elapsedRealtimeNanos()
                if (remainingNanos <= 1_500_000L) break
                val sleepNanos = remainingNanos - 1_500_000L
                LockSupport.parkNanos(minOf(sleepNanos, 10_000_000L))
            }
            while (!cancelled && !Thread.currentThread().isInterrupted && SystemClock.elapsedRealtimeNanos() < targetElapsed * 1_000_000L) {
                // Final bounded spin; the display/CPU wake locks are already held.
            }
            if (!cancelled && !Thread.currentThread().isInterrupted) mainHandler.post {
                dispatchAtTarget(x, y, targetElapsed, startId)
            }
        }
        return START_STICKY
    }

    private fun dispatchAtTarget(x: Int, y: Int, targetElapsed: Long, startId: Int) {
        if (dispatchStarted || !getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
                .getBoolean("active", false)) return
        dispatchStarted = true
        val service = ScheduledClickAccessibilityService.instance
        if (service == null) {
            finish("无障碍服务在目标时间前断开，未执行点击", false)
            releaseTaskWakeLocks()
            stopSelf(startId)
            return
        }
        val dispatchElapsedNanos = SystemClock.elapsedRealtimeNanos()
        val dispatchEpoch = System.currentTimeMillis()
        val dispatchErrorNanos = dispatchElapsedNanos - targetElapsed * 1_000_000L
        val timeout = Runnable {
            finish("无障碍手势派发回调超时，执行结果未知", false, dispatchEpoch, System.currentTimeMillis(), dispatchErrorNanos / 1_000_000L)
            releaseTaskWakeLocks()
            stopSelf(startId)
        }
        gestureTimeout = timeout
        mainHandler.postDelayed(timeout, 3_000L)
        try {
            service.dispatchTap(x.toFloat(), y.toFloat()) { success ->
                mainHandler.removeCallbacks(timeout)
                gestureTimeout = null
                val completedEpoch = System.currentTimeMillis()
                val deviation = dispatchErrorNanos / 1_000_000.0
                val deviationText = when {
                    deviation > 0 -> "慢了 ${"%.1f".format(java.util.Locale.US, deviation)} ms"
                    deviation < 0 -> "快了 ${"%.1f".format(java.util.Locale.US, -deviation)} ms"
                    else -> "准时（0 ms）"
                }
                finish(if (success) "点击已触发，$deviationText" else "点击未成功，$deviationText",
                    success, dispatchEpoch, completedEpoch, dispatchErrorNanos / 1_000_000L)
                releaseTaskWakeLocks()
                stopSelf(startId)
            }
        } catch (error: Exception) {
            mainHandler.removeCallbacks(timeout)
            gestureTimeout = null
            Log.e(TAG, "Accessibility gesture dispatch failed", error)
            finish("无障碍手势派发异常：${error.javaClass.simpleName}", false, dispatchEpoch,
                System.currentTimeMillis(), dispatchErrorNanos / 1_000_000L)
            releaseTaskWakeLocks()
            stopSelf(startId)
        }
    }

    private fun acquireTaskWakeLocks() {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        // Keep the display awake and wake it if it was already asleep. This is intentionally
        // held only while a user-created task is active; it is released on every terminal path.
        val lock = power.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "$packageName:scheduled-click-screen"
        )
        lock.setReferenceCounted(false)
        lock.acquire()
        executionWakeLock = lock
    }

    @Suppress("DEPRECATION")
    private fun currentDisplaySignature(): DisplaySignature {
        val metrics = android.util.DisplayMetrics()
        val display = (getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay
        display.getRealMetrics(metrics)
        return DisplaySignature(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, display.rotation)
    }

    private data class DisplaySignature(val width: Int, val height: Int, val densityDpi: Int, val rotation: Int)

    private fun startForegroundCompat() {
        val channelId = "scheduled_click_channel"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(channelId, "定时点击任务", NotificationManager.IMPORTANCE_LOW))
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("定时点击任务")
            .setContentText("任务等待执行，屏幕保持唤醒")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else startForeground(NOTIFICATION_ID, notification)
    }

    private fun finish(status: String, success: Boolean, dispatchEpoch: Long = 0L,
                       completedEpoch: Long = 0L, dispatchErrorMillis: Long = 0L) {
        getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("active", false).putString("status", status)
            .putLong("dispatchEpochMs", dispatchEpoch).putLong("completedEpochMs", completedEpoch)
            .putLong("dispatchErrorNanos", dispatchErrorMillis * 1_000_000L).apply()
        sendBroadcast(Intent(ACTION_TASK_FINISHED).setPackage(packageName)
            .putExtra("success", success).putExtra("status", status)
            .putExtra("dispatchEpochMs", dispatchEpoch).putExtra("completedEpochMs", completedEpoch)
            .putExtra("dispatchErrorMillis", dispatchErrorMillis))
        stopForegroundCompat()
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else stopForeground(true)
    }

    private fun releaseTaskWakeLocks() {
        try { executionWakeLock?.let { if (it.isHeld) it.release() } }
        catch (error: Exception) { Log.w(TAG, "Unable to release display wake lock", error) }
        finally { executionWakeLock = null }
    }

    override fun onDestroy() {
        cancelled = true
        gestureTimeout?.let { mainHandler.removeCallbacks(it) }
        gestureTimeout = null
        waitThread?.quitSafely()
        waitThread = null
        waitHandler = null
        releaseTaskWakeLocks()
        stopForegroundCompat()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScheduledClickExec"
        private const val NOTIFICATION_ID = 42
        const val ACTION_TASK_FINISHED = "io.github.amchii.floatingclock.SCHEDULED_CLICK_FINISHED"
    }
}
