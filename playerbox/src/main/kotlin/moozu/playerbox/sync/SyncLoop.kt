package moozu.playerbox.sync

import moozu.playerbox.core.PlayerBoxCore
import moozu.playerbox.net.CloudException
import moozu.playerbox.net.KaraokeDeviceApi
import java.io.IOException
import kotlin.random.Random

/**
 * 与云端同步：拉指令（长轮询）→ 执行 → 有变化就回报快照；补发打分。
 *
 * 断网（IOException）：本地照常唱（[PlayerBoxCore] 以本地为准），按指数退避 + 随机抖动重连（避免全店同时重连冲击云端）；
 * 重连后带 sessionId + appliedSeq 拉取，云端补齐断网期间的指令（或要求 resync），再回报最新快照。
 *
 * 云端明确拒绝设备身份（已停用 / 密钥失效，[CloudException.credentialRejected]）：记下 [rejected] 并停止同步，
 * 不再退避重试（重试不会好，还白白打云端）；外壳据此提示"设备已停用，请联系管理员重新绑定"，重新绑定后建新的 SyncLoop。
 */
class SyncLoop(
    private val core: PlayerBoxCore,
    private val api: KaraokeDeviceApi,
    private val pollWaitMs: Long = 20_000,
    private val maxBackoffMs: Long = 30_000,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val random: Random = Random.Default,
    private val log: (String) -> Unit = {},
) {
    @Volatile
    var online: Boolean = false
        private set

    @Volatile
    var failures: Int = 0
        private set

    @Volatile
    private var running = true

    /** 云端拒绝了本设备身份（停止同步的原因）；为 null 表示正常 */
    @Volatile
    var rejected: CloudException? = null
        private set

    val stopped: Boolean get() = !running

    fun stop() {
        running = false
    }

    /** 一轮：先回报（断网期间积累的变化）→ 拉取 → 执行 → 回报 → 补发打分。返回是否联网成功 */
    fun once(waitMs: Long = pollWaitMs): Boolean = try {
        reportIfDirty()
        val resp = api.pull(core.sessionId, core.appliedSeq, waitMs)
        val applied = core.onPull(resp)
        if (applied > 0) log("执行指令 $applied 条，已执行到 seq=${core.appliedSeq}")
        reportIfDirty()
        flushScores()
        if (!online) log("已连接云端")
        online = true
        failures = 0
        true
    } catch (e: IOException) {
        if (online) log("与云端断开：${e.message}（本地照常播放）")
        online = false
        failures++
        false
    } catch (e: CloudException) {
        log("云端拒绝（${e.code}）：${e.message}")
        online = false
        failures++
        if (e.credentialRejected) {
            rejected = e
            running = false
            log("设备身份被拒绝，停止同步，等待重新绑定")
        }
        false
    }

    /** 下次重试前等待：指数退避（封顶）+ 0–50% 随机抖动 */
    fun backoffMs(): Long {
        if (failures == 0) return 0
        val base = minOf(maxBackoffMs, 500L shl minOf(failures - 1, 10))
        return base + random.nextLong(base / 2 + 1)
    }

    fun run() {
        while (running) {
            if (!once() && running) sleep(backoffMs())
        }
    }

    private fun reportIfDirty() {
        if (!core.dirty) return
        val req = core.snapshot() ?: return
        api.report(req)
        core.reported(req)
    }

    private fun flushScores() {
        while (true) {
            val s = core.peekScore() ?: return
            try {
                api.score(s.sessionId, s.entryId, s.score)
            } catch (e: CloudException) {
                if (e.credentialRejected) throw e
                log("打分被拒，丢弃：${e.message}")
            }
            core.scoreSent(s)
        }
    }
}
