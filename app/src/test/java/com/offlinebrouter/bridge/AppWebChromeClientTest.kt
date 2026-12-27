package com.offlinebrouter.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppWebChromeClientTest {

    @Test
    fun `isAllowedLocalOrigin allows loopback HTTP origins on app port and denies others`() {
        assertTrue(AppWebChromeClient.isAllowedLocalOrigin("http://127.0.0.1:17777"))
        assertTrue(AppWebChromeClient.isAllowedLocalOrigin("http://127.0.0.1:17777/"))
        assertTrue(AppWebChromeClient.isAllowedLocalOrigin("http://localhost:17777"))
        assertTrue(AppWebChromeClient.isAllowedLocalOrigin("HTTP://LOCALHOST:17777/"))
        assertTrue(AppWebChromeClient.isAllowedLocalOrigin("http://127.0.0.1:17777/brouter?lonlats=1,2|3,4"))

        assertFalse(AppWebChromeClient.isAllowedLocalOrigin(null))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin(""))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("http://127.0.0.1"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("HTTP://LOCALHOST/"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("http://127.0.0.1:8080"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("http://localhost:17778/"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("https://127.0.0.1:17777"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("file://localhost/etc/passwd"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("file://localhost:17777/etc/passwd"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("http://user@127.0.0.1:17777/"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("http://127.0.0.1:17777@evil.example/"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("http://127.0.0.1.evil.example:17777"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("http://192.168.1.10:17777"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("https://brouter.de"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("file:///android_asset/web/index.html"))
        assertFalse(AppWebChromeClient.isAllowedLocalOrigin("not a valid uri"))
    }

    @Test
    fun `PendingCallbackSlot resolves superseded callback with null and never double-invokes`() {
        val events = ArrayList<String>()
        val slot = AppWebChromeClient.PendingCallbackSlot<String>()
        assertFalse(slot.hasPending())

        slot.replace { events.add("first:$it") }
        assertTrue(slot.hasPending())
        assertTrue(events.isEmpty())

        // Replacing before resolution must cancel first callback with null
        slot.replace { events.add("second:$it") }
        assertEquals(listOf("first:null"), events)
        assertTrue(slot.hasPending())

        // Resolving delivers value once and clears slot
        slot.resolve("content://track.gpx")
        slot.resolve("content://ignored.gpx")
        assertFalse(slot.hasPending())
        assertEquals(listOf("first:null", "second:content://track.gpx"), events)
    }
}
