package com.moozu.boxshell

import moozu.playerbox.core.PlayerBoxCore
import moozu.playerbox.net.KaraokeDeviceApi
import moozu.playerbox.queue.QueueEntry
import moozu.playerbox.queue.QueueState
import moozu.playerbox.sync.SyncLoop
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 外壳的运行逻辑（纯 Kotlin，不依赖 Android：前台服务里跑，也能在本机 JVM 上跑端到端）。
 *
 *  - 同步线程：playerbox 核心的 [SyncLoop]（先回报 → 长轮询拉取 → 执行 → 回报 → 补发打分；断网本地照常唱，指数退避重连）；
 *    网络恢复时 [wakeNow] 立即重试，不等退避。
 *  - 播放线程（Android 主线程）每 300 ms 调一次 [tick]：核心状态变化 → [PlaybackPlanner] → [PlaybackDriver]；
 *    当前歌曲播完 → 核心本地切歌（songFinished）→ 立即回报。
 *  - 遥控器 / 触屏操作 [remote]：走核心本地操作（与云端指令同一状态机），立即回报。
 */
class BoxEngine(
    val core: PlayerBoxCore,
    api: KaraokeDeviceApi,
    private val driver: PlaybackDriver,
    pollWaitMs: Long = 20_000,
    private val log: (String) -> Unit = {},
) {
    private val tap = CommandTap(api)
    private val wakeLock = Object()

    @Volatile
    private var woken = false

    val loop = SyncLoop(core, tap, pollWaitMs = pollWaitMs, sleep = ::sleepUntilWoken, log = { lastLog = it; log(it) })

    @Volatile
    var lastLog: String = ""
        private set

    private var shown = QueueState()
    private var localReplay = false
    private val reporter = Executors.newSingleThreadExecutor { r -> Thread(r, "box-report").apply { isDaemon = true } }
    private var syncThread: Thread? = null

    fun start() {
        if (syncThread != null) return
        syncThread = Thread({ loop.run() }, "box-sync").apply { isDaemon = true; start() }
    }

    fun stop() {
        loop.stop()
        wakeNow()
        reporter.shutdown()
        reporter.awaitTermination(2, TimeUnit.SECONDS)
    }

    /** 网络恢复 / 设置变更：结束退避等待，马上同步 */
    fun wakeNow() = synchronized(wakeLock) {
        woken = true
        wakeLock.notifyAll()
    }

    private fun sleepUntilWoken(ms: Long) = synchronized(wakeLock) {
        val until = System.currentTimeMillis() + ms
        while (!woken) {
            val left = until - System.currentTimeMillis()
            if (left <= 0) break
            wakeLock.wait(left)
        }
        woken = false
    }

    /** 播放线程定时调用：把核心状态同步到播放器，处理播完切歌 */
    fun tick(): List<PlayerAction> {
        val s = core.state
        val replay = tap.takeReplay(core.sessionId, core.appliedSeq) or localReplay
        localReplay = false
        val actions = PlaybackPlanner.plan(shown, s, replay)
        actions.forEach(driver::apply)
        shown = s
        val finished = driver.takeFinished()
        if (finished != null && core.state.nowPlaying?.entryId == finished) {
            log("唱完：${s.nowPlaying?.title}，本地切歌")
            core.songFinished()
            reportSoon()
            return actions + tick()
        }
        return actions
    }

    /** 遥控器 / 触屏操作（与云端指令同一状态机），在播放线程调用 */
    fun remote(action: RemoteAction) {
        val s = core.state
        when (action) {
            RemoteAction.TOGGLE_PAUSE -> core.local(if (s.paused || s.nowPlaying == null) "PLAY" else "PAUSE")
            RemoteAction.NEXT -> core.local("NEXT")
            RemoteAction.REPLAY -> if (s.nowPlaying != null) { core.local("REPLAY"); localReplay = true }
            RemoteAction.TOGGLE_VOCAL -> core.local(
                if (s.vocal == QueueState.VOCAL_ORIGINAL) "VOCAL_ACCOMPANIMENT" else "VOCAL_ORIGINAL"
            )
            RemoteAction.PITCH_UP -> core.local("PITCH_UP")
            RemoteAction.PITCH_DOWN -> core.local("PITCH_DOWN")
        }
        reportSoon()
        tick()
    }

    /** 本地变化尽快回报（不等长轮询返回）；失败不要紧，核心仍标记待回报，同步线程下一轮补报 */
    private fun reportSoon() {
        if (reporter.isShutdown) return
        reporter.execute {
            try {
                val req = core.snapshot() ?: return@execute
                tap.report(req)
                core.reported(req)
            } catch (e: Exception) {
                // 断网：由 SyncLoop 重连后回报最新快照
            }
        }
    }

    /** 大屏显示用 */
    data class View(
        val nowPlaying: QueueEntry?, val next: QueueEntry?, val queued: Int, val paused: Boolean, val vocal: String,
        val pitch: Int, val roomId: Long?, val sessionId: Long?, val online: Boolean, val positionMs: Long,
        val durationMs: Long, val lastLog: String,
    )

    fun view(): View {
        val s = core.state
        return View(
            s.nowPlaying, s.items.firstOrNull(), s.items.size, s.paused, s.vocal, s.pitch, core.roomId,
            core.sessionId, loop.online, driver.positionMs(), driver.durationMs(), lastLog,
        )
    }
}

enum class RemoteAction { TOGGLE_PAUSE, NEXT, REPLAY, TOGGLE_VOCAL, PITCH_UP, PITCH_DOWN }

/**
 * 遥控器按键映射（键值与 android.view.KeyEvent 相同，写成常量便于本机测试）：
 * 确认 / 播放暂停键 = 暂停 / 继续；右 / 下一曲 = 切歌；左 / 上一曲 = 重唱；下 = 原唱 / 伴唱；音量以外的频道 +/- = 升降调。
 * 方向键"上"留给进入设置的隐藏手势（[SecretGesture]）。
 */
object RemoteKeys {
    const val DPAD_UP = 19
    const val DPAD_DOWN = 20
    const val DPAD_LEFT = 21
    const val DPAD_RIGHT = 22
    const val DPAD_CENTER = 23
    const val ENTER = 66
    const val MENU = 82
    const val MEDIA_PLAY_PAUSE = 85
    const val MEDIA_NEXT = 87
    const val MEDIA_PREVIOUS = 88
    const val MEDIA_PLAY = 126
    const val MEDIA_PAUSE = 127
    const val CHANNEL_UP = 166
    const val CHANNEL_DOWN = 167
    const val SETTINGS = 176

    fun map(keyCode: Int): RemoteAction? = when (keyCode) {
        DPAD_CENTER, ENTER, MEDIA_PLAY_PAUSE, MEDIA_PLAY, MEDIA_PAUSE -> RemoteAction.TOGGLE_PAUSE
        DPAD_RIGHT, MEDIA_NEXT -> RemoteAction.NEXT
        DPAD_LEFT, MEDIA_PREVIOUS -> RemoteAction.REPLAY
        DPAD_DOWN -> RemoteAction.TOGGLE_VOCAL
        CHANNEL_UP -> RemoteAction.PITCH_UP
        CHANNEL_DOWN -> RemoteAction.PITCH_DOWN
        else -> null
    }
}

/**
 * 进入设置的隐藏手势：3 秒内连按 5 次"上"键 / 连点左上角 5 次；遥控器有"设置"键或长按菜单键直接进入（在界面层判断）。
 * 防止顾客误入设置页。
 */
class SecretGesture(private val times: Int = 5, private val windowMs: Long = 3_000) {
    private val hits = ArrayDeque<Long>()

    /** 记一次按键 / 点击，达到次数返回 true 并清零 */
    fun hit(nowMs: Long): Boolean {
        hits.addLast(nowMs)
        while (hits.isNotEmpty() && nowMs - hits.first() > windowMs) hits.removeFirst()
        if (hits.size >= times) {
            hits.clear()
            return true
        }
        return false
    }
}
