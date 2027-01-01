package com.music.bitchord

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * KO: the words both Griffin apps call things by, and the older ones they replaced.
 * `terminology-map.json` is the same file the PC app is held to; what is Android's alone
 * (which strings carry a name, which may keep an old word) is in `terminology-android.json`.
 */
internal object Terminology {
    private fun json(name: String): JsonObject =
        Json.parseToJsonElement(File(app, "src/test/resources/$name").readText()).jsonObject

    val app: File = File(".").canonicalFile.let { if (File(it, "app/src").exists()) File(it, "app") else it }

    class Term(source: JsonObject) {
        val id = source.text("id")
        val ko = source.words("ko")
        val en = source.words("en")
        val old = mapOf("ko" to source.getValue("old").jsonObject.words("ko"), "en" to source.getValue("old").jsonObject.words("en"))
        val allow = mapOf("ko" to source.getValue("allow").jsonObject.words("ko"), "en" to source.getValue("allow").jsonObject.words("en"))
        val settingsSearch = source.getValue("settingsSearch").jsonObject.words("ko")

        /** Every spelling of the name the PC app is held to. */
        val agreed: Map<String, Set<String>> = source.getValue("names").jsonObject.getValue("pc").jsonObject.values.map { it.jsonObject }.let { pc ->
            mapOf("ko" to ko.toSet() + pc.map { it.text("ko") }, "en" to en.toSet() + pc.map { it.text("en") })
        }
    }

    private val map = json("terminology-map.json")
    private val android = json("terminology-android.json")

    val terms: List<Term> = map.getValue("terms").jsonArray.map { Term(it.jsonObject) }
    val settingsSearchExtra: List<String> = map.words("settingsSearchExtra")
    private val allowKeys: Map<String, List<String>> = android.getValue("allowKeys").jsonObject.mapValues { it.value.jsonObject.words("ids") }

    /** Term id to string name to its text in each language. */
    val names: Map<String, Map<String, JsonObject>> =
        android.getValue("names").jsonObject.mapValues { (_, strings) -> strings.jsonObject.mapValues { it.value.jsonObject } }

    fun allowedKeys(): Set<String> = allowKeys.keys

    /** The old words left in [text], as "term id: word". */
    fun oldWordsIn(text: String, locale: String, name: String = ""): List<String> =
        terms.filterNot { it.id in allowKeys[name].orEmpty() }.flatMap { term ->
            val rest = term.allow.getValue(locale).fold(text) { left, kept -> left.replace(kept, " ", ignoreCase = true) }
            term.old.getValue(locale).filter { word ->
                if (locale == "ko") word in rest else Regex("\\b${Regex.escape(word)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(rest)
            }.map { "${term.id}: $it" }
        }

    private fun JsonObject.words(key: String): List<String> = (getValue(key) as JsonArray).map { it.jsonPrimitive.content }
}

internal fun JsonObject.text(key: String): String = (getValue(key) as JsonElement).jsonPrimitive.content

/** The app's strings as its screens show them: the brand copies over upstream's, and this fork's own beside them. */
internal object ShownStrings {
    private val compose = File(Terminology.app.parentFile, "sharedUi/src/commonMain/composeResources")

    private fun folder(locale: String) = if (locale == "ko") "values-ko" else "values"

    private fun read(file: File): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.childNodes
        return buildMap {
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as? Element ?: continue
                val items = e.getElementsByTagName("item")
                // A plural's forms and an array's entries read as one text: an old word in any of them counts.
                put(e.getAttribute("name"), if (items.length == 0) e.textContent else (0 until items.length).joinToString(" / ") { items.item(it).textContent })
            }
        }
    }

    fun app(locale: String): Map<String, String> {
        val f = folder(locale)
        return read(File(Terminology.app, "src/main/res/$f/strings.xml")) +
            read(File(Terminology.app, "src/brand/res/$f/strings_brand.xml")) +
            read(File(Terminology.app, "src/main/res/$f/strings_ko.xml"))
    }

    fun shared(locale: String): Map<String, String> =
        File(compose, folder(locale)).listFiles { f -> f.extension == "xml" }.orEmpty().map(::read).fold(emptyMap()) { all, one -> all + one }
}

class TerminologyTest {

    @Test
    fun `the map holds the 34 agreed terms and the 4 setting names that change with them`() {
        assertEquals((1..34).map { it.toString() } + listOf("S1", "S2", "S3", "S4"), Terminology.terms.map { it.id })
    }

    @Test
    fun `an old word is found, and the wordings that only look like one are left`() {
        assertEquals(listOf("3: 대기열"), Terminology.oldWordsIn("대기열에 추가", "ko"))
        assertEquals(emptyList<String>(), Terminology.oldWordsIn("뮤직비디오와 동영상", "ko"))
        assertEquals(emptyList<String>(), Terminology.oldWordsIn("들은 곡 기록 보내기 (스크로블)", "ko"))
        assertEquals(listOf("3: queue"), Terminology.oldWordsIn("Add to Queue", "en"))
        assertEquals(emptyList<String>(), Terminology.oldWordsIn("Original soundtrack", "en"))
        // A key keeps only the word it is listed for.
        assertEquals(emptyList<String>(), Terminology.oldWordsIn("파티", "ko", "shelf_party"))
        assertEquals(listOf("3: 대기열"), Terminology.oldWordsIn("파티 대기열", "ko", "shelf_party"))
    }

    @Test
    fun `no string still uses a replaced word`() {
        for (locale in listOf("ko", "en")) {
            val left = (ShownStrings.app(locale).toList() + ShownStrings.shared(locale).toList())
                .flatMap { (name, text) -> Terminology.oldWordsIn(text, locale, name).map { "$name ($it) $text" } }
            assertTrue("$locale: ${left.size} left\n${left.joinToString("\n")}", left.isEmpty())
        }
    }

    @Test
    fun `each thing is called by the name the PC app uses`() {
        val wrong = mutableListOf<String>()
        for ((id, strings) in Terminology.names) {
            val term = Terminology.terms.single { it.id == id }
            for ((name, text) in strings) for (locale in listOf("ko", "en")) {
                val expected = text.text(locale)
                if (expected !in term.agreed.getValue(locale)) wrong += "$id $name: “$expected” is not in terminology-map.json"
                val shown = listOfNotNull(ShownStrings.app(locale)[name], ShownStrings.shared(locale)[name])
                if (shown.isEmpty() || shown.any { it != expected }) wrong += "$id $name ($locale): $shown, not “$expected”"
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun `every allowed key is still a string that needs it`() {
        val stale = Terminology.allowedKeys().filter { name ->
            listOf("ko", "en").none { locale ->
                listOfNotNull(ShownStrings.app(locale)[name], ShownStrings.shared(locale)[name]).any { Terminology.oldWordsIn(it, locale).isNotEmpty() }
            }
        }
        assertTrue("no longer needed in terminology-android.json: $stale", stale.isEmpty())
    }

    @Test
    fun `no replaced Korean word is written straight into the code`() {
        val root = Terminology.app.parentFile
        // Words these match in other people's data, or that a search still answers to. None is shown as ours.
        val data = setOf("KoHomeLayout.kt", "SettingsWords.kt")
        val literal = Regex(""""((?:\\.|[^"\\])*[가-힣](?:\\.|[^"\\])*)"""")
        val files = listOf("app/src/main", "shared/src", "sharedUi/src", "tv/src", "wearos/src").flatMap { dir ->
            File(root, dir).walkTopDown().filter { f ->
                f.extension == "kt" && f.name !in data && f.toPath().none { it.toString().endsWith("Test") || it.toString() == "test" }
            }.toList()
        }
        assertTrue(files.size > 300)
        val left = files.flatMap { file ->
            file.readLines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") }
                .flatMap { line -> literal.findAll(line).flatMap { Terminology.oldWordsIn(it.groupValues[1], "ko") }.toList() }
                .map { "${file.name} ($it)" }
        }
        assertTrue(left.joinToString("\n"), left.isEmpty())
    }

    @Test
    fun `connecting to a PC names the button the PC app shows`() {
        val ko = ShownStrings.app("ko").getValue("connect_how_to_pair")
        assertTrue(ko, "기기" in ko && "페어링" in ko && "Devices" !in ko)
        val en = ShownStrings.app("en").getValue("connect_how_to_pair")
        assertTrue(en, "Devices" in en && "Pair" in en)
    }
}
