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
import android.util.Log
import androidx.core.app.NotificationCompat

/** Keeps the user-requested task visible in the foreground notification. The visible overlay window owns FLAG_KEEP_SCREEN_ON. */
class ScheduledTaskKeepAwakeService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences(ScheduledClickReceiver.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("active", false)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        try {
            startForegroundCompat()
        } catch (error: Exception) {
            Log.e(TAG, "Unable to keep display awake for scheduled task", error)
            prefs.edit().putString(
                "screenKeepAwakeStatus",
                "屏幕常亮服务启动失败：${error.javaClass.simpleName}"
            ).apply()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        prefs.edit().putString("screenKeepAwakeStatus", "前台服务运行中；屏幕常亮由可见悬浮窗窗口标志负责").apply()
        return START_STICKY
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
            .setContentText("等待目标时间；屏幕常亮由可见悬浮窗保持")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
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
