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

/** Keeps the display awake for the full waiting/execution lifetime of an active scheduled task. */
class ScheduledTaskKeepAwakeService : Service() {
    private var screenWakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("active", false)) {
            stopForegroundCompat()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        return try {
            startForegroundCompat()
            acquireScreenWakeLock()
            Log.i(TAG, "Screen keep-awake active startId=$startId")
            START_STICKY
        } catch (error: Exception) {
            Log.e(TAG, "Unable to keep screen awake for scheduled task", error)
            releaseScreenWakeLock()
            stopForegroundCompat()
            stopSelf(startId)
            START_NOT_STICKY
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireScreenWakeLock() {
        if (screenWakeLock?.isHeld == true) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        // A screen-level lock is required here: PARTIAL_WAKE_LOCK only keeps the CPU awake.
        // DIM keeps the display on without forcing maximum brightness for the whole wait.
        val lock = powerManager.newWakeLock(
            PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "$packageName:scheduled-task-screen"
        )
        lock.setReferenceCounted(false)
        lock.acquire()
        screenWakeLock = lock
    }

    private fun startForegroundCompat() {
        val channelId = "scheduled_task_keep_awake_channel"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "定时任务屏幕保持", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("定时任务进行中")
            .setContentText("等待目标时间，屏幕保持唤醒（可自动调暗）")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else stopForeground(true)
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
        stopForegroundCompat()
        Log.i(TAG, "Screen keep-awake released")
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScheduledTaskAwake"
        private const val NOTIFICATION_ID = 43
    }
}
