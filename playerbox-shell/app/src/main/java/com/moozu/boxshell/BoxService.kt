package com.moozu.boxshell

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import moozu.playerbox.core.FileStorage
import moozu.playerbox.core.PlayerBoxCore
import moozu.playerbox.net.HttpKaraokeDeviceApi
import java.io.File

/** 进程内唯一的运行时：前台服务创建，播放界面读取 */
object Box {
    @Volatile
    var engine: BoxEngine? = null
    @Volatile
    var driver: AndroidDriver? = null
    @Volatile
    var config: BoxConfig? = null
}

/**
 * 前台服务 + 常驻通知保活：持有播放盒核心（状态文件 filesDir/box.json，断电重启恢复本地队列）、同步线程和播放器；
 * 主线程每 300 ms 推进一次播放（界面不在前台也照常计时切歌、回报）。网络恢复时立即同步。
 * AlarmManager 每分钟兜底拉起（进程被杀后 START_STICKY 之外的保险）。
 */
class BoxService : Service() {

    companion object {
        private const val TAG = "MoozuBox"
        private const val CHANNEL = "box"
        private const val TICK_MS = 300L
        private const val ALARM_MS = 60_000L

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, BoxService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "start service failed", e)
            }
            val pi = PendingIntent.getBroadcast(
                ctx, 0, Intent(ctx, AlarmReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            ctx.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + ALARM_MS, pi
            )
        }

        /** 设置改了：重建引擎 */
        fun restart(ctx: Context) {
            ctx.stopService(Intent(ctx, BoxService::class.java))
            start(ctx)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private val tick = object : Runnable {
        override fun run() {
            try {
                Box.engine?.tick()
            } catch (e: Exception) {
                Log.e(TAG, "tick", e)
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, PlayerActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.service_running))
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "moozu:box").apply { setReferenceCounted(false); acquire() }

        val cfg = BoxPrefs(this).load().normalized()
        if (cfg.validate().isEmpty()) {
            Box.config = cfg
            val driver = AndroidDriver { Box.config ?: cfg }
            val core = PlayerBoxCore(FileStorage(File(filesDir, "box.json")))
            val api = HttpKaraokeDeviceApi(cfg.baseUrl, cfg.tenantId, cfg.storeId, cfg.deviceCode, cfg.secret)
            val engine = BoxEngine(core, api, driver, log = { Log.i(TAG, it) })
            Box.driver = driver
            Box.engine = engine
            engine.start()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = engine.wakeNow()
            }
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb)
            netCallback = cb
            handler.post(tick)
        } else {
            Log.w(TAG, "未完成设置，服务只保活不同步")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        netCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        Box.engine?.stop()
        Box.driver?.apply(PlayerAction.Stop)
        Box.engine = null
        Box.driver = null
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

/** 开机（及 App 升级后）自启：拉起前台服务和全屏播放界面（后台拉起界面需要"显示在其他应用上层"权限） */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        BoxService.start(context)
        try {
            context.startActivity(Intent(context, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            // 没有悬浮窗权限时只起服务（照常同步、计时、回报），开机后手动点开 App 即可
        }
    }
}

/** 每分钟兜底：确保服务在跑 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = BoxService.start(context)
}
