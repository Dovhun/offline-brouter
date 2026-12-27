package com.offlinebrouter.bridge

import android.webkit.JavascriptInterface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WebAppBridgeTest {

    @Test
    fun `openExportDialog and reportJsError expose exact JavascriptInterface String signatures`() {
        val methods = WebAppBridge::class.java.declaredMethods.associateBy { it.name }

        val openExport = methods["openExportDialog"]
        assertNotNull("openExportDialog must exist", openExport)
        assertTrue(
            "openExportDialog must carry @JavascriptInterface",
            openExport!!.isAnnotationPresent(JavascriptInterface::class.java),
        )
        assertArrayEquals(
            arrayOf(String::class.java, String::class.java, String::class.java, String::class.java),
            openExport.parameterTypes,
        )

        val reportErr = methods["reportJsError"]
        assertNotNull("reportJsError must exist", reportErr)
        assertTrue(
            "reportJsError must carry @JavascriptInterface",
            reportErr!!.isAnnotationPresent(JavascriptInterface::class.java),
        )
        assertArrayEquals(arrayOf(String::class.java), reportErr.parameterTypes)

        val setNav = methods["setNavHudEnabled"]
        assertNotNull("setNavHudEnabled must exist", setNav)
        assertTrue(
            "setNavHudEnabled must carry @JavascriptInterface",
            setNav!!.isAnnotationPresent(JavascriptInterface::class.java),
        )
        assertArrayEquals(arrayOf(Boolean::class.javaPrimitiveType), setNav.parameterTypes)

        val clearRoute = methods["clearCachedRoute"]
        assertNotNull("clearCachedRoute must exist", clearRoute)
        assertTrue(
            "clearCachedRoute must carry @JavascriptInterface",
            clearRoute!!.isAnnotationPresent(JavascriptInterface::class.java),
        )
        assertArrayEquals(emptyArray<Class<*>>(), clearRoute.parameterTypes)

        val updateViewport = methods["updateViewport"]
        assertNotNull("updateViewport must exist", updateViewport)
        assertTrue(
            "updateViewport must carry @JavascriptInterface",
            updateViewport!!.isAnnotationPresent(JavascriptInterface::class.java),
        )
        assertArrayEquals(
            Array(6) { Double::class.javaPrimitiveType },
            updateViewport.parameterTypes,
        )
    }

    @Test
    fun `web export assets avoid non-standard CSS selectors and disabled attribute on exportButton`() {
        val webDir = resolveWebAssetsDir()
        val indexHtml = File(webDir, "index.html").readText()
        val exportJs = File(webDir, "export-bridge.js").readText()
        val appBridgeJs = File(webDir, "app-bridge.js").readText()

        // Ensure index.html loads export-bridge.js and #exportButton is not disabled
        assertTrue("index.html must load export-bridge.js", indexHtml.contains("src=\"export-bridge.js\""))
        val exportTagMatch = Regex("<a[^>]*id=\"exportButton\"[^>]*>", RegexOption.DOT_MATCHES_ALL)
            .find(indexHtml)
        assertNotNull("#exportButton anchor tag must exist in index.html", exportTagMatch)
        val exportTag = exportTagMatch!!.value
        assertFalse("#exportButton must not carry disabled class", exportTag.contains("disabled"))

        // Regression guard: native querySelector must NEVER use jQuery-only :selected pseudo-selector
        val combinedJs = "$exportJs\n$appBridgeJs"
        assertFalse(
            "Custom JS must never pass jQuery-only :selected to querySelector",
            combinedJs.contains(":selected"),
        )
        assertTrue(
            "export-bridge.js must invoke AndroidBridge.openExportDialog",
            exportJs.contains("AndroidBridge.openExportDialog("),
        )
        assertTrue(
            "export-bridge.js must coerce bridge arguments explicitly to String",
            exportJs.contains("String(name || '')") && exportJs.contains("String(profile || '')"),
        )
    }

    private fun resolveWebAssetsDir(): File {
        val candidates = listOf(
            File("src/main/assets/web"),
            File("app/src/main/assets/web"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate assets/web from ${File(".").absolutePath}")
    }
}
