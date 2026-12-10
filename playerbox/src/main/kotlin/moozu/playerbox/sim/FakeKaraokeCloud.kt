package moozu.playerbox.sim

import moozu.playerbox.net.CloudException
import moozu.playerbox.net.KaraokeDeviceApi
import moozu.playerbox.net.PullResponse
import moozu.playerbox.net.ReportRequest
import moozu.playerbox.net.ReportResponse
import moozu.playerbox.queue.QueueCommand
import moozu.playerbox.queue.QueueEntry
import moozu.playerbox.queue.QueueReducer
import moozu.playerbox.queue.QueueState
import java.io.IOException
import java.util.UUID

/**
 * 内存版云端点歌层（测试与 --fake 演示用），行为对齐 moozu-module-karaoke：
 * 指令按会话递增 seq；拉取返回 appliedSeq 之后的全部指令（未确认的带同一 ID 重发）；会话不同返回 resync + 基线；
 * 回报序号旧的丢弃；镜像 = 回报快照 + 重放未确认指令。可模拟断网（online=false 时抛 IOException）。
 */
class FakeKaraokeCloud(var roomId: Long = 1L) : KaraokeDeviceApi {

    @Volatile
    var online = true

    /** 模拟云端拒绝设备身份（如 CloudException.DEVICE_REVOKED）；null = 正常 */
    @Volatile
    var rejectCode: Int? = null
    var sessionId: Long? = null
        private set
    private var seq = 0L
    private val commands = mutableListOf<QueueCommand>()
    private var lastReportNo = 0L
    var ackedSeq = 0L
        private set
    var reported: QueueState? = null
        private set
    var mirror: QueueState = QueueState()
        private set
    val scores = mutableListOf<Triple<Long, String, Double>>()
    var pulls = 0
        private set

    @Synchronized
    fun openSession(id: Long) {
        sessionId = id
        seq = 0
        commands.clear()
        ackedSeq = 0
        reported = null
        mirror = QueueState()
    }

    @Synchronized
    fun closeSession() {
        sessionId = null
    }

    /** 云端下发一条指令（点歌、切歌…），返回指令 */
    @Synchronized
    fun command(type: String, entry: QueueEntry? = null, entryId: String? = null): QueueCommand {
        val c = QueueCommand(UUID.randomUUID().toString(), ++seq, type, entry, entryId)
        commands += c
        mirror = QueueReducer.apply(mirror, c)
        return c
    }

    fun song(title: String): QueueCommand =
        command("ADD", QueueEntry(UUID.randomUUID().toString(), "MOCK", "s-$title", title, "歌手"))

    @Synchronized
    override fun pull(sessionId: Long?, appliedSeq: Long, waitMs: Long): PullResponse {
        if (!online) throw IOException("模拟断网")
        rejectCode?.let { throw CloudException(it, "模拟拒绝") }
        pulls++
        val sid = this.sessionId ?: return PullResponse(null, roomId, 0, sessionId != null, QueueState(), emptyList())
        if (sid != sessionId) {
            // 基线 = 最近回报 + 重放未确认指令（即 seq 时刻的状态）
            return PullResponse(sid, roomId, seq, true, rebuild(), emptyList())
        }
        return PullResponse(sid, roomId, seq, false, null, commands.filter { it.seq > appliedSeq })
    }

    @Synchronized
    override fun report(req: ReportRequest): ReportResponse {
        if (!online) throw IOException("模拟断网")
        rejectCode?.let { throw CloudException(it, "模拟拒绝") }
        if (req.sessionId != sessionId || req.reportNo <= lastReportNo) {
            return ReportResponse(false, ackedSeq, seq, 0)
        }
        lastReportNo = req.reportNo
        ackedSeq = req.appliedSeq
        reported = req.state
        mirror = rebuild()
        return ReportResponse(true, ackedSeq, seq, lastReportNo)
    }

    @Synchronized
    override fun score(sessionId: Long, entryId: String, score: Double) {
        if (!online) throw IOException("模拟断网")
        scores += Triple(sessionId, entryId, score)
    }

    private fun rebuild(): QueueState =
        commands.filter { it.seq > ackedSeq }.fold(reported ?: QueueState()) { s, c -> QueueReducer.apply(s, c) }
}
