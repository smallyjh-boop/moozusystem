package com.moozu.boxshell

import moozu.playerbox.core.PlayerBoxCore
import moozu.playerbox.net.KaraokeDeviceApi
import moozu.playerbox.queue.QueueEntry
import moozu.playerbox.queue.QueueState
import moozu.playerbox.sync.SyncLoop
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * 外壳的运行逻辑（纯 Kotlin，不依赖 Android：前台服务里跑，也能在本机 JVM 上跑端到端）。
 *
 *  - 同步线程：playerbox 核心的 [SyncLoop]（先回报 → 长轮询拉取 → 执行 → 回报 → 补发打分；断网本地照常唱，指数退避重连）；
 *    网络恢复时 [wakeNow] 立即重试，不等退避。
 *  - 播放线程（Android 主线程）每 300 ms 调一次 [tick]：核心状态变化 → [PlaybackPlanner] → [PlaybackDriver]；
 *    当前歌曲播完 → 核心本地切歌（songFinished）→ 立即回报。
 *  - 遥控器 / 触屏操作 [remote]：走核心本地操作（与云端指令同一状态机），立即回报。
 *  - 云端明确拒绝设备身份（停用 / 密钥失效）：同步线程停止（不再退避重试），播放停止，大屏提示重新绑定（[View.rejected]）；
 *    设置页重新绑定保存后服务重建引擎即恢复。
 *  - [stop]：关闭核心（之后旧线程迟到的结果不再写状态文件）、断开进行中的长轮询，[awaitStopped] 等同步线程退出。
 */
class BoxEngine(
    val core: PlayerBoxCore,
    private val api: KaraokeDeviceApi,
    val driver: PlaybackDriver,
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

    /**
     * 停止（不等线程退出）：先关核心——旧同步线程哪怕还卡在长轮询里，返回后也不会再改状态、写状态文件；
     * 再断开进行中的请求，让同步线程尽快退出。
     */
    fun stop() {
        loop.stop()
        core.close()
        api.close()
        wakeNow()
        reporter.shutdown()
        reporter.awaitTermination(2, TimeUnit.SECONDS)
    }

    /** 等同步线程退出；返回是否已退出（没启动过视为已退出） */
    fun awaitStopped(timeoutMs: Long): Boolean {
        val t = syncThread ?: return true
        t.join(timeoutMs)
        return !t.isAlive
    }

    /** 云端拒绝设备身份的原因（null = 正常） */
    val rejected: String? get() = loop.rejected?.message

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
        if (loop.rejected != null) {
            // 设备已停用 / 密钥失效：停止播放，等重新绑定
            val stop = if (shown.nowPlaying != null) listOf(PlayerAction.Stop) else emptyList()
            stop.forEach(driver::apply)
            shown = QueueState()
            return stop
        }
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
        if (loop.rejected != null) return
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
        if (reporter.isShutdown || loop.rejected != null) return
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
        /** 云端拒绝设备身份（已停用 / 密钥失效）时的原因；非空时大屏提示重新绑定 */
        val rejected: String? = null,
    )

    fun view(): View {
        val s = core.state
        return View(
            s.nowPlaying, s.items.firstOrNull(), s.items.size, s.paused, s.vocal, s.pitch, core.roomId,
            core.sessionId, loop.online, driver.positionMs(), driver.durationMs(), lastLog, rejected,
        )
    }
}

/**
 * 引擎换代（设置保存后重启服务、服务被系统重建）：所有启动 / 停止在一个线程里按提交顺序执行，
 * 新引擎只在旧引擎的同步线程退出后才创建——新核心读状态文件时旧核心已关闭、旧线程已结束，旧状态不会写回。
 * 旧线程超时仍未退出（网络栈卡死）也照常启动新引擎：旧核心已关闭，不会再写状态文件，旧连接已断开。
 *
 * owner：每个服务实例一个（Android 可能先建新实例再销毁旧实例，按 owner 区分各自的引擎）。
 */
class EngineRunner(private val stopTimeoutMs: Long = 35_000, private val log: (String) -> Unit = {}) {
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "box-lifecycle").apply { isDaemon = true } }
    private val running = HashMap<Any, BoxEngine>()
    private val retiring = ArrayList<BoxEngine>()

    /** 等所有旧引擎停稳后创建并启动新引擎；[factory] 返回 null 表示不启动（如未完成设置） */
    fun start(owner: Any, factory: () -> BoxEngine?, onStarted: (BoxEngine) -> Unit = {}): Future<*> = exec.submit {
        running.remove(owner)?.let { retire(it) }
        val it = retiring.iterator()
        while (it.hasNext()) {
            val old = it.next()
            if (!old.awaitStopped(stopTimeoutMs)) log("旧同步线程 ${stopTimeoutMs}ms 内未退出（核心已关闭，不会写回），继续启动")
            it.remove()
        }
        val engine = factory() ?: return@submit
        running[owner] = engine
        engine.start()
        onStarted(engine)
    }

    /** 停止该 owner 的引擎（不阻塞调用方） */
    fun stop(owner: Any): Future<*> = exec.submit { running.remove(owner)?.let { retire(it) } }

    private fun retire(engine: BoxEngine) {
        engine.stop()
        retiring += engine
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
