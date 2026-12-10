package moozu.playerbox.net

import moozu.playerbox.queue.QueueCommand
import moozu.playerbox.queue.QueueState
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 拉指令响应（点歌层设备接口 /karaoke/device-api/pull，见 docs/device-protocol.md） */
data class PullResponse(
    val sessionId: Long?,
    val roomId: Long?,
    val seq: Long,
    val resync: Boolean,
    val state: QueueState?,
    val commands: List<QueueCommand>,
) {
    companion object {
        fun fromJson(o: JSONObject): PullResponse {
            val arr = o.optJSONArray("commands") ?: JSONArray()
            return PullResponse(
                sessionId = o.optLongOrNull("sessionId"),
                roomId = o.optLongOrNull("roomId"),
                seq = o.optLong("seq"),
                resync = o.optBoolean("resync"),
                state = if (o.isNull("state") || !o.has("state")) null else QueueState.fromJson(o.optJSONObject("state")),
                commands = (0 until arr.length()).map { QueueCommand.fromJson(arr.getJSONObject(it)) },
            )
        }
    }
}

/** 回报（快照 + 已执行 seq + 回报序号） */
data class ReportRequest(val sessionId: Long, val appliedSeq: Long, val reportNo: Long, val state: QueueState) {
    fun toJson(): JSONObject = JSONObject().put("sessionId", sessionId).put("appliedSeq", appliedSeq)
        .put("reportNo", reportNo).put("state", state.toJson())
}

data class ReportResponse(val accepted: Boolean, val ackedSeq: Long, val seq: Long, val version: Long)

/** 云端业务错误（code != 0） */
class CloudException(val code: Int, message: String) : Exception(message)

/** 播放盒与云端点歌层的设备接口 */
interface KaraokeDeviceApi {
    /** 长轮询拉指令；网络不通抛 IOException */
    fun pull(sessionId: Long?, appliedSeq: Long, waitMs: Long): PullResponse
    fun report(req: ReportRequest): ReportResponse
    fun score(sessionId: Long, entryId: String, score: Double)
}

/** 设备签名（与后端 DeviceCrypto / 点歌层 DeviceAuthenticator、Go 网关同一算法） */
object DeviceSigner {
    fun sign(secret: String, deviceCode: String, storeId: String, tsMs: Long, nonce: String, method: String,
             uri: String, body: ByteArray): String {
        val text = listOf(deviceCode, storeId, tsMs.toString(), nonce, method.uppercase(), uri, sha256Hex(body))
            .joinToString("\n")
        return hmacHex(secret, text)
    }

    fun hmacHex(key: String, text: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(text.toByteArray(Charsets.UTF_8)).toHex()
    }

    fun sha256Hex(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).toHex()

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private val random = SecureRandom()

    fun nonce(): String = ByteArray(12).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
}

/**
 * HTTP 实现（HttpURLConnection：Android 与 JVM 都可用）。
 *
 * @param basePath 设备接口前缀，默认点歌层 /admin-api/karaoke/device-api
 */
class HttpKaraokeDeviceApi(
    private val baseUrl: String,
    private val tenantId: String,
    private val storeId: String,
    private val deviceCode: String,
    private val secret: String,
    private val basePath: String = "/admin-api/karaoke/device-api",
    private val nowMs: () -> Long = System::currentTimeMillis,
) : KaraokeDeviceApi {

    override fun pull(sessionId: Long?, appliedSeq: Long, waitMs: Long): PullResponse {
        val body = JSONObject().put("sessionId", sessionId ?: JSONObject.NULL).put("appliedSeq", appliedSeq)
            .put("waitMs", waitMs)
        return PullResponse.fromJson(post("pull", body, (waitMs + 10_000).toInt()))
    }

    override fun report(req: ReportRequest): ReportResponse {
        val o = post("report", req.toJson(), 10_000)
        return ReportResponse(o.optBoolean("accepted"), o.optLong("ackedSeq"), o.optLong("seq"), o.optLong("version"))
    }

    override fun score(sessionId: Long, entryId: String, score: Double) {
        post("score", JSONObject().put("sessionId", sessionId).put("entryId", entryId).put("score", score), 10_000)
    }

    private fun post(path: String, body: JSONObject, readTimeoutMs: Int): JSONObject {
        val data = body.toString().toByteArray(Charsets.UTF_8)
        val uri = "$basePath/$path"
        val ts = nowMs()
        val nonce = DeviceSigner.nonce()
        val conn = URI(baseUrl.trimEnd('/') + uri).toURL().openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 5_000
            conn.readTimeout = readTimeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("tenant-id", tenantId)
            conn.setRequestProperty("X-Device-Store", storeId)
            conn.setRequestProperty("X-Device-Id", deviceCode)
            conn.setRequestProperty("X-Device-Ts", ts.toString())
            conn.setRequestProperty("X-Device-Nonce", nonce)
            conn.setRequestProperty("X-Device-Sign",
                DeviceSigner.sign(secret, deviceCode, storeId, ts, nonce, "POST", uri, data))
            conn.outputStream.use { it.write(data) }
            val text = (if (conn.responseCode >= 400) conn.errorStream else conn.inputStream)
                ?.bufferedReader()?.use { it.readText() } ?: throw IOException("HTTP ${conn.responseCode} 无响应体")
            val r = JSONObject(text)
            val code = r.optInt("code", -1)
            if (code != 0) throw CloudException(code, r.optString("msg"))
            return r.optJSONObject("data") ?: JSONObject()
        } finally {
            conn.disconnect()
        }
    }
}

private fun JSONObject.optLongOrNull(key: String): Long? = if (has(key) && !isNull(key)) optLong(key) else null
