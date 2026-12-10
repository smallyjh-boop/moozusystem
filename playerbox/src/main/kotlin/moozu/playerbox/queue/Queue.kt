package moozu.playerbox.queue

import org.json.JSONArray
import org.json.JSONObject

/**
 * 点歌队列模型与状态机。与云端点歌层（backend/moozu-module-karaoke 的 QueueReducer / QueueState）同一套规则：
 * 云端镜像 = 播放盒最近回报的快照 + 依次重放尚未确认的指令，所以两边必须逐条一致（改规则要两边同步，见 docs/device-protocol.md）。
 */
data class QueueEntry(
    val entryId: String,
    val provider: String? = null,
    val songId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val requestedBy: Long? = null,
    val memberId: Long? = null,
    /** 曲目媒体地址（可空，曲库适配器给出；老云端没有此字段）：外壳优先用它播放 */
    val mediaUrl: String? = null,
    /** 曲目时长（秒，可空）：没有真实媒体时占位画面按它计时 */
    val durationSec: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("entryId", entryId)
        provider?.let { put("provider", it) }
        songId?.let { put("songId", it) }
        title?.let { put("title", it) }
        artist?.let { put("artist", it) }
        requestedBy?.let { put("requestedBy", it) }
        memberId?.let { put("memberId", it) }
        mediaUrl?.let { put("mediaUrl", it) }
        durationSec?.let { put("durationSec", it) }
    }

    companion object {
        fun fromJson(o: JSONObject?): QueueEntry? = o?.let {
            QueueEntry(
                entryId = it.getString("entryId"),
                provider = it.optStringOrNull("provider"),
                songId = it.optStringOrNull("songId"),
                title = it.optStringOrNull("title"),
                artist = it.optStringOrNull("artist"),
                requestedBy = it.optLongOrNull("requestedBy"),
                memberId = it.optLongOrNull("memberId"),
                mediaUrl = it.optStringOrNull("mediaUrl")?.takeIf { u -> u.isNotBlank() },
                durationSec = it.optLongOrNull("durationSec")?.takeIf { d -> d in 1..86_400 }?.toInt(),
            )
        }
    }
}

/** 包房播放状态 + 已点队列（不可变；每条指令产生新状态） */
data class QueueState(
    val nowPlaying: QueueEntry? = null,
    val items: List<QueueEntry> = emptyList(),
    val paused: Boolean = false,
    val vocal: String = VOCAL_ACCOMPANIMENT,
    val pitch: Int = 0,
) {
    fun containsEntry(entryId: String): Boolean =
        items.any { it.entryId == entryId } || nowPlaying?.entryId == entryId

    fun toJson(): JSONObject = JSONObject().apply {
        put("nowPlaying", nowPlaying?.toJson() ?: JSONObject.NULL)
        put("items", JSONArray(items.map { it.toJson() }))
        put("paused", paused)
        put("vocal", vocal)
        put("pitch", pitch)
    }

    companion object {
        const val VOCAL_ORIGINAL = "ORIGINAL"
        const val VOCAL_ACCOMPANIMENT = "ACCOMPANIMENT"
        const val PITCH_LIMIT = 5

        fun fromJson(o: JSONObject?): QueueState {
            if (o == null) return QueueState()
            val arr = o.optJSONArray("items") ?: JSONArray()
            return QueueState(
                nowPlaying = if (o.isNull("nowPlaying")) null else QueueEntry.fromJson(o.optJSONObject("nowPlaying")),
                items = (0 until arr.length()).mapNotNull { QueueEntry.fromJson(arr.optJSONObject(it)) },
                paused = o.optBoolean("paused", false),
                vocal = o.optString("vocal", VOCAL_ACCOMPANIMENT),
                pitch = o.optInt("pitch", 0),
            )
        }
    }
}

/**
 * 云端发给播放盒的一条指令。commandId 未确认时带同一 ID 重发（播放盒按 ID 幂等）；seq 是会话队列递增序号，按序执行。
 * type：ADD / TOP / REMOVE，或播放控制 PLAY / PAUSE / NEXT / REPLAY / VOCAL_ORIGINAL / VOCAL_ACCOMPANIMENT / PITCH_UP / PITCH_DOWN
 */
data class QueueCommand(
    val commandId: String,
    val seq: Long,
    val type: String,
    val entry: QueueEntry? = null,
    val entryId: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("commandId", commandId)
        put("seq", seq)
        put("type", type)
        entry?.let { put("entry", it.toJson()) }
        entryId?.let { put("entryId", it) }
    }

    companion object {
        fun fromJson(o: JSONObject) = QueueCommand(
            commandId = o.getString("commandId"),
            seq = o.getLong("seq"),
            type = o.getString("type"),
            entry = QueueEntry.fromJson(o.optJSONObject("entry")),
            entryId = o.optStringOrNull("entryId"),
        )
    }
}

/** 队列状态机（纯函数）。对不存在的条目做置顶 / 删除是空操作（播放盒这边可能已经唱完或删掉了），保证重放不报错 */
object QueueReducer {

    fun apply(state: QueueState, cmd: QueueCommand): QueueState = when (cmd.type) {
        "ADD" -> {
            val e = cmd.entry
            if (e == null || state.containsEntry(e.entryId)) state
            else if (state.nowPlaying == null && state.items.isEmpty()) {
                // 空房间点第一首直接开唱
                state.copy(nowPlaying = e, paused = false)
            } else state.copy(items = state.items + e)
        }
        "TOP" -> {
            val found = state.items.firstOrNull { it.entryId == cmd.entryId }
            if (found == null) state else state.copy(items = listOf(found) + state.items.filter { it !== found })
        }
        "REMOVE" -> {
            val idx = state.items.indexOfFirst { it.entryId == cmd.entryId }
            if (idx < 0) state else state.copy(items = state.items.filterIndexed { i, _ -> i != idx })
        }
        "NEXT" -> next(state)
        "PLAY" -> (if (state.nowPlaying == null) next(state) else state).copy(paused = false)
        "PAUSE" -> state.copy(paused = state.nowPlaying != null)
        "REPLAY" -> state.copy(paused = false)
        "VOCAL_ORIGINAL" -> state.copy(vocal = QueueState.VOCAL_ORIGINAL)
        "VOCAL_ACCOMPANIMENT" -> state.copy(vocal = QueueState.VOCAL_ACCOMPANIMENT)
        "PITCH_UP" -> state.copy(pitch = minOf(QueueState.PITCH_LIMIT, state.pitch + 1))
        "PITCH_DOWN" -> state.copy(pitch = maxOf(-QueueState.PITCH_LIMIT, state.pitch - 1))
        else -> throw IllegalArgumentException("未知指令类型：${cmd.type}")
    }

    /** 切歌：下一首开唱，升降调归零；队列空则停止 */
    fun next(s: QueueState): QueueState =
        s.copy(nowPlaying = s.items.firstOrNull(), items = s.items.drop(1), paused = false, pitch = 0)
}

internal fun JSONObject.optStringOrNull(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null

internal fun JSONObject.optLongOrNull(key: String): Long? = if (has(key) && !isNull(key)) getLong(key) else null
