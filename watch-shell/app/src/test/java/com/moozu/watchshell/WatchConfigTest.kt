package com.moozu.watchshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun clampsVibration() {
        assertEquals(50L, WatchConfig.clampVibrate(0))
        assertEquals(600L, WatchConfig.clampVibrate(600))
        assertEquals(5000L, WatchConfig.clampVibrate(60_000))
    }
}
