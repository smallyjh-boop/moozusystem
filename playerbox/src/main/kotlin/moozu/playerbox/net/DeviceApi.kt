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
class CloudException(val code: Int, message: String) : Exception(message) {
    /** 云端明确拒绝本设备身份（已停用 / 吊销，或密钥失效）：重试不会好，应停止同步、提示重新绑定 */
    val credentialRejected: Boolean get() = code in CREDENTIAL_REJECTED_CODES

    companion object {
        /** 点歌层播放盒已停用 */
        const val DEVICE_REVOKED = 1_108_003_004
        /** 点歌层播放盒身份无效（设备不存在 / 签名不正确，如密钥已轮换） */
        const val DEVICE_CREDENTIAL_INVALID = 1_108_003_005
        /** 设备通道（moozu-module-device）设备已吊销 */
        const val CHANNEL_DEVICE_REVOKED = 1_131_000_001
        val CREDENTIAL_REJECTED_CODES = setOf(DEVICE_REVOKED, DEVICE_CREDENTIAL_INVALID, CHANNEL_DEVICE_REVOKED)
    }
}

/** 播放盒与云端点歌层的设备接口 */
interface KaraokeDeviceApi {
    /** 长轮询拉指令；网络不通抛 IOException */
    fun pull(sessionId: Long?, appliedSeq: Long, waitMs: Long): PullResponse
    fun report(req: ReportRequest): ReportResponse
    fun score(sessionId: Long, entryId: String, score: Double)

    /** 中止进行中的请求（长轮询）并不再发起新请求；用于停止同步时让同步线程尽快退出。默认什么都不做 */
    fun close() {}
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

    private val active = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<HttpURLConnection, Boolean>())

    @Volatile
    private var closed = false

    /** 断开进行中的连接（阻塞在长轮询里的线程马上抛 IOException），之后的请求直接失败 */
    override fun close() {
        closed = true
        active.toList().forEach { runCatching { it.disconnect() } }
    }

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
        if (closed) throw IOException("已停止")
        val conn = URI(baseUrl.trimEnd('/') + uri).toURL().openConnection() as HttpURLConnection
        active += conn
        try {
            if (closed) throw IOException("已停止")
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
            active -= conn
            conn.disconnect()
        }
    }
}

private fun JSONObject.optLongOrNull(key: String): Long? = if (has(key) && !isNull(key)) optLong(key) else null
