package com.moozu.watchshell

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机（及 App 升级后）自启：拉起前台服务和全屏页面（后台拉起页面需要"显示在其他应用上层"权限） */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        WatchService.start(context)
        if (Prefs(context).pageUrl() != null) {
            try {
                context.startActivity(
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
                // 没有悬浮窗权限时只起服务，技师点开 App 即可
            }
        }
    }
}

/** 每分钟定时唤醒：确保服务在跑，并让页面查一次"我的钟" */
class TickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        WatchService.start(context) // 内部会再排下一次唤醒
        MainActivity.tick()
    }
}
