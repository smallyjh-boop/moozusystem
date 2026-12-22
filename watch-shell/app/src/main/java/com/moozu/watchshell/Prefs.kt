package com.moozu.watchshell

import android.content.Context

/** App 设置：手表版页面地址、圆屏、始终常亮 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("watch", Context.MODE_PRIVATE)

    /** 已保存的地址；没保存过用编译时默认值（app/build.gradle.kts 的 watchUrl） */
    var url: String?
        get() = sp.getString("url", null) ?: WatchConfig.normalizeUrl(BuildConfig.DEFAULT_WATCH_URL)
        set(v) = sp.edit().putString("url", v).apply()

    var round: Boolean
        get() = sp.getBoolean("round", false)
        set(v) = sp.edit().putBoolean("round", v).apply()

    /** 始终常亮（默认关：有钟时常亮、空闲时允许熄屏） */
    var alwaysOn: Boolean
        get() = sp.getBoolean("always_on", false)
        set(v) = sp.edit().putBoolean("always_on", v).apply()

    /** 断网入口（店内网关技师页，见 WatchConfig.offlineEntry）；没有网关 / 已退出登录为空 */
    var offlineEntry: String?
        get() = WatchConfig.offlineEntry(sp.getString("offline_entry", null))
        set(v) = sp.edit().putString("offline_entry", WatchConfig.offlineEntry(v)).apply()

    fun pageUrl(): String? = url?.let { WatchConfig.pageUrl(it, round) }
}
