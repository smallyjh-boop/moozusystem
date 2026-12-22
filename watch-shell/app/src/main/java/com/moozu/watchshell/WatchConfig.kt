package com.moozu.watchshell

import java.net.URI

/** 纯逻辑（不依赖 Android，单元测试覆盖）：手表版页面地址校验与拼接、振动时长限制。 */
object WatchConfig {
    const val WATCH_ROUTE = "#/pages-tech/watch"

    /**
     * 管理员输入 / 扫码得到的地址 → 规范化地址；不合法返回 null。
     * - 只允许 http / https，必须有主机名，不能含空白；
     * - 省略协议时补 http://（店内服务器多为局域网 http）；
     * - 只给了服务器根地址（没有 # 路由）时补上手表页路由 #/pages-tech/watch。
     */
    fun normalizeUrl(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null
        val withScheme = if (s.contains("://")) s else "http://$s"
        val uri = try {
            URI(withScheme)
        } catch (e: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrEmpty()) return null
        if (uri.port > 65535) return null
        if (withScheme.contains('#')) return withScheme
        val base = if (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") withScheme.trimEnd('/') + "/" else withScheme
        return base + WATCH_ROUTE
    }

    /** 圆屏：在路由的查询串里加 round=1（uni-app H5 用 hash 路由，参数在 # 后面） */
    fun pageUrl(url: String, round: Boolean): String {
        if (!round || url.contains("round=")) return url
        val hashAt = url.indexOf('#')
        val routePart = if (hashAt >= 0) url.substring(hashAt) else url
        val sep = if (routePart.contains('?')) "&" else "?"
        return url + sep + "round=1"
    }

    private val LAN_HOST = Regex("^(10\\.\\d{1,3}|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\.\\d{1,3}\\.\\d{1,3}$")

    /**
     * 断网入口（店内网关技师页，带员工断网凭证，由手表版页面在线时存进来）：只接受私网 IPv4 上的 /staff/ 页面，
     * 其他一律当作没有 —— 页面被篡改也不能让外壳打开别的网站。
     */
    fun offlineEntry(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.length > 4096 || s.any { it.isWhitespace() }) return null
        val uri = try {
            URI(s)
        } catch (e: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawPath != "/staff/") return null
        val host = uri.host ?: return null
        if (!LAN_HOST.matches(host) || host.split('.').any { it.toInt() > 255 }) return null
        if (uri.rawFragment?.contains("pass=") != true) return null
        return s
    }

    /** 主页面连续加载失败几次后改开断网入口：失败后每 5 秒重试一次，第 3 次失败约 10 秒，一时抖动不切换 */
    const val OFFLINE_AFTER_FAILS = 3

    /** 打开过断网入口又失败（手表没连店内 Wi-Fi 等）：先回到重连主页面，过一阵再试 */
    fun useOfflineEntry(mainFails: Int, entry: String?, msSinceEntryFailed: Long): Boolean =
        entry != null && mainFails >= OFFLINE_AFTER_FAILS && msSinceEntryFailed > 60_000

    /** 页面请求的振动时长限制在 50 毫秒到 5 秒 */
    fun clampVibrate(ms: Long): Long = ms.coerceIn(50L, 5000L)
}
