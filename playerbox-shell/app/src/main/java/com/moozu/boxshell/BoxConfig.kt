package com.moozu.boxshell

import moozu.playerbox.queue.QueueEntry
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

/**
 * 播放盒设置（纯 Kotlin，可在本机单元测试）。
 *
 * 云端地址 + 租户 + 门店 + 设备编号 + 设备密钥：后台"登记播放盒"（POST /admin-api/karaoke/device/register）返回设备编号和密钥，
 * 密钥只显示一次，只保存在本机加密存储（[SecretStore]）。
 *
 * @param mediaUrlTemplate 曲目媒体地址模板（可空）：曲目没带 mediaUrl（老云端 / 曲库适配器不提供）时用，
 *   有本地曲库服务器时填如 `http://192.168.1.20/songs/{provider}/{songId}.mp4`；都没有则显示"正在播放"占位画面并计时
 * @param placeholderSeconds 占位播放时曲目没带 durationSec 时每首播放多少秒
 */
data class BoxConfig(
    val baseUrl: String,
    val tenantId: String,
    val storeId: String,
    val deviceCode: String,
    val secret: String,
    val mediaUrlTemplate: String = "",
    val placeholderSeconds: Int = DEFAULT_PLACEHOLDER_SECONDS,
    /** 大屏上显示的包房号（如 "V301"）；拉取接口只返回包房内部 ID，所以在设置里填 */
    val roomLabel: String = "",
) {
    /** 校验，返回出错的字段（空 = 通过） */
    fun validate(): List<Field> = buildList {
        if (normalizeBaseUrl(baseUrl) == null) add(Field.BASE_URL)
        if (!ID.matches(tenantId)) add(Field.TENANT)
        if (!ID.matches(storeId)) add(Field.STORE)
        if (!DEVICE_CODE.matches(deviceCode)) add(Field.DEVICE)
        if (!SECRET.matches(secret)) add(Field.SECRET)
        if (mediaUrlTemplate.isNotBlank() && !(mediaUrlTemplate.startsWith("http://") ||
                mediaUrlTemplate.startsWith("https://") || mediaUrlTemplate.startsWith("file:/"))
        ) add(Field.MEDIA)
        if (placeholderSeconds !in 5..1800) add(Field.PLACEHOLDER)
        if (roomLabel.trim().length > 20) add(Field.ROOM)
    }

    /** 规范化后的设置（去空白、补 http://、去尾部斜杠、密钥转小写）；调用前先 [validate] */
    fun normalized(): BoxConfig = copy(
        baseUrl = normalizeBaseUrl(baseUrl) ?: baseUrl.trim(),
        tenantId = tenantId.trim(), storeId = storeId.trim(), deviceCode = deviceCode.trim(),
        secret = secret.trim().lowercase(), mediaUrlTemplate = mediaUrlTemplate.trim(),
    )

    /** 曲目媒体地址；没配模板或缺歌曲编号返回 null（走占位画面） */
    fun mediaUrl(provider: String?, songId: String?): String? {
        if (mediaUrlTemplate.isBlank() || songId.isNullOrBlank()) return null
        return mediaUrlTemplate.replace("{provider}", enc(provider ?: "")).replace("{songId}", enc(songId))
    }

    /** 曲目要播放的媒体地址：优先曲目自带的 mediaUrl（http/https），没有再用地址模板；都没有返回 null（走占位画面） */
    fun mediaFor(entry: QueueEntry): String? {
        val own = entry.mediaUrl?.trim()
        if (!own.isNullOrEmpty() && (own.startsWith("http://") || own.startsWith("https://"))) return own
        return mediaUrl(entry.provider, entry.songId)
    }

    /** 占位播放时长：曲目自带 durationSec 优先，没有用设置里的占位时长 */
    fun placeholderMsFor(entry: QueueEntry): Long =
        entry.durationSec?.takeIf { it > 0 }?.let { it * 1000L } ?: placeholderSeconds * 1000L

    enum class Field { BASE_URL, TENANT, STORE, DEVICE, SECRET, MEDIA, PLACEHOLDER, ROOM }

    companion object {
        const val DEFAULT_PLACEHOLDER_SECONDS = 240
        private val ID = Regex("^[1-9][0-9]{0,18}$")
        private val DEVICE_CODE = Regex("^[A-Za-z0-9_.-]{1,64}$")
        /** 后端派生的密钥是 64 位十六进制（HMAC-SHA256）；放宽到 32–128 位，前后空白忽略 */
        private val SECRET = Regex("^\\s*[0-9a-fA-F]{32,128}\\s*$")

        /** 云端地址：去空白、省略协议补 http://、去尾部斜杠和误填的 /admin-api；不合法返回 null */
        fun normalizeBaseUrl(raw: String?): String? {
            var s = raw?.trim().orEmpty()
            if (s.isEmpty()) return null
            if (!s.contains("://")) s = "http://$s"
            s = s.trimEnd('/').removeSuffix("/admin-api").trimEnd('/')
            val u = try {
                URI(s)
            } catch (e: Exception) {
                return null
            }
            if (u.scheme !in setOf("http", "https") || u.host.isNullOrBlank()) return null
            if (!u.query.isNullOrEmpty() || !u.fragment.isNullOrEmpty()) return null
            return s
        }

        /**
         * 解析登记二维码，两种格式：
         *  - `moozubox://bind?base=http://..&tenant=1&store=2&device=BOX-01&secret=abcd..`
         *  - JSON：`{"base":"..","tenant":1,"store":2,"deviceCode":"BOX-01","secret":".."}`（tenantId / storeId / device 也认）
         * 只给出部分字段时只覆盖这些字段（例如二维码里只有密钥）；无法识别返回 null。
         */
        fun parseBindCode(text: String, current: BoxConfig): BoxConfig? {
            val t = text.trim()
            val map: Map<String, String> = when {
                t.startsWith("{") -> try {
                    val o = JSONObject(t)
                    o.keys().asSequence().associateWith { o.get(it).toString() }
                } catch (e: Exception) {
                    return null
                }
                t.startsWith("moozubox://", ignoreCase = true) -> {
                    val q = t.substringAfter('?', "")
                    q.split('&').filter { it.contains('=') }.associate {
                        URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                            URLDecoder.decode(it.substringAfter('='), "UTF-8")
                    }
                }
                else -> return null
            }
            fun pick(vararg keys: String) = keys.firstNotNullOfOrNull { k -> map[k]?.takeIf { it.isNotBlank() } }
            val c = current.copy(
                baseUrl = pick("base", "baseUrl") ?: current.baseUrl,
                tenantId = pick("tenant", "tenantId") ?: current.tenantId,
                storeId = pick("store", "storeId") ?: current.storeId,
                deviceCode = pick("device", "deviceCode") ?: current.deviceCode,
                secret = pick("secret") ?: current.secret,
                roomLabel = pick("room", "roomLabel") ?: current.roomLabel,
            )
            return if (c == current && map.isEmpty()) null else c
        }

        private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}
