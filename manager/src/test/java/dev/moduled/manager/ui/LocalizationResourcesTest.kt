package dev.moduled.manager.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

/** Keep translations complete as screens and formatted messages evolve. */
class LocalizationResourcesTest {
    private val root = listOf(File("."), File("..")).first {
        File(it, "manager/src/main/res").isDirectory
    }
    private val formats = Regex("%(?:[0-9]+\\$)?[-#+ 0,(<]*[0-9]*(?:\\.[0-9]+)?[a-zA-Z%]")

    private fun strings(directory: File): Map<String, String> {
        assertTrue("Missing resources: $directory", directory.isDirectory)
        val result = linkedMapOf<String, String>()
        directory.listFiles()!!.filter { it.extension == "xml" }.forEach { file ->
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = document.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as org.w3c.dom.Element
                if (element.getAttribute("translatable") == "false") continue
                val name = element.getAttribute("name")
                assertNull("Duplicate $name in $directory", result.put(name, element.textContent))
            }
        }
        return result
    }

    @Test fun translationsCoverEveryScreenAndPreserveFormatArguments() {
        for (module in listOf("manager", "standalone-ui")) {
            val resources = File(root, "$module/src/main/res")
            val baseline = strings(File(resources, "values"))
            for (locale in listOf("ru", "uk")) {
                val translated = strings(File(resources, "values-$locale"))
                assertEquals("Missing or stale $module/$locale keys", baseline.keys, translated.keys)
                baseline.forEach { (name, text) ->
                    val value = translated.getValue(name)
                    assertFalse("Empty $locale/$name", value.isBlank())
                    assertEquals("Format arguments: $locale/$name",
                        formats.findAll(text).map { it.value }.sorted().toList(),
                        formats.findAll(value).map { it.value }.sorted().toList())
                    assertEquals("Paragraph breaks: $locale/$name",
                        Regex("\\\\n").findAll(text).count(), Regex("\\\\n").findAll(value).count())
                }
            }
        }
    }

    @Test fun translationsDoNotSilentlyCopyEnglishSentences() {
        val invariant = setOf("app_name", "patcher_section_apk", "patcher_info_abi", "patcher_info_sha256",
            "patcher_mirror_bytes", "patcher_report_header_collapsed", "patcher_report_header_expanded",
            "card_version_value")
        val resources = File(root, "manager/src/main/res")
        val baseline = strings(File(resources, "values"))
        for (locale in listOf("ru", "uk")) {
            val translated = strings(File(resources, "values-$locale"))
            baseline.filterKeys { it !in invariant }.forEach { (name, text) ->
                assertNotEquals("Untranslated $locale/$name", text, translated[name])
            }
        }
    }

    @Test fun explicitEnglishResourcesAgreeWithFallback() {
        val resources = File(root, "manager/src/main/res")
        val baseline = strings(File(resources, "values"))
        strings(File(resources, "values-en")).forEach { (name, text) ->
            assertEquals("English fallback drift: $name", baseline[name], text)
        }
    }

    @Test fun androidLanguagePickerAdvertisesPackagedLocales() {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(root, "manager/src/main/res/xml/locales_config.xml"))
        val nodes = document.getElementsByTagName("locale")
        val locales = (0 until nodes.length).map {
            (nodes.item(it) as org.w3c.dom.Element).getAttribute("android:name")
        }
        assertEquals(listOf("en", "ru", "uk"), locales)
        val build = File(root, "manager/build.gradle").readText()
        assertTrue("Translations would be stripped from the APK",
            build.contains("resourceConfigurations += ['en', 'ru', 'uk']"))
    }
}
