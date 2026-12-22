package com.moozu.watchshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchConfigTest {

    @Test
    fun acceptsFullWatchUrl() {
        val u = "http://192.168.1.10:48098/#/pages-tech/watch"
        assertEquals(u, WatchConfig.normalizeUrl("  $u "))
        assertEquals("https://watch.example.com/m/#/pages-tech/watch?lang=th",
            WatchConfig.normalizeUrl("https://watch.example.com/m/#/pages-tech/watch?lang=th"))
    }

    @Test
    fun addsSchemeAndRoute() {
        assertEquals("http://192.168.1.10:48098/#/pages-tech/watch", WatchConfig.normalizeUrl("192.168.1.10:48098"))
        assertEquals("https://h5.example.com/#/pages-tech/watch", WatchConfig.normalizeUrl("https://h5.example.com/"))
        assertEquals("http://store.local/app/#/pages-tech/watch", WatchConfig.normalizeUrl("http://store.local/app/"))
    }

    @Test
    fun rejectsInvalid() {
        assertNull(WatchConfig.normalizeUrl(null))
        assertNull(WatchConfig.normalizeUrl(""))
        assertNull(WatchConfig.normalizeUrl("   "))
        assertNull(WatchConfig.normalizeUrl("ftp://192.168.1.10/"))
        assertNull(WatchConfig.normalizeUrl("javascript:alert(1)"))
        assertNull(WatchConfig.normalizeUrl("file:///sdcard/x.html"))
        assertNull(WatchConfig.normalizeUrl("http://bad host/"))
        assertNull(WatchConfig.normalizeUrl("http:///nohost"))
    }

    @Test
    fun appendsRoundToHashRoute() {
        assertEquals("http://a/#/pages-tech/watch?round=1", WatchConfig.pageUrl("http://a/#/pages-tech/watch", true))
        assertEquals("http://a/#/pages-tech/watch?lang=en&round=1",
            WatchConfig.pageUrl("http://a/#/pages-tech/watch?lang=en", true))
        assertEquals("http://a/#/pages-tech/watch", WatchConfig.pageUrl("http://a/#/pages-tech/watch", false))
        assertEquals("http://a/#/pages-tech/watch?round=0", WatchConfig.pageUrl("http://a/#/pages-tech/watch?round=0", true))
    }

    @Test
    fun offlineEntryOnlyLanStaffPage() {
        val ok = "http://192.168.1.2:8090/staff/#pass=a.b&key=c&watch=1"
        assertEquals(ok, WatchConfig.offlineEntry(ok))
        assertEquals("http://10.0.0.8/staff/#pass=a", WatchConfig.offlineEntry("http://10.0.0.8/staff/#pass=a"))
        for (bad in listOf(null, "", "http://203.0.113.5:8090/staff/#pass=a", "http://evil.example.com/staff/#pass=a",
            "http://192.168.1.2.evil.com/staff/#pass=a", "http://192.168.1.2:8090/other#pass=a", "http://192.168.1.2/staff/?x=1#pass=a",
            "http://u@192.168.1.2/staff/#pass=a", "http://192.168.1.2/staff/", "javascript:alert(1)", "http://192.168.1.999/staff/#pass=a",
            "http://172.32.0.1/staff/#pass=a", "http://127.0.0.1/staff/#pass=a")) {
            assertNull("$bad", WatchConfig.offlineEntry(bad))
        }
    }

    @Test
    fun switchesOnlyAfterSustainedFailure() {
        val e = "http://10.0.0.8/staff/#pass=a"
        val long = Long.MAX_VALUE / 2
        assertFalse(WatchConfig.useOfflineEntry(1, e, long))
        assertFalse(WatchConfig.useOfflineEntry(2, e, long))
        assertTrue(WatchConfig.useOfflineEntry(3, e, long))
        assertFalse("没有网关的门店不切换", WatchConfig.useOfflineEntry(30, null, long))
        assertFalse("网关页刚打不开：先回去重连主页面", WatchConfig.useOfflineEntry(5, e, 10_000))
        assertTrue(WatchConfig.useOfflineEntry(20, e, 61_000))
    }

    @Test
    fun clampsVibration() {
        assertEquals(50L, WatchConfig.clampVibrate(0))
        assertEquals(600L, WatchConfig.clampVibrate(600))
        assertEquals(5000L, WatchConfig.clampVibrate(60_000))
    }
}
