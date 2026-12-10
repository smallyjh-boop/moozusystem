package com.moozu.boxshell

import moozu.playerbox.queue.QueueEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoxConfigTest {
    private val secret = "ab".repeat(32)
    private val ok = BoxConfig("http://192.168.1.10:48080", "123", "456", "BOX-V301", secret)

    @Test
    fun validConfigPasses() {
        assertTrue(ok.validate().isEmpty())
        assertTrue(ok.copy(baseUrl = "192.168.1.10:48080/", secret = " ${secret.uppercase()} ").validate().isEmpty())
    }

    @Test
    fun eachFieldIsChecked() {
        assertEquals(listOf(BoxConfig.Field.BASE_URL), ok.copy(baseUrl = "ftp://x").validate())
        assertEquals(listOf(BoxConfig.Field.BASE_URL), ok.copy(baseUrl = "").validate())
        assertEquals(listOf(BoxConfig.Field.TENANT), ok.copy(tenantId = "0").validate())
        assertEquals(listOf(BoxConfig.Field.STORE), ok.copy(storeId = "abc").validate())
        assertEquals(listOf(BoxConfig.Field.DEVICE), ok.copy(deviceCode = "带中文").validate())
        assertEquals(listOf(BoxConfig.Field.SECRET), ok.copy(secret = "xyz").validate())
        assertEquals(listOf(BoxConfig.Field.SECRET), ok.copy(secret = "").validate())
        assertEquals(listOf(BoxConfig.Field.MEDIA), ok.copy(mediaUrlTemplate = "songs/{songId}").validate())
        assertEquals(listOf(BoxConfig.Field.PLACEHOLDER), ok.copy(placeholderSeconds = 2).validate())
        assertEquals(listOf(BoxConfig.Field.ROOM), ok.copy(roomLabel = "x".repeat(21)).validate())
    }

    @Test
    fun baseUrlNormalized() {
        assertEquals("http://10.0.0.2:48080", BoxConfig.normalizeBaseUrl(" 10.0.0.2:48080/ "))
        assertEquals("https://cloud.example.com", BoxConfig.normalizeBaseUrl("https://cloud.example.com/admin-api/"))
        assertNull(BoxConfig.normalizeBaseUrl("http://x/?a=1"))
        val n = ok.copy(baseUrl = "10.0.0.2:48080/", secret = secret.uppercase(), deviceCode = " BOX-1 ").normalized()
        assertEquals("http://10.0.0.2:48080", n.baseUrl)
        assertEquals(secret, n.secret)
        assertEquals("BOX-1", n.deviceCode)
    }

    @Test
    fun mediaUrlFromTemplate() {
        assertNull(ok.mediaUrl("MOCK", "s1"))
        val c = ok.copy(mediaUrlTemplate = "http://nas/songs/{provider}/{songId}.mp4")
        assertEquals("http://nas/songs/MOCK/a%20b.mp4", c.mediaUrl("MOCK", "a b"))
        assertNull(c.mediaUrl("MOCK", null))
    }

    @Test
    fun parseBindCodeUrlAndJson() {
        val empty = BoxConfig("", "", "", "", "")
        val u = BoxConfig.parseBindCode(
            "moozubox://bind?base=http%3A%2F%2F10.0.0.2%3A48080&tenant=12&store=34&device=BOX-1&secret=$secret&room=V301",
            empty
        )!!
        assertEquals(BoxConfig("http://10.0.0.2:48080", "12", "34", "BOX-1", secret, roomLabel = "V301"), u)
        assertTrue(u.validate().isEmpty())
        val j = BoxConfig.parseBindCode("""{"tenantId":12,"storeId":34,"deviceCode":"BOX-2","secret":"$secret"}""", ok)!!
        assertEquals(ok.copy(tenantId = "12", storeId = "34", deviceCode = "BOX-2"), j)
        // 只带密钥的二维码只覆盖密钥
        assertEquals(ok.copy(secret = "cd".repeat(32)), BoxConfig.parseBindCode("{\"secret\":\"${"cd".repeat(32)}\"}", ok))
        assertNull(BoxConfig.parseBindCode("http://not-a-bind-code", ok))
        assertNull(BoxConfig.parseBindCode("{bad json", ok))
    }

    @Test
    fun parsesBackendGeneratedBindUri() {
        // 与后端 DeviceBindUriTest 同一字符串（KaraokeDeviceService.bindUri 生成）
        val c = BoxConfig.parseBindCode(
            "moozubox://bind?base=http%3A%2F%2F192.168.1.10%3A48080&tenant=101&store=202&device=BOX-V301" +
                "&secret=abcdef0123456789abcdef0123456789&room=V%20301", BoxConfig("", "", "", "", "")
        )!!
        assertEquals(BoxConfig("http://192.168.1.10:48080", "101", "202", "BOX-V301",
            "abcdef0123456789abcdef0123456789", roomLabel = "V 301"), c)
        assertTrue(c.validate().isEmpty())
    }

    @Test
    fun mediaPrefersEntryUrlThenTemplateThenPlaceholder() {
        val tpl = ok.copy(mediaUrlTemplate = "http://nas/songs/{provider}/{songId}.mp4", placeholderSeconds = 60)
        val withUrl = QueueEntry("e1", "MOCK", "s1", mediaUrl = "https://cdn.example.com/s1.mp4", durationSec = 215)
        val plain = QueueEntry("e2", "MOCK", "s2")
        assertEquals("https://cdn.example.com/s1.mp4", tpl.mediaFor(withUrl))
        assertEquals("http://nas/songs/MOCK/s2.mp4", tpl.mediaFor(plain))
        assertEquals("http://nas/songs/MOCK/s3.mp4", tpl.mediaFor(QueueEntry("e3", "MOCK", "s3", mediaUrl = "ftp://x")))
        assertNull(ok.mediaFor(plain))
        assertEquals(215_000L, tpl.placeholderMsFor(withUrl))
        assertEquals(60_000L, tpl.placeholderMsFor(plain))
    }
}
