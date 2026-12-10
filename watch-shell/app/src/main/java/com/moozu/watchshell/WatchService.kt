package com.moozu.watchshell

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/**
 * 前台服务 + 常驻通知保活：持有部分唤醒锁（熄屏后 CPU 不睡），每 15 秒让页面查一次"我的钟"；
 * 另用 AlarmManager 每分钟唤醒一次兜底（进程被杀后重新拉起服务）。需要加入电池优化白名单，Doze 下才有网络。
 */
class WatchService : Service() {

    companion object {
        private const val TAG = "MoozuWatch"
        private const val CHANNEL = "watch"
        private const val TICK_MS = 15_000L
        private const val ALARM_MS = 60_000L
        private const val WAKE_MS = 2 * 60_000L

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, WatchService::class.java))
            } catch (e: Exception) {
                // Android 12+ 后台启动前台服务受限（加入电池优化白名单后豁免）
                Log.w(TAG, "start service failed", e)
            }
            scheduleAlarm(ctx)
        }

        fun scheduleAlarm(ctx: Context) {
            val pi = PendingIntent.getBroadcast(
                ctx, 0, Intent(ctx, TickReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            ctx.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + ALARM_MS, pi
            )
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private val tick = object : Runnable {
        override fun run() {
            wakeLock?.acquire(WAKE_MS) // 续期，进程卡死时最多再持有 2 分钟
            MainActivity.tick()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.service_running))
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "moozu:watch")
            .apply { setReferenceCounted(false) }
        handler.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
