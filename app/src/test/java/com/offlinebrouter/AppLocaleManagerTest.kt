package com.offlinebrouter

import com.offlinebrouter.AppLocaleManager.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AppLocaleManagerTest {

    @Test
    fun resolvesSystemUkrainianAndEnglishModesCleanly() {
        // System mode resolves uk* -> uk, everything else -> en
        assertEquals("uk", AppLocaleManager.resolveLanguage(Mode.SYSTEM, "uk"))
        assertEquals("uk", AppLocaleManager.resolveLanguage(Mode.SYSTEM, "uk-UA"))
        assertEquals("uk", AppLocaleManager.resolveLanguage(Mode.SYSTEM, "uk_UA"))
        assertEquals("uk", AppLocaleManager.resolveLanguage(Mode.SYSTEM, "UK-ua"))
        assertEquals("en", AppLocaleManager.resolveLanguage(Mode.SYSTEM, "en"))
        assertEquals("en", AppLocaleManager.resolveLanguage(Mode.SYSTEM, "en-US"))
        assertEquals("en", AppLocaleManager.resolveLanguage(Mode.SYSTEM, "pl-PL"))
        assertEquals("en", AppLocaleManager.resolveLanguage(Mode.SYSTEM, "de-DE"))
        assertEquals("en", AppLocaleManager.resolveLanguage(Mode.SYSTEM, ""))
        assertEquals("en", AppLocaleManager.resolveLanguage(Mode.SYSTEM, null))

        // Explicit overrides ignore system locale
        assertEquals("uk", AppLocaleManager.resolveLanguage(Mode.UK, "en-US"))
        assertEquals("en", AppLocaleManager.resolveLanguage(Mode.EN, "uk-UA"))

        // Mode parsers
        assertEquals(Mode.SYSTEM, AppLocaleManager.modeFromCode(null))
        assertEquals(Mode.SYSTEM, AppLocaleManager.modeFromCode("system"))
        assertEquals(Mode.UK, AppLocaleManager.modeFromCode("uk"))
        assertEquals(Mode.EN, AppLocaleManager.modeFromCode("EN"))
        assertEquals(Mode.SYSTEM, AppLocaleManager.modeFromAppCompatTags(""))
        assertEquals(Mode.UK, AppLocaleManager.modeFromAppCompatTags("uk-UA"))
        assertEquals(Mode.EN, AppLocaleManager.modeFromAppCompatTags("en,uk"))
    }

    @Test
    fun englishAndUkrainianStringsXmlHaveExactKeyAndFormatSpecifierParity() {
        val resDir = resolveResDir()
        val enFile = File(resDir, "values/strings.xml")
        val ukFile = File(resDir, "values-uk/strings.xml")
        val localeConfig = File(resDir, "xml/locales_config.xml")

        assertTrue("values/strings.xml must exist", enFile.isFile)
        assertTrue("values-uk/strings.xml must exist", ukFile.isFile)
        assertTrue("xml/locales_config.xml must exist", localeConfig.isFile)

        val cfgText = localeConfig.readText()
        assertTrue(cfgText.contains("android:name=\"en\""))
        assertTrue(cfgText.contains("android:name=\"uk\""))

        val enStrings = parseStringsXml(enFile)
        val ukStrings = parseStringsXml(ukFile)

        val missingInUk = enStrings.keys - ukStrings.keys
        val extraInUk = ukStrings.keys - enStrings.keys
        assertTrue("Missing keys in values-uk/strings.xml: $missingInUk", missingInUk.isEmpty())
        assertTrue("Unexpected extra keys in values-uk/strings.xml: $extraInUk", extraInUk.isEmpty())

        val fmtRegex = Regex("""%(?:\d+\$)?(?:[0-9.]*[sdf])""")
        for ((key, enVal) in enStrings) {
            val ukVal = ukStrings.getValue(key)
            assertTrue("Empty EN string for $key", enVal.isNotBlank())
            assertTrue("Empty UK string for $key", ukVal.isNotBlank())
            val enSpecs = fmtRegex.findAll(enVal).map { it.value }.sorted().toList()
            val ukSpecs = fmtRegex.findAll(ukVal).map { it.value }.sorted().toList()
            assertEquals("Format specifier mismatch for key '$key'", enSpecs, ukSpecs)
        }
    }

    private fun parseStringsXml(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>(nodes.length)
        for (i in 0 until nodes.length) {
            val el = nodes.item(i)
            val name = el.attributes.getNamedItem("name").nodeValue
            map[name] = el.textContent.orEmpty()
        }
        return map
    }

    private fun resolveResDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate res dir from ${File(".").absolutePath}")
    }
}
