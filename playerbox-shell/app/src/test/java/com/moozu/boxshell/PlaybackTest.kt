package com.moozu.boxshell

import moozu.playerbox.core.MemoryStorage
import moozu.playerbox.core.PlayerBoxCore
import moozu.playerbox.queue.QueueEntry
import moozu.playerbox.queue.QueueState
import moozu.playerbox.sim.FakeKaraokeCloud
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTest {
    private val a = QueueEntry("e1", "MOCK", "s1", "青花瓷", "周杰伦")
    private val b = QueueEntry("e2", "MOCK", "s2", "后来", "刘若英")

    @Test
    fun plannerMapsStateChangesToActions() {
        val idle = QueueState()
        val playing = QueueState(nowPlaying = a, items = listOf(b))
        assertEquals(listOf(PlayerAction.Start(a, "ACCOMPANIMENT", 0, false)), PlaybackPlanner.plan(idle, playing, false))
        assertEquals(emptyList<PlayerAction>(), PlaybackPlanner.plan(playing, playing, false))
        assertEquals(listOf(PlayerAction.Pause), PlaybackPlanner.plan(playing, playing.copy(paused = true), false))
        assertEquals(listOf(PlayerAction.Resume), PlaybackPlanner.plan(playing.copy(paused = true), playing, false))
        assertEquals(listOf(PlayerAction.Restart), PlaybackPlanner.plan(playing, playing, true))
        assertEquals(listOf(PlayerAction.SetVocal("ORIGINAL")),
            PlaybackPlanner.plan(playing, playing.copy(vocal = "ORIGINAL"), false))
        assertEquals(listOf(PlayerAction.SetPitch(2)), PlaybackPlanner.plan(playing, playing.copy(pitch = 2), false))
        // 切歌：换了当前歌曲就是开唱新歌（同批的重唱忽略）
        val next = QueueState(nowPlaying = b)
        assertEquals(listOf(PlayerAction.Start(b, "ACCOMPANIMENT", 0, false)), PlaybackPlanner.plan(playing, next, true))
        assertEquals(listOf(PlayerAction.Stop), PlaybackPlanner.plan(next, idle, false))
        // 重启后恢复到暂停中的歌：开唱但保持暂停
        assertEquals(listOf(PlayerAction.Start(a, "ORIGINAL", -1, true)),
            PlaybackPlanner.plan(idle, QueueState(nowPlaying = a, paused = true, vocal = "ORIGINAL", pitch = -1), false))
    }

    @Test
    fun remoteKeysMapToActions() {
        assertEquals(RemoteAction.TOGGLE_PAUSE, RemoteKeys.map(RemoteKeys.DPAD_CENTER))
        assertEquals(RemoteAction.TOGGLE_PAUSE, RemoteKeys.map(RemoteKeys.MEDIA_PLAY_PAUSE))
        assertEquals(RemoteAction.NEXT, RemoteKeys.map(RemoteKeys.MEDIA_NEXT))
        assertEquals(RemoteAction.REPLAY, RemoteKeys.map(RemoteKeys.DPAD_LEFT))
        assertEquals(RemoteAction.TOGGLE_VOCAL, RemoteKeys.map(RemoteKeys.DPAD_DOWN))
        assertEquals(RemoteAction.PITCH_UP, RemoteKeys.map(RemoteKeys.CHANNEL_UP))
        assertNull(RemoteKeys.map(RemoteKeys.DPAD_UP)) // 留给进设置的隐藏手势
    }

    @Test
    fun secretGestureNeedsFiveHitsWithinWindow() {
        val g = SecretGesture()
        repeat(4) { assertFalse(g.hit(it * 500L)) }
        assertTrue(g.hit(2_000))
        repeat(4) { assertFalse(g.hit(10_000L + it * 1_000)) }
        assertFalse(g.hit(14_500)) // 第 1 下已超出 3 秒窗口
    }

    @Test
    fun placeholderTimesOutAndPauseStopsClock() {
        var now = 0L
        val d = PlaceholderDriver(10_000) { now }
        d.apply(PlayerAction.Start(a, "ACCOMPANIMENT", 0, false))
        now = 4_000; d.apply(PlayerAction.Pause)
        now = 100_000
        assertNull(d.takeFinished())
        assertEquals(4_000, d.positionMs())
        d.apply(PlayerAction.Resume)
        now = 105_999; assertNull(d.takeFinished())
        now = 106_000; assertEquals("e1", d.takeFinished())
        assertNull(d.takeFinished()) // 只报一次
        d.apply(PlayerAction.Restart)
        assertEquals(0, d.positionMs())
    }

    /** 云端指令 → 核心 → 播放动作，全链路（内存版云端点歌层） */
    @Test
    fun engineFollowsCloudCommandsAndReportsLocalFinish() {
        var now = 1_000_000L
        val cloud = FakeKaraokeCloud()
        val driver = PlaceholderDriver(30_000) { now }
        val engine = BoxEngine(PlayerBoxCore(MemoryStorage()) { now }, cloud, driver)
        cloud.openSession(7)
        engine.loop.once(0)
        cloud.song("青花瓷"); cloud.song("后来"); cloud.song("晴天")
        engine.loop.once(0)
        val started = engine.tick()
        assertEquals("青花瓷", (started.single() as PlayerAction.Start).entry.title)
        assertEquals(2, engine.view().queued)

        cloud.command("PAUSE"); engine.loop.once(0)
        assertEquals(listOf(PlayerAction.Pause), engine.tick())
        cloud.command("PLAY"); engine.loop.once(0)
        assertEquals(listOf(PlayerAction.Resume), engine.tick())
        now += 10_000
        cloud.command("REPLAY"); engine.loop.once(0)
        assertEquals(listOf(PlayerAction.Restart), engine.tick())
        assertEquals(1, driver.restarts)
        assertEquals(emptyList<PlayerAction>(), engine.tick()) // 重唱只执行一次（重发同一指令也不会再触发）
        engine.loop.once(0)
        assertEquals(emptyList<PlayerAction>(), engine.tick())
        cloud.command("VOCAL_ORIGINAL"); engine.loop.once(0)
        assertEquals(listOf(PlayerAction.SetVocal("ORIGINAL")), engine.tick())
        cloud.command("NEXT"); engine.loop.once(0)
        assertEquals("后来", (engine.tick().single() as PlayerAction.Start).entry.title)

        // 占位计时唱完 → 本地切歌 → 回报后云端镜像一致
        now += 30_000
        val after = engine.tick()
        assertEquals("晴天", (after.single() as PlayerAction.Start).entry.title)
        engine.loop.once(0)
        assertEquals("晴天", cloud.mirror.nowPlaying?.title)
        assertEquals(0, cloud.mirror.items.size)

        // 遥控器切歌：队列空 → 停止，云端镜像同步
        engine.remote(RemoteAction.NEXT)
        assertNull(driver.current)
        engine.loop.once(0)
        assertNull(cloud.mirror.nowPlaying)
        engine.stop()
    }

    @Test
    fun offlineKeepsPlayingAndCatchesUp() {
        var now = 0L
        val cloud = FakeKaraokeCloud()
        val driver = PlaceholderDriver(5_000) { now }
        val engine = BoxEngine(PlayerBoxCore(MemoryStorage()) { now + 1 }, cloud, driver)
        cloud.openSession(9)
        cloud.song("A"); cloud.song("B")
        engine.loop.once(0); engine.tick()
        cloud.online = false
        cloud.song("C") // 断网期间云端又点了一首
        now += 5_000
        assertFalse(engine.loop.once(0))
        assertEquals("B", (engine.tick().single() as PlayerAction.Start).entry.title) // 本地照常唱完切歌
        cloud.online = true
        assertTrue(engine.loop.once(0))
        assertEquals("B", cloud.mirror.nowPlaying?.title)
        assertEquals(listOf("C"), cloud.mirror.items.map { it.title })
        assertEquals(listOf("C"), engine.view().let { listOfNotNull(it.next?.title) })
        engine.stop()
    }

    @Test
    fun placeholderUsesEntryDuration() {
        var now = 0L
        val d = PlaceholderDriver(10_000, durationOf = { e -> e.durationSec?.let { it * 1000L } ?: 10_000 }) { now }
        d.apply(PlayerAction.Start(a.copy(durationSec = 3), "ACCOMPANIMENT", 0, false))
        assertEquals(3_000, d.durationMs())
        now = 3_000; assertEquals("e1", d.takeFinished())
        d.apply(PlayerAction.Start(b, "ACCOMPANIMENT", 0, false))
        assertEquals(10_000, d.durationMs())
    }

    /** 云端拒绝设备身份：同步停止、播放停止、遥控器无效，界面拿到原因 */
    @Test
    fun revokedStopsSyncAndPlayback() {
        val cloud = FakeKaraokeCloud()
        val driver = PlaceholderDriver(30_000)
        val engine = BoxEngine(PlayerBoxCore(MemoryStorage()), cloud, driver)
        cloud.openSession(3)
        cloud.song("A")
        engine.loop.once(0)
        engine.tick()
        assertEquals("A", driver.current?.title)
        cloud.rejectCode = moozu.playerbox.net.CloudException.DEVICE_REVOKED
        assertFalse(engine.loop.once(0))
        assertTrue(engine.loop.stopped)
        assertEquals(listOf(PlayerAction.Stop), engine.tick())
        assertNull(driver.current)
        engine.remote(RemoteAction.NEXT)
        assertEquals(emptyList<PlayerAction>(), engine.tick())
        assertEquals("模拟拒绝", engine.view().rejected)
        engine.stop()
    }

    /** 设置保存后重启：新引擎在旧同步线程退出后才创建，旧线程迟到的结果不写回状态文件 */
    @Test
    fun runnerStartsNewEngineOnlyAfterOldStopped() {
        val storage = moozu.playerbox.core.MemoryStorage()
        val release = java.util.concurrent.CountDownLatch(1)
        val inPull = java.util.concurrent.CountDownLatch(1)
        // 慢云端：长轮询卡住，close() 也不响应（模拟网络栈卡死），直到放行后才返回一条新指令
        val slow = object : moozu.playerbox.net.KaraokeDeviceApi {
            override fun pull(sessionId: Long?, appliedSeq: Long, waitMs: Long): moozu.playerbox.net.PullResponse {
                if (sessionId == null) return moozu.playerbox.net.PullResponse(5, 9, 0, true, QueueState(), emptyList())
                inPull.countDown()
                release.await()
                return moozu.playerbox.net.PullResponse(5, 9, 1, false, null,
                    listOf(moozu.playerbox.queue.QueueCommand("late", 1, "ADD", QueueEntry("late", title = "迟到"))))
            }
            override fun report(req: moozu.playerbox.net.ReportRequest) = moozu.playerbox.net.ReportResponse(true, 0, 0, 0)
            override fun score(sessionId: Long, entryId: String, score: Double) {}
        }
        val runner = EngineRunner(stopTimeoutMs = 5_000)
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        var old: BoxEngine? = null
        runner.start("svc1", { BoxEngine(PlayerBoxCore(storage), slow, PlaceholderDriver(1_000), pollWaitMs = 0) }) {
            old = it
        }.get()
        assertTrue(inPull.await(5, java.util.concurrent.TimeUnit.SECONDS))
        runner.stop("svc1")
        val started = runner.start("svc2", {
            order += "create-new:oldAlive=" + !old!!.awaitStopped(0)
            BoxEngine(PlayerBoxCore(storage), FakeKaraokeCloud(), PlaceholderDriver(1_000), pollWaitMs = 0)
        })
        Thread.sleep(300)
        assertTrue("旧线程未退出前不创建新引擎", order.isEmpty())
        release.countDown() // 旧长轮询迟到返回
        started.get(10, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("create-new:oldAlive=false"), order)
        assertNull("旧核心关闭后迟到的指令不写回", PlayerBoxCore(storage).state.nowPlaying)
        runner.stop("svc2").get()
    }
}
