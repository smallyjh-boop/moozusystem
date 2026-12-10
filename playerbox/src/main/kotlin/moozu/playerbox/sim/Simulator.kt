package moozu.playerbox.sim

import moozu.playerbox.core.FileStorage
import moozu.playerbox.core.PlayerBoxCore
import moozu.playerbox.net.HttpKaraokeDeviceApi
import moozu.playerbox.net.KaraokeDeviceApi
import moozu.playerbox.sync.SyncLoop
import java.io.File
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * 播放盒命令行模拟器：
 *
 *   连云端点歌层：java -jar playerbox-core.jar --base http://127.0.0.1:48086 --tenant 123 --store 456 \
 *                --device box-v301 --secret <64 位十六进制> [--song-seconds 30] [--state /tmp/box.json]
 *   内存演示：    java -jar playerbox-core.jar --fake [--song-seconds 3]
 *
 * 模拟"唱完自动切歌"（每首 song-seconds 秒）和随机打分；状态存文件，重启后恢复本地队列。
 * 依赖：运行时 classpath 需要 kotlin-stdlib 与 org.json（mvn dependency:copy-dependencies 后用 -cp 启动，见 README）。
 */
fun main(args: Array<String>) {
    val opts = args.toList().windowed(2, 1, partialWindows = true)
        .filter { it[0].startsWith("--") }
        .associate { it[0].removePrefix("--") to (it.getOrNull(1)?.takeUnless { v -> v.startsWith("--") } ?: "true") }
    val songSeconds = opts["song-seconds"]?.toLong() ?: 30
    val stateFile = File(opts["state"] ?: (System.getProperty("java.io.tmpdir") + "/moozu-playerbox.json"))
    val log: (String) -> Unit = { println("[box ${System.currentTimeMillis() % 100000}] $it") }
    val fake = opts["fake"] == "true"
    val api: KaraokeDeviceApi = if (fake) FakeKaraokeCloud().also { demo(it, log) } else HttpKaraokeDeviceApi(
        baseUrl = opts.getValue("base"), tenantId = opts.getValue("tenant"), storeId = opts.getValue("store"),
        deviceCode = opts.getValue("device"), secret = opts.getValue("secret"),
    )
    val core = PlayerBoxCore(FileStorage(stateFile))
    val loop = SyncLoop(core, api, pollWaitMs = if (fake) 500 else 20_000, log = log)
    thread(isDaemon = true, name = "player") {
        var playing: String? = null
        var startedAt = System.currentTimeMillis()
        while (true) {
            Thread.sleep(200)
            val now = core.state.nowPlaying
            if (now?.entryId != playing) {
                playing = now?.entryId
                startedAt = System.currentTimeMillis()
                if (now != null) log("▶ 正在播放：${now.title}（待播 ${core.state.items.size} 首）")
            }
            if (now != null && !core.state.paused && System.currentTimeMillis() - startedAt > songSeconds * 1000) {
                core.addScore(now.entryId, 60 + Random.nextInt(40).toDouble())
                core.songFinished()
            }
        }
    }
    Runtime.getRuntime().addShutdownHook(Thread { loop.stop() })
    loop.run()
}

/** 内存演示：开台、点 3 首、中途断网 5 秒再恢复 */
private fun demo(cloud: FakeKaraokeCloud, log: (String) -> Unit) {
    thread(isDaemon = true, name = "fake-cloud") {
        cloud.openSession(1)
        listOf("青花瓷", "后来", "海阔天空").forEach { cloud.song(it); Thread.sleep(300) }
        Thread.sleep(2_000)
        log("☁ 模拟断网 5 秒（期间云端又点了一首）")
        cloud.online = false
        cloud.song("夜空中最亮的星")
        Thread.sleep(5_000)
        cloud.online = true
        log("☁ 网络恢复")
    }
}
