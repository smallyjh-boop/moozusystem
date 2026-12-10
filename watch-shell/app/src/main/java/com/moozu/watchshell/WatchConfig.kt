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

    /** 页面请求的振动时长限制在 50 毫秒到 5 秒 */
    fun clampVibrate(ms: Long): Long = ms.coerceIn(50L, 5000L)
}
