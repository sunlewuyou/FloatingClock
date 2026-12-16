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
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat

/** Keeps the display awake for the complete user-requested scheduled-task waiting period. */
class ScheduledTaskKeepAwakeService : Service() {
    private var screenWakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("active", false)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        try {
            startForegroundCompat()
            acquireScreenWakeLock()
        } catch (error: Exception) {
            Log.e(TAG, "Unable to keep display awake for scheduled task", error)
            prefs.edit().putString(
                "screenKeepAwakeStatus",
                "屏幕常亮服务启动失败：${error.javaClass.simpleName}"
            ).apply()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        prefs.edit().putString("screenKeepAwakeStatus", "等待悬浮窗应用屏幕常亮窗口标志").apply()
        return START_STICKY
    }

    @Suppress("DEPRECATION")
    private fun acquireScreenWakeLock() {
        if (screenWakeLock?.isHeld == true) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        screenWakeLock = powerManager.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK,
            "$packageName:scheduled-task-screen"
        ).also { lock ->
            lock.setReferenceCounted(false)
            // Intentionally held until task completion/cancellation. This is distinct from
            // PARTIAL_WAKE_LOCK, which keeps the CPU awake but permits the display to turn off.
            lock.acquire()
        }
    }

    private fun startForegroundCompat() {
        val channelId = "scheduled_task_keep_awake_channel"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "定时任务屏幕常亮", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("定时点击任务运行中")
            .setContentText("等待目标时间，屏幕常亮由悬浮窗窗口保持")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun releaseScreenWakeLock() {
        try {
            screenWakeLock?.let { if (it.isHeld) it.release() }
        } catch (error: Exception) {
            Log.w(TAG, "Unable to release screen wake lock", error)
        } finally {
            screenWakeLock = null
        }
    }

    override fun onDestroy() {
        releaseScreenWakeLock()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScheduledTaskAwake"
        private const val NOTIFICATION_ID = 43
    }
}
