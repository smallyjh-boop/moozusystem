package moozu.playerbox

import moozu.playerbox.core.FileStorage
import moozu.playerbox.core.MemoryStorage
import moozu.playerbox.core.PlayerBoxCore
import moozu.playerbox.net.DeviceSigner
import moozu.playerbox.net.PullResponse
import moozu.playerbox.queue.QueueCommand
import moozu.playerbox.queue.QueueEntry
import moozu.playerbox.queue.QueueReducer
import moozu.playerbox.queue.QueueState
import moozu.playerbox.sim.FakeKaraokeCloud
import moozu.playerbox.sync.SyncLoop
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QueueReducerTest {

    private fun e(id: String) = QueueEntry(id, title = id)
    private fun c(type: String, entry: QueueEntry? = null, entryId: String? = null) = QueueCommand("x", 0, type, entry, entryId)

    @Test
    fun sameRulesAsCloud() {
        var s = QueueState()
        s = QueueReducer.apply(s, c("ADD", e("a")))
        assertEquals("a", s.nowPlaying?.entryId, "空房间点第一首直接开唱")
        s = QueueReducer.apply(s, c("ADD", e("b")))
        s = QueueReducer.apply(s, c("ADD", e("c")))
        s = QueueReducer.apply(s, c("ADD", e("b")))
        assertEquals(listOf("b", "c"), s.items.map { it.entryId }, "同一条目不重复入队")
        s = QueueReducer.apply(s, c("TOP", entryId = "c"))
        assertEquals(listOf("c", "b"), s.items.map { it.entryId })
        s = QueueReducer.apply(s, c("TOP", entryId = "zzz"))
        s = QueueReducer.apply(s, c("REMOVE", entryId = "zzz"))
        assertEquals(listOf("c", "b"), s.items.map { it.entryId }, "不存在的条目置顶 / 删除是空操作")
        s = QueueReducer.apply(s, c("PITCH_UP"))
        s = QueueReducer.apply(s, c("PAUSE"))
        assertTrue(s.paused)
        s = QueueReducer.apply(s, c("NEXT"))
        assertEquals("c", s.nowPlaying?.entryId)
        assertEquals(0, s.pitch, "切歌升降调归零")
        assertFalse(s.paused)
        repeat(8) { s = QueueReducer.apply(s, c("PITCH_DOWN")) }
        assertEquals(-5, s.pitch)
        s = QueueReducer.apply(s, c("NEXT"))
        s = QueueReducer.apply(s, c("NEXT"))
        assertNull(s.nowPlaying)
        s = QueueReducer.apply(s, c("PAUSE"))
        assertFalse(s.paused, "没有在唱时暂停无效")
        assertEquals(s, QueueState.fromJson(s.toJson()), "JSON 往返")
    }

    @Test
    fun mediaFieldsOptionalAndRoundTrip() {
        val withMedia = QueueEntry("a", "MOCK", "S1", "歌", mediaUrl = "https://cdn/s1.mp4", durationSec = 215)
        assertEquals(withMedia, QueueEntry.fromJson(withMedia.toJson()), "新字段往返（回报给云端不丢）")
        val old = QueueEntry.fromJson(org.json.JSONObject("""{"entryId":"b","songId":"S2"}"""))!!
        assertNull(old.mediaUrl)
        assertNull(old.durationSec)
        val odd = QueueEntry.fromJson(org.json.JSONObject("""{"entryId":"c","mediaUrl":"","durationSec":0,"x":1}"""))!!
        assertNull(odd.mediaUrl, "空地址视为没有")
        assertNull(odd.durationSec, "非正时长视为没有")
        assertFalse(old.toJson().has("mediaUrl"), "没有就不输出（老云端兼容）")
    }
}

class PlayerBoxCoreTest {

    private fun cmd(id: String, seq: Long, type: String = "ADD", entry: String? = id) =
        QueueCommand(id, seq, type, entry?.let { QueueEntry(it, title = it) })

    private fun pull(session: Long?, vararg cmds: QueueCommand, resync: Boolean = false, seq: Long = 0,
                     state: QueueState? = null) = PullResponse(session, 9, seq, resync, state, cmds.toList())

    @Test
    fun idempotentByCommandIdAndSeq() {
        val core = PlayerBoxCore(MemoryStorage())
        core.onPull(pull(1, resync = true, seq = 0, state = QueueState()))
        assertEquals(2, core.onPull(pull(1, cmd("a", 1), cmd("b", 2))))
        // 云端没收到确认，带同一 ID 重发：不重复执行
        assertEquals(0, core.onPull(pull(1, cmd("a", 1), cmd("b", 2))))
        assertEquals("a", core.state.nowPlaying?.entryId)
        assertEquals(listOf("b"), core.state.items.map { it.entryId })
        // 乱序 + 缺口：seq 4 先到，等 3 补齐
        assertEquals(0, core.onPull(pull(1, cmd("d", 4))))
        assertEquals(2, core.appliedSeq)
        assertEquals(2, core.onPull(pull(1, cmd("d", 4), cmd("c", 3))))
        assertEquals(listOf("b", "c", "d"), core.state.items.map { it.entryId })
        assertEquals(4, core.appliedSeq)
    }

    @Test
    fun localIsAuthoritativeAndReportsAreMonotonic() {
        var now = 1_000L
        val storage = MemoryStorage()
        val core = PlayerBoxCore(storage) { now }
        core.onPull(pull(1, resync = true, state = QueueState()))
        core.onPull(pull(1, cmd("a", 1), cmd("b", 2)))
        core.songFinished()
        assertEquals("b", core.state.nowPlaying?.entryId, "本地唱完自动切歌")
        val r1 = core.snapshot()!!
        val r2 = core.snapshot()!!
        assertTrue(r2.reportNo > r1.reportNo)
        core.reported(r2)
        assertFalse(core.dirty)
        // 重启：恢复本地队列、已执行 seq、回报序号（云端时间回拨也保持单调）
        now = 10L
        val restarted = PlayerBoxCore(storage) { now }
        assertEquals(core.state, restarted.state)
        assertEquals(2, restarted.appliedSeq)
        assertTrue(restarted.snapshot()!!.reportNo > r2.reportNo)
    }

    @Test
    fun resyncAndIdleRoom() {
        val core = PlayerBoxCore(MemoryStorage())
        core.onPull(pull(1, resync = true, state = QueueState()))
        core.onPull(pull(1, cmd("a", 1)))
        val baseline = QueueState(nowPlaying = QueueEntry("x"), items = listOf(QueueEntry("y")))
        core.onPull(pull(2, resync = true, seq = 7, state = baseline))
        assertEquals(baseline, core.state, "换会话：丢弃本地，用云端基线")
        assertEquals(7, core.appliedSeq)
        assertTrue(core.dirty, "基线要回报确认")
        core.onPull(pull(null))
        assertNull(core.sessionId)
        assertEquals(QueueState(), core.state, "包房空闲清空队列")
    }

    @Test
    fun fileStoragePersists() {
        val f = Files.createTempDirectory("box").resolve("s.json").toFile()
        val core = PlayerBoxCore(FileStorage(f))
        core.onPull(pull(5, resync = true, state = QueueState()))
        core.onPull(pull(5, cmd("a", 1)))
        core.addScore("a", 88.0)
        val again = PlayerBoxCore(FileStorage(f))
        assertEquals(5L, again.sessionId)
        assertEquals("a", again.state.nowPlaying?.entryId)
        assertEquals(88.0, again.peekScore()?.score)
    }
}

class SyncLoopTest {

    @Test
    fun offlineBufferAndReconnectCatchUp() {
        val cloud = FakeKaraokeCloud()
        val core = PlayerBoxCore(MemoryStorage())
        val loop = SyncLoop(core, cloud, pollWaitMs = 0, random = Random(1))
        cloud.openSession(100)
        assertTrue(loop.once())
        cloud.song("青花瓷")
        cloud.song("后来")
        assertTrue(loop.once())
        assertEquals(cloud.mirror, core.state, "云端镜像 = 播放盒状态")
        assertEquals(2, cloud.ackedSeq, "回报即确认")

        // 断网：本地照常唱，云端继续点歌
        cloud.online = false
        core.addScore(core.state.nowPlaying!!.entryId, 91.0)
        core.songFinished()
        cloud.song("海阔天空")
        assertFalse(loop.once())
        assertFalse(loop.once())
        assertTrue(loop.backoffMs() in 1000..1500, "指数退避 + 抖动：${loop.backoffMs()}")
        assertEquals("后来", core.state.nowPlaying?.title, "断网期间本地切歌")

        // 恢复：补齐断网期间的指令，回报快照，补发打分
        cloud.online = true
        assertTrue(loop.once())
        assertEquals(3, core.appliedSeq)
        assertEquals(listOf("海阔天空"), core.state.items.map { it.title })
        assertEquals(cloud.mirror, core.state, "重连后镜像收敛（含断网期间的本地切歌）")
        assertEquals(3, cloud.ackedSeq)
        assertEquals(1, cloud.scores.size)
        assertEquals(0, loop.backoffMs())
    }

    @Test
    fun boxRestartWithLostStateResyncs() {
        val cloud = FakeKaraokeCloud()
        cloud.openSession(7)
        val a = PlayerBoxCore(MemoryStorage())
        SyncLoop(a, cloud, pollWaitMs = 0).once()
        cloud.song("A")
        cloud.song("B")
        SyncLoop(a, cloud, pollWaitMs = 0).once()
        // 换机（新盒子没有本地状态）：会话不同 → resync，拿到基线
        val b = PlayerBoxCore(MemoryStorage())
        SyncLoop(b, cloud, pollWaitMs = 0).once()
        assertEquals(a.state, b.state)
        assertEquals(2, b.appliedSeq)
    }
}

class SyncRejectAndCloseTest {

    @Test
    fun credentialRejectionStopsLoopWithoutRetry() {
        val cloud = FakeKaraokeCloud()
        cloud.openSession(1)
        val core = PlayerBoxCore(MemoryStorage())
        val sleeps = mutableListOf<Long>()
        val loop = SyncLoop(core, cloud, pollWaitMs = 0, sleep = { sleeps += it })
        assertTrue(loop.once())
        cloud.rejectCode = moozu.playerbox.net.CloudException.DEVICE_REVOKED
        loop.run() // 被拒后立即退出，不进入退避
        assertTrue(loop.stopped)
        assertEquals(moozu.playerbox.net.CloudException.DEVICE_REVOKED, loop.rejected?.code)
        assertTrue(sleeps.isEmpty(), "不退避重试：$sleeps")
    }

    @Test
    fun transientAuthErrorKeepsRetrying() {
        val cloud = FakeKaraokeCloud()
        cloud.openSession(1)
        cloud.rejectCode = 1_108_003_000 // 时间戳偏差 / 重放：可恢复
        val loop = SyncLoop(PlayerBoxCore(MemoryStorage()), cloud, pollWaitMs = 0, random = Random(1))
        assertFalse(loop.once())
        assertNull(loop.rejected)
        assertFalse(loop.stopped)
        assertTrue(loop.backoffMs() > 0)
        cloud.rejectCode = moozu.playerbox.net.CloudException.DEVICE_CREDENTIAL_INVALID
        assertFalse(loop.once())
        assertTrue(loop.stopped, "密钥失效也停止")
    }

    @Test
    fun closedCoreNeverWritesBack() {
        val storage = MemoryStorage()
        val core = PlayerBoxCore(storage)
        core.onPull(PullResponse(1, 9, 0, true, QueueState(), emptyList()))
        core.onPull(PullResponse(1, 9, 1, false, null, listOf(QueueCommand("a", 1, "ADD", QueueEntry("a")))))
        val savedBefore = storage.saved.toString()
        core.close()
        // 旧同步线程迟到的拉取结果、遥控器操作、打分都不再落盘
        assertEquals(0, core.onPull(PullResponse(1, 9, 2, false, null, listOf(QueueCommand("b", 2, "ADD", QueueEntry("b"))))))
        core.local("NEXT")
        core.addScore("a", 90.0)
        assertNull(core.snapshot())
        assertEquals(savedBefore, storage.saved.toString())
    }
}

class DeviceSignerTest {
    @Test
    fun sameVectorAsBackendAndGateway() {
        val secret = DeviceSigner.hmacHex("master-key-for-test", "moozu-device|101|202|relay-01|1")
        assertEquals("5a34bb1836b28c505beb39be4839d44f7acbeeb4545a5645662a09d3e46fca7c", secret)
        assertEquals("158b618b9bc7da8036fa0efd444ef4918e052f7a7ea97e60a169ad3c1061e39f",
            DeviceSigner.sign(secret, "relay-01", "202", 1_700_000_000_000, "abcdefghijklmnop", "post",
                "/admin-api/device/channel/poll", """{"waitMs":0}""".toByteArray()))
    }
}
