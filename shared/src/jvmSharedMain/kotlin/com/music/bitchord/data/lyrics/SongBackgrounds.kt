package com.music.bitchord.data.lyrics

import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A song's background — what it was written for, what it is about, and what
 * its harder phrases mean — looked up once on the web by Claude and kept on
 * the device, so a translation, an explanation and a batch translating ahead
 * can all read the song the way it is meant rather than line by line.
 *
 * Only the title, artist and album are sent, never the lyrics. The search is
 * held to wikis that write about songs (namu.wiki first, which covers
 * Japanese, vocal-synth and Korean songs in Korean), with one search of the
 * whole web after where nothing turned up. Haiku does it whatever model
 * translates: in tests it found more, for a fifth of Sonnet's price.
 *
 * What comes back is a summary, not the lyrics: a phrase longer than a short
 * expression, or a sentence that repeats the lyrics, is dropped here even when
 * the model was told not to quote.
 */
object SongBackgrounds {
    @Serializable
    data class Note(val phrase: String, val meaning: String)

    @Serializable
    data class Background(
        /** False when nothing reliable was found; kept so the song is not searched again for a while. */
        val found: Boolean,
        val background: String = "",
        val notes: List<Note> = emptyList(),
        /** "high", "medium" or "low", as the model judged its sources. */
        val confidence: String = "",
        /** The sites it came from, by name. */
        val sources: List<String> = emptyList(),
        val at: Long = 0,
        val searches: Int = 0,
        /** The language it was written in. */
        val language: String = "",
        /** The title as readers of [language] write it — official, or the wikis' and fans' — or empty. */
        val title: String = "",
    )

    /**
     * The song as the player names it: what is searched for. [sungBy] is the
     * upload's own artist when the title named someone else as the maker — a
     * cover's "抜錨 / ナナホシ管弦楽団" sung by Wolpis Carter.
     */
    data class SongName(val title: String, val artist: String, val album: String? = null, val sungBy: String? = null)

    /** Settings' switch; nothing is looked up while it is off. Stored backgrounds are still used. */
    @Volatile
    var enabled: Boolean = false

    /** Search the whole web once more when the wikis had nothing. */
    @Volatile
    var widenWhenMissing: Boolean = true

    /** Who looks the song up when it is looked up on its own: Haiku by default, Sonnet for a closer read at about four times the cost. */
    @Volatile
    var researchModel: String = LyricsTranslation.CLAUDE_HAIKU

    const val DIRECTORY = "song_background_v1"
    private const val MISSING_KEPT_MS = 30L * 24L * 60L * 60L * 1000L
    private const val MAX_NOTES = 8
    private const val MAX_MAKER_CHARS = 40
    private const val MAX_TITLE_CHARS = 60
    private const val MAX_PHRASE_CHARS = 12
    private const val WHOLE_LINE_CHARS = 8
    private const val QUOTE_RUN_CHARS = 12
    // Not genius.com: Claude's search refuses it as a domain ("not accessible to
    // our user agent"), and one refused domain fails the whole request.
    private val WIKIS = listOf("namu.wiki", "wikipedia.org", "vocadb.net")

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val names = ConcurrentHashMap<String, SongName>()
    private val memory = ConcurrentHashMap<String, Background>()
    private val running = ConcurrentHashMap<String, CompletableDeferred<Background?>>()

    /** The player names the song it is showing lyrics for, so a request about the track can name it too. */
    fun noteSong(trackId: String, title: String, artist: String, album: String? = null) {
        if (trackId.isBlank() || title.isBlank()) return
        if (names.size > 500) names.clear()
        names[trackId] = nameFor(title, artist, album)
    }

    /**
     * The song's name with a maker the title carries after a slash taken out
     * of it: a cover is uploaded as "抜錨 / ナナホシ管弦楽団" under the singer
     * who covered it, and is looked up — and kept — as the original's. A
     * slash naming the upload's own artist is only dropped.
     */
    internal fun nameFor(title: String, artist: String, album: String? = null): SongName {
        val albumName = album?.takeIf { it.isNotBlank() }
        val parts = title.split(" / ", " ／ ", "／").map { it.trim() }
        if (parts.size != 2 || parts.any { it.isEmpty() }) return SongName(title, artist, albumName)
        val (name, after) = parts
        val singer = artist.artistForLyricsSearch()
        fun same(a: String, b: String) = a.lowercase(Locale.ROOT).replace(" ", "") == b.lowercase(Locale.ROOT).replace(" ", "")
        if (same(after, singer)) return SongName(name, artist, albumName)
        // Too long to be a credit, or a credit run together: left as it is.
        if (after.length > MAX_MAKER_CHARS) return SongName(title, artist, albumName)
        return SongName(name, after, albumName, sungBy = artist)
    }

    fun nameOf(trackId: String): SongName? = names[trackId]

    /** The song, when its background is to be looked up: the setting on, active AI usable, and nothing kept for it yet. */
    fun toLookUp(
        trackId: String,
        provider: AiProviderId = LyricsTranslation.activeProvider,
        geminiModel: String = LyricsTranslation.geminiModel,
    ): SongName? {
        if (!enabled || !LyricsTranslation.isKeyUsable(provider)) return null
        val safeGeminiModel = GeminiClient.sanitizeModel(geminiModel)
        if (provider == AiProviderId.GEMINI && !GeminiClient.supportsGoogleSearch(safeGeminiModel, LyricsTranslation.geminiFreeTier)) {
            return null
        }
        val name = nameOf(trackId) ?: return null
        val key = storageKey(name.title, name.artist, provider, safeGeminiModel)
        return name.takeIf { stored(it.title, it.artist, provider = provider, geminiModel = safeGeminiModel) == null && running[key] == null }
    }

    /** One key per song whatever the upload: its name, cleaned the way lyric searches clean it. */
    internal fun keyOf(title: String, artist: String): String {
        fun clean(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ").trim()
        val raw = clean(title.forLyricsSearch()) + "\u0000" + clean(artist.artistForLyricsSearch())
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)
    }

    /** Separate cache key for Gemini backgrounds (`bg_gemini\0...`), keeping existing Claude keys 100% unchanged. */
    internal fun geminiKeyOf(title: String, artist: String, model: String = LyricsTranslation.geminiModel): String {
        fun clean(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ").trim()
        val safeModel = GeminiClient.sanitizeModel(model)
        val raw = "bg_gemini\u0000" + safeModel + "\u0000" + clean(title.forLyricsSearch()) + "\u0000" + clean(artist.artistForLyricsSearch())
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)
    }

    internal fun storageKey(
        title: String,
        artist: String,
        provider: AiProviderId = LyricsTranslation.activeProvider,
        geminiModel: String = LyricsTranslation.geminiModel,
    ): String =
        when (provider) {
            AiProviderId.CLAUDE -> keyOf(title, artist)
            AiProviderId.GEMINI -> geminiKeyOf(title, artist, geminiModel)
        }

    private fun directory(): File? = (LyricsTranslation.keepDir ?: LyricsTranslation.cacheDir)?.let { File(it, DIRECTORY) }

    /** Strictly filters Gemini background sources to valid public hostnames, dropping arbitrary sentences or invalid entries. */
    internal fun sanitizeGeminiSources(sources: List<String>): List<String> =
        sources
            .map(GeminiClient::normalizeHost)
            .filter { host ->
                host.length <= MAX_TITLE_CHARS &&
                    host.none { it.isWhitespace() } &&
                    GeminiClient.isValidDomainHost(host)
            }
            .distinct()
            .take(6)

    /** What is stored for the song, if anything still current: a "not found" lasts [MISSING_KEPT_MS]. */
    fun stored(
        title: String,
        artist: String,
        now: Long = System.currentTimeMillis(),
        provider: AiProviderId = LyricsTranslation.activeProvider,
        geminiModel: String = LyricsTranslation.geminiModel,
    ): Background? {
        val key = storageKey(title, artist, provider, geminiModel)
        val raw = memory[key] ?: directory()?.let { File(it, "$key.json") }?.takeIf { it.isFile }
            ?.let { file -> runCatching { json.decodeFromString<Background>(file.readText()) }.getOrNull() }
            ?.let { decoded ->
                if (provider == AiProviderId.GEMINI) decoded.copy(sources = sanitizeGeminiSources(decoded.sources)) else decoded
            }
            ?.also { memory[key] = it }
        val value = if (raw != null && provider == AiProviderId.GEMINI) {
            val sanitized = sanitizeGeminiSources(raw.sources)
            if (sanitized != raw.sources) raw.copy(sources = sanitized).also { memory[key] = it } else raw
        } else {
            raw
        }
        return value?.takeIf { usable(it, now) }
    }

    internal fun usable(value: Background, now: Long): Boolean = value.found || now - value.at < MISSING_KEPT_MS

    fun storedFor(trackId: String): Background? = nameOf(trackId)?.let { stored(it.title, it.artist) }?.takeIf { it.found }

    private fun save(
        title: String,
        artist: String,
        value: Background,
        provider: AiProviderId = LyricsTranslation.activeProvider,
        geminiModel: String = LyricsTranslation.geminiModel,
    ) {
        val key = storageKey(title, artist, provider, geminiModel)
        memory[key] = value
        runCatching {
            val dir = directory() ?: return
            dir.mkdirs()
            val target = File(dir, "$key.json")
            val temporary = File(dir, "$key.json.tmp")
            temporary.writeText(json.encodeToString(Background.serializer(), value))
            if (!temporary.renameTo(target)) {
                target.delete()
                temporary.renameTo(target)
            }
        }
    }

    /** How many songs have a background stored, and the bytes they take. */
    fun storedCount(): Pair<Int, Long> {
        val files = directory()?.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        return files.size to files.sumOf { it.length() }
    }

    fun clearAll() {
        memory.clear()
        directory()?.listFiles()?.forEach { it.delete() }
    }

    /**
     * The song's background: stored, or looked up now when Settings allows it
     * and the snapshotted AI provider can be asked. [lyrics] is only for keeping
     * the lyrics out of what is kept. Null when there is none and none can be had.
     */
    suspend fun ensure(
        song: SongName,
        targetLanguageTag: String,
        lyrics: List<String>,
        provider: AiProviderId = LyricsTranslation.activeProvider,
        geminiModel: String = LyricsTranslation.geminiModel,
    ): Background? {
        val safeGeminiModel = GeminiClient.sanitizeModel(geminiModel)
        stored(song.title, song.artist, provider = provider, geminiModel = safeGeminiModel)?.let { return it.takeIf { it.found } }
        if (!enabled || !LyricsTranslation.isKeyUsable(provider)) return null
        if (provider == AiProviderId.GEMINI && !GeminiClient.supportsGoogleSearch(safeGeminiModel, LyricsTranslation.geminiFreeTier)) {
            return null
        }
        val key = storageKey(song.title, song.artist, provider, safeGeminiModel)
        val mine = CompletableDeferred<Background?>()
        val already = running.putIfAbsent(key, mine)
        if (already != null) return already.await()
        try {
            val target = targetLanguageTag.trim().ifBlank { "en" }
            val stillCurrent = {
                LyricsTranslation.activeProvider == provider &&
                    (provider != AiProviderId.GEMINI || GeminiClient.sanitizeModel(LyricsTranslation.geminiModel) == safeGeminiModel)
            }
            if (!stillCurrent()) {
                mine.complete(null)
                return null
            }
            val found = if (provider == AiProviderId.GEMINI) {
                if (!GeminiClient.supportsGoogleSearch(safeGeminiModel, LyricsTranslation.geminiFreeTier)) {
                    null
                } else {
                    researchGemini(song, target, lyrics, safeGeminiModel)
                }
            } else {
                var first = research(song, target, WIKIS, lyrics)
                if (first?.found == false && widenWhenMissing && stillCurrent()) {
                    first = research(song, target, null, lyrics)?.let { wide ->
                        wide.copy(searches = wide.searches + first.searches)
                    } ?: first
                }
                first
            }
            found?.let { save(song.title, song.artist, it, provider, safeGeminiModel) }
            mine.complete(found?.takeIf { it.found })
            return found?.takeIf { it.found }
        } catch (error: Throwable) {
            mine.complete(null)
            throw error
        } finally {
            running.remove(key, mine)
        }
    }

    private suspend fun researchGemini(
        song: SongName,
        target: String,
        lyrics: List<String>,
        model: String,
    ): Background? =
        withContext(Dispatchers.IO) {
            val input = buildJsonObject {
                put("title", song.title)
                put("artist", song.artist)
                song.sungBy?.let { put("sung_by", it) }
                song.album?.let { put("album", it) }
            }
            val system = instruction(target) +
                "\nPrefer reliable song wikis such as namu.wiki, wikipedia.org, and vocadb.net when available."
            val result = GeminiClient.ask(
                purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
                system = system,
                model = model,
                input = input.toString(),
                schema = SCHEMA,
                maxTokens = 4_000,
                useGoogleSearch = true,
            ) { text, meta ->
                val parsed = parse(text, target, lyrics)
                if (parsed == null) {
                    LyricsTranslation.Parsed(null, ClaudeFailure.BAD_ANSWER, detail = "background not readable")
                } else {
                    // P1-08: Accept only strictly validated Grounding chunk hosts, never model-generated sources.
                    val verifiedSources = sanitizeGeminiSources(meta.groundingDomains)
                    val searches = (meta.searches ?: 0).coerceAtLeast(parsed.searches)
                    val cleaned = clean(parsed.copy(sources = verifiedSources, searches = searches), lyrics)
                    LyricsTranslation.Parsed(cleaned)
                }
            }
            result.value
        }

    private suspend fun research(song: SongName, target: String, domains: List<String>?, lyrics: List<String>): Background? =
        withContext(Dispatchers.IO) {
            val tools = searchTools(domains)
            val input = buildJsonObject {
                put("title", song.title)
                put("artist", song.artist)
                song.sungBy?.let { put("sung_by", it) }
                song.album?.let { put("album", it) }
            }
            val result = LyricsTranslation.askClaude(
                purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
                system = instruction(target),
                model = researchModel,
                input = input.toString(),
                schema = SCHEMA,
                effort = "medium",
                maxTokens = 8_000,
                tools = tools,
                forceProvider = AiProviderId.CLAUDE,
            ) { text -> parse(text, target, lyrics)?.let { LyricsTranslation.Parsed(it) } ?: LyricsTranslation.Parsed(null, ClaudeFailure.BAD_ANSWER, detail = "background not readable") }
            result.value
        }

    /** The web search as this research asks it: twice at most, by Claude itself, on [domains] or anywhere. */
    internal fun searchTools(domains: List<String>?): kotlinx.serialization.json.JsonArray = buildJsonArray {
        add(
            buildJsonObject {
                put("type", "web_search_20260209")
                put("name", "web_search")
                put("max_uses", 2)
                // Searched by Claude itself: the filtering code's calls failed four times in five in tests.
                putJsonArray("allowed_callers") { add("direct") }
                if (domains != null) putJsonArray("allowed_domains") { domains.forEach { add(it) } }
            },
        )
    }

    /** The sites a batch's research may search: one try, no wider second search. */
    internal val batchDomains: List<String> get() = WIKIS

    /** The background's own answer, as one field of a translation batch's answer. */
    internal val batchSchema: JsonObject get() = SCHEMA

    /** The key the background goes under in a translation batch's answer. */
    const val BATCH_FIELD = "song_background"

    /**
     * What a translation batch is told when the song's background is to be
     * looked up in the same request: research first, filed under [BATCH_FIELD],
     * then read only for tone and word choice.
     */
    internal fun batchInstruction(target: String): String = buildString {
        appendLine()
        appendLine("Before you translate, research the song named in \"song\" with the web search. Put what you find in \"$BATCH_FIELD\", following these rules:")
        append(instruction(target))
        appendLine("Then translate. Use what you found only for tone and word choice, as rule 10 says.")
    }

    /**
     * Files the background a translation batch looked up for [song]: the
     * answer's [BATCH_FIELD], kept out of the lyrics as [parse] keeps any
     * other. A song not found is kept as such, so it is not searched again for
     * a month. Nothing when the field is missing or unreadable.
     */
    internal fun fileBatchAnswer(song: SongName, target: String, field: kotlinx.serialization.json.JsonElement?, lyrics: List<String>, searches: Int): Background? {
        val text = (field as? JsonObject)?.toString() ?: return null
        val value = parse(text, target, lyrics)?.copy(searches = searches) ?: return null
        save(song.title, song.artist, value, AiProviderId.CLAUDE)
        return value
    }

    private fun instruction(target: String): String {
        val language = Locale.forLanguageTag(target.replace('_', '-')).getDisplayName(Locale.ENGLISH).ifBlank { target }
        return buildString {
            appendLine("You research one song for a lyric translator in a music app.")
            appendLine("Search the web for this exact song by its title and artist before you answer. When \"sung_by\" is given, the upload is that singer's cover: research the original song by \"artist\".")
            appendLine("Write in $language ($target), whatever language the sources are in: the background and every note's meaning in $language, only the phrases themselves as the song writes them.")
            appendLine("- \"background\": 3 to 5 short sentences: what the song was written for (anime, drama, game, film) if anything, what it is about, and what the artist or official sources said about it. Say which parts are fan interpretation.")
            appendLine("- \"notes\": up to $MAX_NOTES hard expressions in the song, each as a short \"phrase\" of a few words and its \"meaning\". Never copy a whole lyric line.")
            appendLine("  Put first what a translator would miss: wordplay and puns, above all two words read alike (in Japanese, one reading written with two sets of kanji; in Korean or Chinese, one sound with two meanings), double meanings, a title hidden in the words; then slang, archaic or literary words, and references.")
            appendLine("  Look for them in what the song's wiki pages and fan explanations say about its words. Leave out plain words a dictionary explains, and the song's or artist's own name.")
            appendLine("- \"title\": the song's title as $language readers write it: the official $language title if there is one, else the one $language wikis and fans use (for Korean, the name of the song's namu.wiki article). Copy it from a source that writes it so; when no $language source names the song in $language, leave it empty. Never a translation or reading of your own.")
            appendLine("- \"confidence\": \"high\" if official or well-sourced, \"medium\" if from a reliable wiki, \"low\" otherwise.")
            appendLine("- \"sources\": the sites you used, by name.")
            appendLine("Use only what the search results say about this exact song. Never quote the lyrics. Never invent facts, credits or interviews.")
            appendLine("If you cannot find this exact song, set \"found\" to false and leave the other fields empty.")
            appendLine("Before you answer, check that the background and the meanings are written in $language.")
        }
    }

    private val SCHEMA: JsonObject by lazy {
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("found") { put("type", "boolean") }
                putJsonObject("background") { put("type", "string") }
                putJsonObject("notes") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("phrase") { put("type", "string") }
                            putJsonObject("meaning") { put("type", "string") }
                        }
                        putJsonArray("required") {
                            add("phrase")
                            add("meaning")
                        }
                        put("additionalProperties", false)
                    }
                }
                putJsonObject("title") { put("type", "string") }
                putJsonObject("confidence") { put("type", "string") }
                putJsonObject("sources") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                }
            }
            putJsonArray("required") {
                add("found")
                add("background")
                add("notes")
                add("title")
                add("confidence")
                add("sources")
            }
            put("additionalProperties", false)
        }
    }

    @Serializable
    private data class Answer(
        val found: Boolean = false,
        val background: String = "",
        val notes: List<Note> = emptyList(),
        val confidence: String = "",
        val sources: List<String> = emptyList(),
        val title: String = "",
    )

    internal fun parse(text: String, target: String, lyrics: List<String>, now: Long = System.currentTimeMillis()): Background? {
        val answer = runCatching { json.decodeFromString<Answer>(text) }.getOrNull() ?: return null
        val raw = Background(
            found = answer.found && answer.background.isNotBlank(),
            background = answer.background.trim(),
            notes = answer.notes,
            confidence = answer.confidence.trim().lowercase(Locale.ROOT),
            sources = answer.sources.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(6),
            at = now,
            language = target,
            // A title, not a sentence: anything longer is not one.
            title = answer.title.trim().takeIf { it.length <= MAX_TITLE_CHARS }.orEmpty(),
        )
        return clean(raw, lyrics)
    }

    /**
     * The lyrics kept out of what is kept: a note whose phrase is longer than
     * an expression, and any sentence of the summary that repeats
     * [QUOTE_RUN_CHARS] characters of a lyric line, are dropped.
     */
    internal fun clean(value: Background, lyrics: List<String>): Background {
        if (!value.found) return value.copy(background = "", notes = emptyList(), title = "")
        val allLines = lyrics.map(::squash)
        val lines = allLines.filter { it.length >= QUOTE_RUN_CHARS }
        // A whole lyric line given as a "phrase" is a quote, however short the line.
        val wholeLines = allLines.filter { it.length >= WHOLE_LINE_CHARS }.toSet()
        fun quotes(text: String): Boolean {
            val flat = squash(text)
            if (flat.length < QUOTE_RUN_CHARS) return false
            return lines.any { line ->
                (0..line.length - QUOTE_RUN_CHARS).any { start -> flat.contains(line.substring(start, start + QUOTE_RUN_CHARS)) }
            }
        }
        val sentences = value.background.split(Regex("(?<=[.!?。！？])\\s+|\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        val kept = sentences.filterNot(::quotes).joinToString(" ")
        val notes = value.notes
            .map { Note(it.phrase.trim(), it.meaning.trim()) }
            .filter { note ->
                val phrase = squash(note.phrase)
                phrase.isNotEmpty() && note.meaning.isNotEmpty() && phrase.length <= MAX_PHRASE_CHARS &&
                    phrase !in wholeLines && !quotes(note.meaning)
            }
            .take(MAX_NOTES)
        val safeTitle = value.title.trim().takeIf { title ->
            title.isNotEmpty() && title.length <= MAX_TITLE_CHARS &&
                squash(title) !in wholeLines && !quotes(title)
        }.orEmpty()
        val safeSources = value.sources
            .map { it.trim() }
            .filter { source ->
                source.isNotEmpty() && source.length <= MAX_TITLE_CHARS &&
                    squash(source) !in wholeLines && !quotes(source)
            }
            .distinct()
            .take(6)
        return value.copy(
            found = kept.isNotBlank(),
            background = kept,
            notes = notes,
            title = safeTitle,
            sources = if (kept.isNotBlank()) safeSources else emptyList(),
        )
    }

    /** Letters and digits only, lower case: so spacing and punctuation cannot hide a quote. */
    private fun squash(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    /** The song's name and, where one is kept, its background, for a request's input. */
    internal fun context(
        trackId: String?,
        provider: AiProviderId = LyricsTranslation.activeProvider,
        geminiModel: String = LyricsTranslation.geminiModel,
    ): JsonObject? {
        val name = trackId?.let(::nameOf) ?: return null
        val found = stored(name.title, name.artist, provider = provider, geminiModel = geminiModel)?.takeIf { it.found }
        return buildJsonObject {
            put("title", name.title)
            put("artist", name.artist)
            if (found != null) {
                if (found.title.isNotBlank()) put("title_in_language", found.title)
                put("background", found.background)
                if (found.notes.isNotEmpty()) {
                    put(
                        "phrase_notes",
                        JsonArray(found.notes.map { note -> buildJsonObject { put("phrase", note.phrase); put("meaning", note.meaning) } }),
                    )
                }
            }
        }
    }
}
