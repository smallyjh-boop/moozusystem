package com.moozu.boxshell

import moozu.playerbox.core.MemoryStorage
import moozu.playerbox.core.PlayerBoxCore
import moozu.playerbox.net.HttpKaraokeDeviceApi
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

/**
 * 端到端（可选）：外壳的运行逻辑（[BoxEngine] + 占位播放）跑在本机 JVM 上，连真实后端点歌层。
 * 造数据方式同 backend/scripts/e2e/karaoke_e2e.py：开品牌、建门店、包房绑定模拟曲库、开台、登记播放盒、点两首歌、切歌、回报。
 *
 *   MOOZU_BOX_E2E_BASE=http://127.0.0.1:48088 ./gradlew testDebugUnitTest --tests '*BackendE2eTest*'
 * 不设环境变量时跳过。
 */
class BackendE2eTest {
    private val base = System.getenv("MOOZU_BOX_E2E_BASE")
    private val suffix = UUID.randomUUID().toString().take(6)

    private fun call(method: String, path: String, body: Any? = null, token: String? = null, tenant: Any? = null,
                     store: Any? = null): Any? {
        val c = URI("$base/admin-api$path").toURL().openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("Content-Type", "application/json")
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        tenant?.let { c.setRequestProperty("tenant-id", it.toString()) }
        store?.let { c.setRequestProperty("store-id", it.toString()) }
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val r = JSONObject(c.inputStream.bufferedReader().readText())
        check(r.optInt("code") == 0) { "$method $path 失败：$r" }
        return r.opt("data")
    }

    @Test
    fun shellLoopAgainstRealBackend() {
        assumeTrue("未设 MOOZU_BOX_E2E_BASE，跳过", base != null)
        val pt = (call("POST", "/system/auth/login", JSONObject().put("username", "admin").put("password", "admin123"),
            tenant = 1) as JSONObject).getString("accessToken")
        val menus = (call("GET", "/system/tenant-package/get?id=111", token = pt, tenant = 1) as JSONObject)
            .getJSONArray("menuIds").let { a -> (0 until a.length()).map { a.getLong(it) } }.toMutableSet()
        menus += listOf(900000L, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
            900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120,
            900500, 900501, 900502, 900510, 900511, 900512, 900520)
        val pkg = call("POST", "/system/tenant-package/create", JSONObject().put("name", "播放盒外壳-$suffix")
            .put("status", 0).put("menuIds", JSONArray(menus.sorted())), pt, 1)
        val tenant = call("POST", "/system/tenant/create", JSONObject().put("name", "播放盒外壳$suffix")
            .put("contactName", "老板").put("contactMobile", "13800000003").put("status", 0).put("packageId", pkg)
            .put("expireTime", "2099-12-31T00:00:00").put("accountCount", 100).put("username", "box$suffix")
            .put("password", "Boss@12345"), pt, 1).toString()
        val t = (call("POST", "/system/auth/login", JSONObject().put("username", "box$suffix").put("password", "Boss@12345"),
            tenant = tenant) as JSONObject).getString("accessToken")
        val entity = call("POST", "/store/legal-entity/save", JSONObject().put("name", "外壳测试公司").put("entityType", 1), t, tenant)
        val store = call("POST", "/store/store/setup", JSONObject().put("legalEntityId", entity).put("code", "K01")
            .put("name", "外壳测试店").put("timezone", "Asia/Shanghai").put("currency", "CNY")
            .put("floors", JSONArray().put(JSONObject().put("floorNo", 1).put("roomGroups",
                JSONArray().put(JSONObject().put("roomType", "KTV_MEDIUM").put("count", 2))))), t, tenant).toString()
        fun api(m: String, p: String, b: JSONObject? = null) = call(m, p, b, t, tenant, store)
        val room = (api("GET", "/store/room/list") as JSONArray).getJSONObject(0).get("id")
        api("POST", "/karaoke/room/bind", JSONObject().put("roomId", room).put("mode", "A_PLAYER_BOX").put("providerCode", "MOCK"))
        val reg = api("POST", "/karaoke/device/register", JSONObject().put("roomId", room).put("deviceCode", "BOX-$suffix")) as JSONObject
        val session = api("POST", "/trade/session/open", JSONObject().put("roomId", room).put("guestCount", 4)
            .put("idempotencyKey", UUID.randomUUID().toString()))
        val songs = (api("GET", "/karaoke/song/search?sessionId=$session&pageSize=5") as JSONObject).getJSONArray("list")

        // 设置校验同真机：用后端返回的设备编号与密钥
        val cfg = BoxConfig(base!!, tenant, store, reg.getString("deviceCode"), reg.getString("secret")).normalized()
        assertEquals(emptyList<BoxConfig.Field>(), cfg.validate())
        val driver = PlaceholderDriver(2_000)
        val engine = BoxEngine(PlayerBoxCore(MemoryStorage()),
            HttpKaraokeDeviceApi(cfg.baseUrl, cfg.tenantId, cfg.storeId, cfg.deviceCode, cfg.secret), driver,
            pollWaitMs = 500, log = { println("[box] $it") })
        engine.start()

        fun waitUntil(what: String, cond: () -> Boolean) {
            val until = System.currentTimeMillis() + 15_000
            while (!cond()) {
                check(System.currentTimeMillis() < until) { "超时：$what" }
                engine.tick()
                Thread.sleep(100)
            }
        }
        fun mirror() = (api("GET", "/karaoke/queue/get?sessionId=$session") as JSONObject)
        fun mirrorNow() = mirror().getJSONObject("state").optJSONObject("nowPlaying")?.optString("title")

        val titles = (0 until 2).map { i ->
            val s = songs.getJSONObject(i)
            api("POST", "/karaoke/queue/add", JSONObject().put("sessionId", session).put("songId", s.getString("songId"))
                .put("idempotencyKey", UUID.randomUUID().toString()))
            s.getString("title")
        }
        waitUntil("播放第一首") { driver.current?.title == titles[0] }
        waitUntil("播放盒回报，云端确认 seq=2") { mirror().optLong("ackedSeq") == 2L }
        assertEquals(titles[0], mirrorNow())

        api("POST", "/karaoke/queue/control", JSONObject().put("sessionId", session).put("action", "NEXT")
            .put("idempotencyKey", UUID.randomUUID().toString()))
        waitUntil("云端切歌后播放第二首") { driver.current?.title == titles[1] }
        api("POST", "/karaoke/queue/control", JSONObject().put("sessionId", session).put("action", "REPLAY")
            .put("idempotencyKey", UUID.randomUUID().toString()))
        waitUntil("重唱") { driver.restarts == 1 }

        // 第二首占位 2 秒唱完 → 本地切歌（队列空 → 停止）→ 回报，云端镜像当前歌曲为空
        waitUntil("唱完后停止") { driver.current == null }
        waitUntil("云端镜像同步唱完") { mirrorNow() == null }
        assertNull(engine.core.state.nowPlaying)
        engine.loop.stop()
        engine.stop()
        println("[e2e] 通过：点两首、云端切歌、重唱、本地唱完切歌并回报，tenant=$tenant store=$store")
    }
}
