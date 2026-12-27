package com.offlinebrouter.bridge

import android.webkit.JavascriptInterface
import androidx.activity.OnBackPressedDispatcher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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

        val isOnline = methods["isOnline"]
        assertNotNull("isOnline must exist", isOnline)
        assertTrue(isOnline!!.isAnnotationPresent(JavascriptInterface::class.java))
        assertArrayEquals(emptyArray<Class<*>>(), isOnline.parameterTypes)

        val resolveMissing = methods["resolveMissingTile"]
        assertNotNull("resolveMissingTile must exist", resolveMissing)
        assertTrue(resolveMissing!!.isAnnotationPresent(JavascriptInterface::class.java))
        assertArrayEquals(
            arrayOf(String::class.java, String::class.java, Double::class.javaPrimitiveType, Double::class.javaPrimitiveType),
            resolveMissing.parameterTypes,
        )

        val openTarget = methods["openDataManagerForTarget"]
        assertNotNull("openDataManagerForTarget must exist", openTarget)
        assertTrue(openTarget!!.isAnnotationPresent(JavascriptInterface::class.java))
        assertArrayEquals(
            arrayOf(
                Double::class.javaPrimitiveType, Double::class.javaPrimitiveType,
                Double::class.javaPrimitiveType, Double::class.javaPrimitiveType,
                Double::class.javaPrimitiveType, Double::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, String::class.java, String::class.java,
            ),
            openTarget.parameterTypes,
        )

        val dlRd5 = methods["downloadMissingRd5"]
        assertNotNull("downloadMissingRd5 must exist", dlRd5)
        assertTrue(dlRd5!!.isAnnotationPresent(JavascriptInterface::class.java))
        assertArrayEquals(arrayOf(String::class.java), dlRd5.parameterTypes)

        val cancelRd5 = methods["cancelMissingRd5Download"]
        assertNotNull("cancelMissingRd5Download must exist", cancelRd5)
        assertTrue(cancelRd5!!.isAnnotationPresent(JavascriptInterface::class.java))
        assertArrayEquals(emptyArray<Class<*>>(), cancelRd5.parameterTypes)

        val getLang = methods["getAppLanguage"]
        assertNotNull("getAppLanguage must exist", getLang)
        assertTrue(getLang!!.isAnnotationPresent(JavascriptInterface::class.java))
        assertArrayEquals(emptyArray<Class<*>>(), getLang.parameterTypes)

        val openLangPicker = methods["openLanguagePicker"]
        assertNotNull("openLanguagePicker must exist", openLangPicker)
        assertTrue(openLangPicker!!.isAnnotationPresent(JavascriptInterface::class.java))
        assertArrayEquals(emptyArray<Class<*>>(), openLangPicker.parameterTypes)

        val setModalOpen = methods["setWebModalOpen"]
        assertNotNull("setWebModalOpen must exist", setModalOpen)
        assertTrue(setModalOpen!!.isAnnotationPresent(JavascriptInterface::class.java))
        assertArrayEquals(arrayOf(Boolean::class.javaPrimitiveType), setModalOpen.parameterTypes)
    }

    @Test
    fun `web export assets avoid non-standard CSS selectors and disabled attribute on exportButton`() {
        val webDir = resolveWebAssetsDir()
        val indexHtml = File(webDir, "index.html").readText()
        val exportJs = File(webDir, "export-bridge.js").readText()
        val appBridgeJs = File(webDir, "app-bridge.js").readText()

        // Ensure index.html loads layer-persistence.js & i18n.js in exact dependency order
        val pmtilesIdx = indexHtml.indexOf("src=\"pmtiles-layers.js\"")
        val persistIdx = indexHtml.indexOf("src=\"layer-persistence.js\"")
        val appBridgeIdx = indexHtml.indexOf("src=\"app-bridge.js\"")
        val i18nIdx = indexHtml.indexOf("src=\"i18n.js\"")
        val i18nModalsIdx = indexHtml.indexOf("src=\"i18n-modals.js\"")
        val exportIdx = indexHtml.indexOf("src=\"export-bridge.js\"")
        val fallbackUiIdx = indexHtml.indexOf("src=\"route-fallback-ui.js\"")
        val fallbackIdx = indexHtml.indexOf("src=\"route-fallback.js\"")
        val navHudIdx = indexHtml.indexOf("src=\"nav-hud.js\"")
        assertTrue("pmtiles-layers.js must load before layer-persistence.js", pmtilesIdx in 0 until persistIdx)
        assertTrue("layer-persistence.js must load before app-bridge.js", persistIdx < appBridgeIdx)
        assertTrue("index.html must load i18n.js", i18nIdx >= 0)
        assertTrue("i18n-modals.js must load right after i18n.js and before export-bridge.js", i18nModalsIdx in (i18nIdx + 1) until exportIdx)
        val i18nModalsJs = File(webDir, "i18n-modals.js").readText()
        assertTrue("i18n-modals.js must expose window.closeActiveWebModal", i18nModalsJs.contains("window.closeActiveWebModal"))
        assertTrue("i18n.js must load before export-bridge.js", i18nIdx < exportIdx)
        assertTrue("i18n.js must load before route-fallback-ui.js", i18nIdx < fallbackUiIdx)
        assertTrue("route-fallback-ui.js must load before route-fallback.js", fallbackUiIdx < fallbackIdx)
        assertTrue("i18n.js must load before nav-hud.js", i18nIdx < navHudIdx)
        assertTrue("index.html must render #appLangBtn in navbar", indexHtml.contains("id=\"appLangBtn\""))
        val i18nJs = File(webDir, "i18n.js").readText()
        assertTrue("i18n.js must call AndroidBridge.openLanguagePicker()", i18nJs.contains("AndroidBridge.openLanguagePicker()"))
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
        // Regression guard: online routing fallback was removed in favor of in-place .rd5 download
        val fallbackJs = File(webDir, "route-fallback.js").readText() +
            "\n" + File(webDir, "route-fallback-ui.js").readText() +
            "\n" + File(webDir, "route-guard.js").readText()
        assertFalse("Online route proxy path must not remain in web JS", fallbackJs.contains("/api/route-online"))
        assertTrue("route-fallback.js must call downloadMissingRd5", fallbackJs.contains("AndroidBridge.downloadMissingRd5("))
        assertTrue(
            "export-bridge.js must invoke AndroidBridge.openExportDialog",
            exportJs.contains("AndroidBridge.openExportDialog("),
        )
        assertTrue(
            "export-bridge.js must coerce bridge arguments explicitly to String",
            exportJs.contains("String(name || '')") && exportJs.contains("String(profile || '')"),
        )
    }

    @Test
    fun `web view url preservation keeps loopback map hash and rejects external urls`() {
        val bare = "http://127.0.0.1:17777/"
        val withHash = "http://127.0.0.1:17777/#map=13/49.3270/25.6770/esri_hybrid&lonlats=25.68,49.32;25.55,49.25&profile=gravel"
        val external = "https://example.com/#map=13/49.3/25.6/standard"

        assertTrue(WebViewSupport.isLocalUrl(withHash))
        assertFalse(WebViewSupport.isLocalUrl(external))
        assertTrue(WebViewSupport.pickBestSavedUrl(withHash, bare) == withHash)
        assertTrue(WebViewSupport.pickBestSavedUrl(bare, withHash) == withHash)
        assertTrue(WebViewSupport.pickBestSavedUrl(external, bare) == bare)
        assertTrue(WebViewSupport.pickBestSavedUrl(external, external) == null)
    }

    @Test
    fun `web modal back callback closes active modal and falls through safely on stale state`() {
        var fallbackBackCount = 0
        var staleRestoreCount = 0
        var jsReply: String? = "true"
        val dispatcher = OnBackPressedDispatcher { fallbackBackCount++ }
        val callback = WebViewSupport.createWebModalBackCallback(
            dispatcher = dispatcher,
            evaluateCloseJs = { cb -> cb(jsReply) },
            onStaleState = { staleRestoreCount++ },
        )
        dispatcher.addCallback(callback)

        // Disabled by default: normal back passes directly to fallback
        assertFalse(callback.isEnabled)
        dispatcher.onBackPressed()
        assertEquals(1, fallbackBackCount)
        assertEquals(0, staleRestoreCount)

        // Enabled with active modal ("true"): consumes Back without exiting app
        callback.isEnabled = true
        jsReply = "true"
        dispatcher.onBackPressed()
        assertEquals(1, fallbackBackCount)
        assertEquals(0, staleRestoreCount)
        assertTrue(callback.isEnabled)

        // Enabled with stale state ("false"): self-disables, restores FAB, and forwards Back
        jsReply = "false"
        dispatcher.onBackPressed()
        assertFalse(callback.isEnabled)
        assertEquals(1, staleRestoreCount)
        assertEquals(2, fallbackBackCount)

        // Enabled with "null" reply: same anti-trap safety guard
        callback.isEnabled = true
        jsReply = "null"
        dispatcher.onBackPressed()
        assertFalse(callback.isEnabled)
        assertEquals(2, staleRestoreCount)
        assertEquals(3, fallbackBackCount)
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
