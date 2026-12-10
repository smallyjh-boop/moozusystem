package com.moozu.boxshell

import moozu.playerbox.net.KaraokeDeviceApi
import moozu.playerbox.net.PullResponse
import moozu.playerbox.net.ReportRequest
import moozu.playerbox.net.ReportResponse
import moozu.playerbox.queue.QueueEntry
import moozu.playerbox.queue.QueueState

/** 播放器动作（由队列状态变化推出来，见 [PlaybackPlanner]） */
sealed class PlayerAction {
    data class Start(val entry: QueueEntry, val vocal: String, val pitch: Int, val paused: Boolean) : PlayerAction()
    object Stop : PlayerAction()
    object Pause : PlayerAction()
    object Resume : PlayerAction()
    /** 重唱：从头开始 */
    object Restart : PlayerAction()
    data class SetVocal(val vocal: String) : PlayerAction()
    data class SetPitch(val pitch: Int) : PlayerAction()

    override fun toString(): String = javaClass.simpleName
}

/**
 * 指令 → 播放动作：比较"播放器上一次已执行到的状态"和核心当前状态。
 * 核心以本地队列为准，云端指令和遥控器操作最后都体现为状态变化：换了当前歌曲 = 切歌 / 开唱，paused 变化 = 暂停 / 继续，
 * vocal 变化 = 原唱 / 伴唱，pitch 变化 = 升降调。只有"重唱"（REPLAY）不改状态，由 [CommandTap] 单独标记后传入 [replay]。
 */
object PlaybackPlanner {
    fun plan(prev: QueueState, cur: QueueState, replay: Boolean): List<PlayerAction> {
        val p = prev.nowPlaying
        val c = cur.nowPlaying ?: return if (p != null) listOf(PlayerAction.Stop) else emptyList()
        if (p?.entryId != c.entryId) return listOf(PlayerAction.Start(c, cur.vocal, cur.pitch, cur.paused))
        val out = mutableListOf<PlayerAction>()
        if (replay) out += PlayerAction.Restart
        if (cur.vocal != prev.vocal) out += PlayerAction.SetVocal(cur.vocal)
        if (cur.pitch != prev.pitch) out += PlayerAction.SetPitch(cur.pitch)
        if (cur.paused != prev.paused) out += if (cur.paused) PlayerAction.Pause else PlayerAction.Resume
        return out
    }
}

/**
 * 包一层设备接口，记下拉到的"重唱"指令（会话 + seq）：REPLAY 不改变队列状态，播放器只能靠指令本身知道要从头唱。
 * 只记核心会执行的那些（seq 大于拉取时已执行到的 seq；resync 时大于基线 seq），核心执行到该 seq 后由 [takeReplay] 取走一次。
 */
class CommandTap(private val inner: KaraokeDeviceApi) : KaraokeDeviceApi {
    private val replays = LinkedHashSet<Pair<Long, Long>>()

    override fun pull(sessionId: Long?, appliedSeq: Long, waitMs: Long): PullResponse {
        val r = inner.pull(sessionId, appliedSeq, waitMs)
        val sid = r.sessionId ?: return r
        val from = if (r.resync || sid != sessionId) r.seq else appliedSeq
        synchronized(replays) {
            r.commands.filter { it.type == "REPLAY" && it.seq > from }.forEach { replays += sid to it.seq }
        }
        return r
    }

    override fun report(req: ReportRequest): ReportResponse = inner.report(req)

    override fun score(sessionId: Long, entryId: String, score: Double) = inner.score(sessionId, entryId, score)

    override fun close() = inner.close()

    /** 核心已执行到 [appliedSeq] 时，有没有尚未处理的重唱；别的会话的记录直接丢弃 */
    fun takeReplay(sessionId: Long?, appliedSeq: Long): Boolean = synchronized(replays) {
        val due = replays.filter { it.first != sessionId || it.second <= appliedSeq }
        replays.removeAll(due.toSet())
        due.any { it.first == sessionId }
    }
}

/** 播放器（Android 上是 MediaPlayer + 占位画面；本机测试 / 端到端用 [PlaceholderDriver]）。所有方法在同一线程调用 */
interface PlaybackDriver {
    fun apply(action: PlayerAction)

    /** 当前歌曲已自然播完时返回它的 entryId（只返回一次） */
    fun takeFinished(): String?

    /** 界面用：已播放 / 总时长（毫秒，未知为 0） */
    fun positionMs(): Long
    fun durationMs(): Long
}

/**
 * 占位播放：没有真实媒体（模拟曲库）时只计时，按每首的时长（[durationOf]，默认都用 [defaultDurationMs]）结束；暂停期间不计时。
 * 也用于真实媒体打不开时兜底，保证歌曲会结束并回报，不卡住队列。
 */
class PlaceholderDriver(
    val defaultDurationMs: Long,
    private val durationOf: (QueueEntry) -> Long = { defaultDurationMs },
    // 放最后：测试里 PlaceholderDriver(10_000) { now } 的尾随 lambda 是时钟
    private val nowMs: () -> Long = System::currentTimeMillis,
) : PlaybackDriver {
    /** 当前歌曲的占位时长 */
    var durationMs: Long = defaultDurationMs
        private set
    var current: QueueEntry? = null
        private set
    var paused = false
        private set
    var vocal: String = QueueState.VOCAL_ACCOMPANIMENT
        private set
    var pitch = 0
        private set
    var restarts = 0
        private set
    private var elapsedBefore = 0L
    private var resumedAt = 0L
    private var finished: String? = null

    override fun apply(action: PlayerAction) {
        when (action) {
            is PlayerAction.Start -> {
                current = action.entry; vocal = action.vocal; pitch = action.pitch
                durationMs = durationOf(action.entry).takeIf { it > 0 } ?: defaultDurationMs
                elapsedBefore = 0; resumedAt = nowMs(); paused = action.paused; finished = null
            }
            PlayerAction.Stop -> { current = null; paused = false; finished = null }
            PlayerAction.Pause -> if (!paused) { elapsedBefore += nowMs() - resumedAt; paused = true }
            PlayerAction.Resume -> if (paused) { resumedAt = nowMs(); paused = false }
            PlayerAction.Restart -> { elapsedBefore = 0; resumedAt = nowMs(); paused = false; finished = null; restarts++ }
            is PlayerAction.SetVocal -> vocal = action.vocal
            is PlayerAction.SetPitch -> pitch = action.pitch
        }
    }

    override fun positionMs(): Long = if (current == null) 0
    else minOf(durationMs, elapsedBefore + if (paused) 0 else nowMs() - resumedAt)

    override fun durationMs(): Long = if (current == null) 0 else durationMs

    override fun takeFinished(): String? {
        val c = current ?: return null
        if (finished == null && !paused && positionMs() >= durationMs) {
            finished = c.entryId
            return c.entryId
        }
        return null
    }
}
