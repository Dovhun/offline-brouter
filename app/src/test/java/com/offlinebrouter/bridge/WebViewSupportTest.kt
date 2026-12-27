package com.offlinebrouter.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewSupportTest {

    @Test
    fun `isAllowedLocalOrigin enforces http scheme, loopback host, exact port, and no userInfo`() {
        assertTrue(WebViewSupport.isAllowedLocalOrigin("http://127.0.0.1:17777"))
        assertTrue(WebViewSupport.isAllowedLocalOrigin("http://127.0.0.1:17777/"))
        assertTrue(WebViewSupport.isAllowedLocalOrigin("http://localhost:17777"))
        assertTrue(WebViewSupport.isAllowedLocalOrigin("HTTP://LOCALHOST:17777/index.html#map=12/49/25"))
        assertTrue(
            WebViewSupport.isAllowedLocalOrigin(
                "http://127.0.0.1:17777/brouter?lonlats=24.71,48.92|24.72,48.93&format=gpx&trackname=My Route",
            ),
        )

        // Scheme, port, host, and credential spoofing matrix
        assertFalse(WebViewSupport.isAllowedLocalOrigin(null))
        assertFalse(WebViewSupport.isAllowedLocalOrigin(""))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("file://localhost/etc/passwd"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("file://localhost:17777/etc/passwd"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("file:///android_asset/web/index.html"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("https://127.0.0.1:17777"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("https://localhost:17777"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http://127.0.0.1"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http://localhost/"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http://127.0.0.1:8080/brouter"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http://localhost:17778/"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http://user@127.0.0.1:17777/"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http://127.0.0.1:17777@evil.example/"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http://127.0.0.1.evil.example:17777/"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http://192.168.1.5:17777/"))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("javascript:alert(1)"))

        assertTrue(WebViewSupport.isAllowedLocalOrigin("http", "127.0.0.1", 17777))
        assertTrue(WebViewSupport.isAllowedLocalOrigin("http", "localhost", 17777))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("file", "localhost", 17777))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http", "127.0.0.1", 9999))
        assertFalse(WebViewSupport.isAllowedLocalOrigin("http", "127.0.0.1", 17777, "user"))
    }

    @Test
    fun `resolveDownloadExtension enforces allowlist and defaults blank format to gpx`() {
        assertEquals("gpx", WebViewSupport.resolveDownloadExtension(null))
        assertEquals("gpx", WebViewSupport.resolveDownloadExtension(""))
        assertEquals("gpx", WebViewSupport.resolveDownloadExtension("GPX"))
        assertEquals("geojson", WebViewSupport.resolveDownloadExtension("geojson"))
        assertEquals("kml", WebViewSupport.resolveDownloadExtension("KML"))
        assertEquals("csv", WebViewSupport.resolveDownloadExtension("csv"))

        for (bad in listOf("apk", "html", "js", "sh", "../gpx")) {
            val rejected = runCatching { WebViewSupport.resolveDownloadExtension(bad) }.isFailure
            assertTrue("Expected format '$bad' to be rejected", rejected)
        }
    }

    @Test
    fun `pickBestSavedUrl prioritizes live URL with hash over stale pendingWebUrl`() {
        val bare = "http://127.0.0.1:17777/"
        val stalePending = "http://127.0.0.1:17777/#map=10/49.0000/24.0000/standard"
        val newerLive = "http://127.0.0.1:17777/#map=14/48.5000/24.5000/offline_vector&lonlats=24.5,48.5"
        val external = "https://evil.example/#map=14/48.5/24.5"

        // Default (stale pending): live URL with hash wins
        assertEquals(newerLive, WebViewSupport.pickBestSavedUrl(stalePending, newerLive))
        // Explicit fresh pending (just confirmed language change): pending wins
        assertEquals(stalePending, WebViewSupport.pickBestSavedUrl(stalePending, newerLive, preferPending = true))
        // Live URL lost hash -> pending with hash rescues state
        assertEquals(stalePending, WebViewSupport.pickBestSavedUrl(stalePending, bare))
        // External URLs are never returned
        assertEquals(bare, WebViewSupport.pickBestSavedUrl(external, bare))
        assertNull(WebViewSupport.pickBestSavedUrl(external, external))
    }
}
