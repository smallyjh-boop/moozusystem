package moozu.playerbox.core

import moozu.playerbox.net.PullResponse
import moozu.playerbox.net.ReportRequest
import moozu.playerbox.queue.QueueCommand
import moozu.playerbox.queue.QueueReducer
import moozu.playerbox.queue.QueueState
import org.json.JSONArray
import org.json.JSONObject

/**
 * 播放盒核心：本地点歌队列（以本地为准，断网照样能唱）。
 *
 *  - 云端指令按 seq 顺序执行；seq <= 已执行的忽略；同一指令 ID 只执行一次（重发幂等）；出现缺口（seq 跳号）停下等下次拉取补齐
 *  - 本地操作（唱完自动切歌、遥控器暂停 / 切歌）直接改本地状态，标记"待回报"；断网期间只保留最新快照（快照即全部状态，不需要逐条缓冲）
 *  - 回报 = 队列快照 + 已执行到的 seq（即确认）+ 回报序号（单调递增，重启后从云端时间毫秒继续，云端丢弃旧回报）
 *  - 换会话 / 转房 / 换机：云端返回 resync，播放盒丢弃本地队列，用云端基线重建
 *  - 打分等事件按本地队列缓冲，联网后补发
 *  状态持久化在 [Storage]（Android 上换成应用私有目录文件），断电重启后恢复。线程安全（所有公开方法加锁）。
 */
class PlayerBoxCore(private val storage: Storage, private val nowMs: () -> Long = System::currentTimeMillis) {

    data class Score(val sessionId: Long, val entryId: String, val score: Double)

    var sessionId: Long? = null
        private set
    var roomId: Long? = null
        private set
    var appliedSeq: Long = 0
        private set
    var state: QueueState = QueueState()
        private set
    var lastReportNo: Long = 0
        private set

    /** 有未回报的变化 */
    var dirty: Boolean = false
        private set

    private val seenCommandIds = LinkedHashSet<String>()
    private val pendingScores = ArrayDeque<Score>()
    private val lock = Any()

    /** 已关闭：之后的拉取结果、本地操作都不再改状态、不再写存储（停止 / 重启服务时旧线程可能还没退出，防止旧状态写回） */
    @Volatile
    var closed: Boolean = false
        private set

    init {
        storage.load()?.let { restore(it) }
    }

    /** 关闭核心：之后所有修改都被忽略（同一存储交给新的核心实例前调用） */
    fun close() = synchronized(lock) { closed = true }

    /** 处理一次拉取结果；返回本次实际执行的指令数 */
    fun onPull(resp: PullResponse): Int = synchronized(lock) {
        if (closed) return 0
        roomId = resp.roomId
        if (resp.sessionId == null) {
            // 包房空闲：清空本地队列
            if (sessionId != null || state != QueueState()) {
                sessionId = null
                appliedSeq = 0
                state = QueueState()
                seenCommandIds.clear()
                dirty = false
                persist()
            }
            return 0
        }
        if (resp.resync || resp.sessionId != sessionId) {
            sessionId = resp.sessionId
            state = resp.state ?: QueueState()
            appliedSeq = resp.seq
            seenCommandIds.clear()
            dirty = true // 回报基线，云端据此确认
        }
        var applied = 0
        for (cmd in resp.commands.sortedBy { it.seq }) {
            if (cmd.seq <= appliedSeq) continue
            if (cmd.seq != appliedSeq + 1) break // 缺口：等下次拉取从 appliedSeq 之后补齐
            if (seenCommandIds.add(cmd.commandId)) {
                state = QueueReducer.apply(state, cmd)
                applied++
            }
            appliedSeq = cmd.seq
            dirty = true
        }
        trimSeen()
        persist()
        applied
    }

    /** 本地操作（遥控器 / 屏幕）：与云端指令同一套状态机；指令 ID 用本地前缀，不进已执行集合 */
    fun local(type: String): QueueState = synchronized(lock) {
        if (closed) return state
        state = QueueReducer.apply(state, QueueCommand("local-" + nowMs(), 0, type))
        dirty = true
        persist()
        state
    }

    /** 当前歌曲唱完：本地自动切歌 */
    fun songFinished(): QueueState = local("NEXT")

    fun addScore(entryId: String, score: Double) = synchronized(lock) {
        if (closed) return@synchronized
        val sid = sessionId ?: return@synchronized
        pendingScores.addLast(Score(sid, entryId, score))
        while (pendingScores.size > 200) pendingScores.removeFirst()
        persist()
    }

    fun peekScore(): Score? = synchronized(lock) { pendingScores.firstOrNull() }

    fun scoreSent(s: Score) = synchronized(lock) {
        if (pendingScores.firstOrNull() == s) {
            pendingScores.removeFirst()
            persist()
        }
    }

    /** 生成回报（不清 dirty；回报成功后调用 [reported]） */
    fun snapshot(): ReportRequest? = synchronized(lock) {
        if (closed) return@synchronized null
        val sid = sessionId ?: return@synchronized null
        lastReportNo = maxOf(lastReportNo + 1, nowMs())
        persist()
        ReportRequest(sid, appliedSeq, lastReportNo, state)
    }

    /** 回报已被云端接收（或被判定为旧回报）：同一快照之后没有新变化才清 dirty */
    fun reported(req: ReportRequest) = synchronized(lock) {
        if (req.sessionId == sessionId && req.appliedSeq == appliedSeq && req.state == state) {
            dirty = false
            persist()
        }
    }

    // ==================== 持久化 ====================

    private fun trimSeen() {
        while (seenCommandIds.size > 500) seenCommandIds.remove(seenCommandIds.first())
    }

    private fun persist() {
        if (closed) return
        storage.save(JSONObject().apply {
            put("sessionId", sessionId ?: JSONObject.NULL)
            put("roomId", roomId ?: JSONObject.NULL)
            put("appliedSeq", appliedSeq)
            put("state", state.toJson())
            put("lastReportNo", lastReportNo)
            put("dirty", dirty)
            put("seen", JSONArray(seenCommandIds.toList()))
            put("scores", JSONArray(pendingScores.map {
                JSONObject().put("sessionId", it.sessionId).put("entryId", it.entryId).put("score", it.score)
            }))
        })
    }

    private fun restore(o: JSONObject) {
        sessionId = if (o.isNull("sessionId")) null else o.optLong("sessionId")
        roomId = if (o.isNull("roomId")) null else o.optLong("roomId")
        appliedSeq = o.optLong("appliedSeq")
        state = QueueState.fromJson(o.optJSONObject("state"))
        lastReportNo = o.optLong("lastReportNo")
        dirty = o.optBoolean("dirty")
        o.optJSONArray("seen")?.let { a -> (0 until a.length()).forEach { seenCommandIds.add(a.getString(it)) } }
        o.optJSONArray("scores")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }
                .forEach { pendingScores.addLast(Score(it.getLong("sessionId"), it.getString("entryId"), it.getDouble("score"))) }
        }
    }
}
