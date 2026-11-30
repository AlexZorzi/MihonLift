package com.owlynights.mihonlift

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Checks every translation (res/values-xx/strings.xml) against the English strings, so a pull
 * request with a new or updated language fails here with a readable message rather than at
 * build or run time. See docs/TRANSLATING.md.
 */
class TranslationsTest {

    private val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private class Strings(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>, val untranslatable: Set<String>)

    private fun load(file: File): Strings {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val strings = LinkedHashMap<String, String>()
        val untranslatable = HashSet<String>()
        val stringNodes = doc.getElementsByTagName("string")
        for (i in 0 until stringNodes.length) {
            val e = stringNodes.item(i) as Element
            strings[e.getAttribute("name")] = e.textContent
            if (e.getAttribute("translatable") == "false") untranslatable += e.getAttribute("name")
        }
        val plurals = LinkedHashMap<String, Map<String, String>>()
        val pluralNodes = doc.getElementsByTagName("plurals")
        for (i in 0 until pluralNodes.length) {
            val e = pluralNodes.item(i) as Element
            val items = e.getElementsByTagName("item")
            plurals[e.getAttribute("name")] = (0 until items.length).associate {
                val item = items.item(it) as Element
                item.getAttribute("quantity") to item.textContent
            }
        }
        return Strings(strings, plurals, untranslatable)
    }

    /** Format placeholders (%1$s, %2$d, %1$.1f, %d…), sorted; "%%" is a literal percent. */
    private fun placeholders(s: String): List<String> =
        Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[sdfx]").findAll(s.replace("%%", "")).map { it.value }.sorted().toList()

    private val english by lazy { load(File(res, "values/strings.xml")) }

    private val translations: List<File>
        get() = res.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") }
            .mapNotNull { dir -> File(dir, "strings.xml").takeIf { it.isFile } }

    @Test
    fun translationsMatchEnglish() {
        val problems = mutableListOf<String>()
        for (file in translations) {
            val lang = file.parentFile!!.name.removePrefix("values-")
            val t = try {
                load(file)
            } catch (e: Exception) {
                problems += "$lang: not valid XML: ${e.message}"
                continue
            }
            for ((key, text) in t.strings) {
                val en = english.strings[key]
                when {
                    en == null -> problems += "$lang: \"$key\" does not exist in English (renamed or removed?)"
                    key in english.untranslatable -> problems += "$lang: \"$key\" must not be translated"
                    placeholders(text) != placeholders(en) ->
                        problems += "$lang: \"$key\" has placeholders ${placeholders(text)}, English has ${placeholders(en)}"
                }
            }
            for ((key, items) in t.plurals) {
                val en = english.plurals[key]
                if (en == null) {
                    problems += "$lang: plurals \"$key\" does not exist in English"
                    continue
                }
                if ("other" !in items) problems += "$lang: plurals \"$key\" needs an \"other\" item"
                val enPlaceholders = placeholders(en.getValue("other"))
                items["other"]?.let {
                    if (placeholders(it) != enPlaceholders) problems += "$lang: plurals \"$key\" (other) has placeholders ${placeholders(it)}, English has $enPlaceholders"
                }
            }
        }
        assertTrue("Translation problems:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun apostrophesAndQuotesAreEscaped() {
        // Android drops an unescaped ' or " (and aapt rejects the apostrophe): write \' and \".
        val problems = mutableListOf<String>()
        for (file in translations + File(res, "values/strings.xml")) {
            file.readLines().forEachIndexed { i, line ->
                val text = Regex(">(.*)</(string|item)>").find(line)?.groupValues?.get(1) ?: return@forEachIndexed
                if (Regex("(?<!\\\\)['\"]").containsMatchIn(text)) {
                    problems += "${file.parentFile!!.name}/strings.xml:${i + 1}: escape ' and \" as \\' and \\\""
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun everyLanguageIsListedInTheApp() {
        // build.gradle.kts turns the values-xx folders into BuildConfig.LANGUAGES (the in-app list).
        val folders = translations.map { it.parentFile!!.name.removePrefix("values-") }
        for (lang in folders.filter { Regex("[a-z]{2,3}").matches(it) }) {
            assertTrue("$lang missing from BuildConfig.LANGUAGES", lang in BuildConfig.LANGUAGES)
        }
    }
}
