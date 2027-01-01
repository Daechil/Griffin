package com.music.bitchord

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The app is Griffin: every upstream string that names it has a renamed copy in
 * src/brand/res (tools/ko_brand.py). After an upstream merge adds or changes one,
 * this fails until the tool is run again.
 */
class BrandStringsTest {
    /** Strings that mean upstream's own things; they keep its name. Same list as tools/ko_brand.py. */
    private val keep = setOf(
        "tester_code_message",
        "listen_together_official_server_dialog_message",
        "wear_os_section",
        "wear_os_not_installed",
        "wear_os_installing",
        "about_griffin_subtitle",
        "upstream_project_row",
        "upstream_project_subtitle",
    )

    /**
     * English where the two Griffin apps agreed on another word (tools/ko_terms.json): name to
     * upstream's text and ours, both as written in the XML.
     */
    private val terms: Map<String, Pair<String, String>> by lazy {
        Json.parseToJsonElement(File(app.parentFile, "tools/ko_terms.json").readText()).jsonObject.mapValues { (_, v) ->
            v.jsonObject.getValue("from").jsonPrimitive.content to v.jsonObject.getValue("to").jsonPrimitive.content
        }
    }

    /** The body of a string or plural exactly as it stands in the XML. */
    private fun raw(file: File, name: String): String? =
        Regex("<(string|plurals)\\s+name=\"$name\"[^>]*>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL)
            .find(file.readText().replace("\r\n", "\n"))?.groupValues?.get(2)

    private fun renamed(text: String) = text.replace("Music/BitChord", "Music/Griffin")
        .replace(Regex("\\bbitchord\\b"), "Griffin").replace("BitChord", "Griffin")

    /** This fork's own strings that credit what it is built on. */
    private val credits = setOf("about_griffin_subtitle", "upstream_project_row", "upstream_project_subtitle")

    private val app: File = File(".").canonicalFile.let { if (File(it, "app/src").exists()) File(it, "app") else it }

    private fun strings(file: File): Map<String, String> {
        if (!file.exists()) return emptyMap()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val e = nodes.item(i) as Element
            e.getAttribute("name") to e.textContent
        }
    }

    @Test
    fun `every upstream string naming the app is renamed, in every language`() {
        val folders = File(app, "src/main/res").listFiles { f -> f.name.startsWith("values") }.orEmpty()
        var checked = 0
        for (folder in folders) {
            val upstream = strings(File(folder, "strings.xml"))
            val brand = strings(File(app, "src/brand/res/${folder.name}/strings_brand.xml"))
            for ((name, text) in upstream) {
                // Upstream's update dialog writes it "bitchord": the check ignores case.
                if (!text.contains("bitchord", ignoreCase = true) || name in keep) continue
                checked++
                val renamed = brand[name]
                assertTrue("${folder.name}/$name has no Griffin copy: run tools/ko_brand.py", renamed != null)
                assertFalse("${folder.name}/$name still says BitChord", renamed!!.contains("bitchord", ignoreCase = true))
                // Outside Korean and Turkish (whose particles and suffixes change) the copy is
                // exactly upstream's text renamed, so an upstream edit is not hidden behind a stale copy.
                // English with another word agreed on is checked against that word below.
                if (folder.name != "values-ko" && folder.name != "values-tr" && !(folder.name == "values" && name in terms)) {
                    assertEquals("${folder.name}/$name is stale: run tools/ko_brand.py", renamed(text), renamed)
                }
            }
        }
        assertTrue(checked > 100)
    }

    @Test
    fun `English words the two apps agreed on are written over upstream's`() {
        val upstream = File(app, "src/main/res/values/strings.xml")
        val brand = File(app, "src/brand/res/values/strings_brand.xml")
        assertTrue(terms.size > 50)
        for ((name, change) in terms) {
            val (from, to) = change
            assertEquals("$name: upstream's English changed, look at tools/ko_terms.json again", from, raw(upstream, name))
            assertEquals("$name is stale: run tools/ko_brand.py", renamed(to), raw(brand, name))
        }
    }

    @Test
    fun `the name and its Korean particles`() {
        val ko = strings(File(app, "src/brand/res/values-ko/strings_brand.xml"))
        assertEquals("Griffin", ko["app_name"])
        assertEquals("Griffin", strings(File(app, "src/brand/res/values/strings_brand.xml"))["app_name"])
        // Read 그리핀, which ends in a consonant: 을/이, not 를/가.
        assertTrue(ko.getValue("auto_login_subtitle").contains("Griffin을"))
        assertTrue(ko.getValue("source_unrecognised").contains("Griffin이"))
        // The download folder keeps its Latin name.
        assertTrue(ko.getValue("saved_to_bitchord_folder").contains("Music/Griffin"))
        // The update dialog's lower-case "bitchord" is renamed as well.
        assertTrue(ko.getValue("update_available_body").startsWith("Griffin %1\$s"))
    }

    @Test
    fun `Turkish suffixes follow Griffin's front vowel`() {
        val tr = strings(File(app, "src/brand/res/values-tr/strings_brand.xml"))
        assertTrue(tr.isNotEmpty())
        // BitChord'u / 'un / 'a / 'da became Griffin'i / 'in / 'e / 'de.
        val back = Regex("Griffin['’](u|un|a|da|dan|unkinden)(?![a-zçğıöşü])")
        tr.forEach { (name, text) -> assertFalse("values-tr/$name: $text", back.containsMatchIn(text)) }
    }

    @Test
    fun `Compose resources say Griffin too`() {
        val compose = File(app.parentFile, "sharedUi/src/commonMain/composeResources")
        val folders = compose.listFiles { f -> f.name.startsWith("values") }.orEmpty()
        assertTrue(folders.isNotEmpty())
        for (folder in folders) {
            strings(File(folder, "strings.xml")).forEach { (name, text) ->
                assertFalse("${folder.name}/$name: run tools/ko_brand.py", text.contains("bitchord", ignoreCase = true))
            }
        }
    }

    @Test
    fun `the credit keeps naming BitChord`() {
        for (folder in listOf("values", "values-ko")) {
            val own = strings(File(app, "src/main/res/$folder/strings_ko.xml"))
            credits.forEach { assertTrue("$folder/$it", own.getValue(it).contains("BitChord")) }
            assertTrue(folder, own.getValue("upstream_project_subtitle").contains("GPL-3.0"))
        }
    }

    @Test
    fun `this fork's own strings say Griffin`() {
        for (folder in listOf("values", "values-ko")) {
            val own = strings(File(app, "src/main/res/$folder/strings_ko.xml"))
            assertTrue(own.isNotEmpty())
            own.forEach { (name, text) -> assertFalse("$folder/$name", "BitChord" in text && name !in credits) }
        }
    }
}
