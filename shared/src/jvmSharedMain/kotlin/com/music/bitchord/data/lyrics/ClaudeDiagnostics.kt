package com.music.bitchord.data.lyrics

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Why a Claude request gave nothing usable — for the diagnostics log and the lyric status line. */
enum class ClaudeFailure {
    /** Not sent: resting after a rate limit or an overloaded answer. */
    COOLDOWN,
    /** Not sent: this month's spending limit is reached. */
    BUDGET,
    /** Not sent: today's limit for answers asked as they are needed is reached. */
    DAILY_BUDGET,
    /** 401/403, or a key refused earlier and not sent again. */
    KEY_REJECTED,
    /** 400 "credit balance is too low". */
    NO_CREDIT,
    /** 429. */
    RATE_LIMIT,
    /** 529. */
    OVERLOADED,
    /** Any other 5xx. */
    SERVER_ERROR,
    /** Any other 4xx: something about the request itself. */
    BAD_REQUEST,
    /** KO: 404 naming the model: Anthropic retired the model this build asks for. */
    MODEL_GONE,
    /** The call ran past its deadline. */
    TIMEOUT,
    /** No connection, DNS, TLS — the request never got an answer. */
    NETWORK,
    /** stop_reason "refusal": the safety classifiers declined. */
    REFUSAL,
    /** stop_reason "max_tokens": the answer was cut short. */
    CUT_OFF,
    /** A translation came back with a different number of lines than were sent. */
    LINE_MISMATCH,
    /** The answer arrived but could not be read (not JSON, fields missing, every line blank). */
    BAD_ANSWER,
    /** Anything else. */
    ERROR,
}

/**
 * The last [MAX_ENTRIES] Claude requests and how each one went, kept on the
 * device so a failure can be looked at after the fact — a release build logs
 * nothing anywhere else. Holds no key and no lyrics: what was asked, of which
 * model, the HTTP code, the stop reason, timings, line and token counts, and
 * the first part of any error message the API sent back.
 */
object ClaudeDiagnostics {
    const val PURPOSE_TRANSLATE = "translate"
    const val PURPOSE_MEANING = "meaning"
    const val PURPOSE_ORIGINAL_NAME = "original_name"
    const val PURPOSE_READING = "reading"
    /** A batch of songs translated ahead: one entry when it is sent, one when its answers are filed. */
    const val PURPOSE_BATCH = "batch"
    /** Songs Claude suggests to play next. */
    const val PURPOSE_RECOMMEND = "recommend"
    /** A song's background, looked up on the web; see [SongBackgrounds]. */
    const val PURPOSE_BACKGROUND = "background"
    const val PURPOSE_QUEUE = "queue"
    /** KO: readings over a Japanese line's kanji; see Furigana. */
    const val PURPOSE_FURIGANA = "furigana"
    /** KO: a Spotify track's YouTube Music version, chosen among search results; see SpotifyClaudeMatch. */
    const val PURPOSE_SPOTIFY = "spotify_match"

    @Serializable
    data class Entry(
        /** When the request finished, epoch millis. */
        val at: Long,
        /** [PURPOSE_TRANSLATE], [PURPOSE_MEANING] or [PURPOSE_ORIGINAL_NAME]. */
        val purpose: String,
        val model: String,
        /** Provider wire name ("claude" or "gemini"); defaults to "claude" for legacy entries. */
        val provider: String = AiProviderId.CLAUDE.wireName,
        /** Actual serving model version returned by the API when different/available (e.g. Gemini modelVersion). */
        val responseModel: String? = null,
        /** A [ClaudeFailure] name, or null when the answer was used. */
        val failure: String? = null,
        val httpCode: Int? = null,
        val stopReason: String? = null,
        val elapsedMs: Long = 0,
        /** Lines sent to be translated. */
        val linesAsked: Int? = null,
        /** Lines the answer held. */
        val linesGot: Int? = null,
        val inputTokens: Long? = null,
        val outputTokens: Long? = null,
        /** Web searches the request made, each billed apart from the tokens. */
        val searches: Int? = null,
        /** Input read back from the prompt cache, and written to it. */
        val cacheRead: Long? = null,
        val cacheWrite: Long? = null,
        /** The API's error message, an exception, or what was wrong with the answer — cut short. */
        val detail: String? = null,
    ) {
        val failed: Boolean get() = failure != null
        val failureKind: ClaudeFailure? get() = failure?.let { name -> ClaudeFailure.entries.firstOrNull { it.name == name } }
    }

    private const val MAX_ENTRIES = 50
    private const val FILE_NAME = "claude_diagnostics_v1.json"
    private const val MAX_DETAIL_CHARS = 300
    private val KEY_TOKEN_REGEX = Regex("""(?:sk-ant-|AIza|AQ\.)[A-Za-z0-9._-]{4,}""")

    /**
     * Masks API keys and key-shaped fragments BEFORE truncating or normalizing
     * whitespace so a key sitting across the truncation boundary can never survive.
     */
    fun sanitizeDetail(detail: String?, vararg extraSecrets: String): String? {
        if (detail == null) return null
        var clean: String = detail
        val secrets = buildList {
            extraSecrets.forEach { raw -> raw.filter { it in '!'..'~' }.takeIf { it.isNotEmpty() }?.let(::add) }
            LyricsTranslation.claudeApiKey.filter { it in '!'..'~' }.takeIf { it.isNotEmpty() }?.let(::add)
            GeminiClient.cleanKey().takeIf { it.isNotEmpty() }?.let(::add)
        }
        secrets.forEach { secret ->
            clean = clean.replace(secret, "[REDACTED]")
        }
        clean = KEY_TOKEN_REGEX.replace(clean, "[REDACTED]")
        return clean.replace('\r', ' ').replace('\n', ' ').take(MAX_DETAIL_CHARS)
    }

    /** Formats [entries] for clipboard copy, sanitizing legacy on-disk details too. */
    fun formatCopyText(versionName: String, entries: List<Entry>): String {
        val raw = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
        val header = "Griffin $versionName · AI log (${entries.size})"
        val copyLines = entries.map { entry ->
            buildString {
                append(raw.format(java.util.Date(entry.at)))
                    .append(" · [").append(entry.provider).append("] · ")
                    .append(entry.purpose).append(" · ").append(entry.model)
                entry.responseModel?.takeIf { it.isNotBlank() && it != entry.model }?.let {
                    append(" -> ").append(it)
                }
                append('\n').append(entry.failure ?: "ok")
                if (entry.linesAsked != null) append(" · ").append(entry.linesGot?.toString() ?: "-").append('/').append(entry.linesAsked)
                if (entry.elapsedMs > 0) append(" · ").append(String.format(java.util.Locale.US, "%.1fs", entry.elapsedMs / 1000.0))
                entry.httpCode?.let { append(" · HTTP ").append(it) }
                entry.stopReason?.let { append(" · ").append(it) }
                if (entry.inputTokens != null || entry.outputTokens != null) {
                    append(" · in ").append(entry.inputTokens ?: 0).append("/out ").append(entry.outputTokens ?: 0)
                }
                entry.searches?.takeIf { it > 0 }?.let { append(" · searches ").append(it) }
                entry.cacheRead?.takeIf { it > 0 }?.let { append(" · cache read ").append(it) }
                entry.cacheWrite?.takeIf { it > 0 }?.let { append(" · cache write ").append(it) }
                sanitizeDetail(entry.detail)?.let { append('\n').append("  ").append(it) }
            }
        }
        return (listOf(header) + copyLines).joinToString("\n\n")
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Entry.serializer())
    private val mutex = Mutex()
    private var loaded = false
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())

    /** Newest first. */
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private fun file(): File? =
        (LyricsTranslation.keepDir ?: LyricsTranslation.cacheDir)?.let { File(it, FILE_NAME) }

    /** Reads what was kept from earlier runs, once; later calls do nothing. */
    suspend fun load() {
        mutex.withLock { ensureLoaded() }
    }

    suspend fun record(entry: Entry) {
        val trimmed = entry.copy(detail = sanitizeDetail(entry.detail))
        mutex.withLock {
            ensureLoaded()
            val next = (listOf(trimmed) + _entries.value).take(MAX_ENTRIES)
            _entries.value = next
            save(next)
        }
    }

    suspend fun clear() {
        mutex.withLock {
            loaded = true
            _entries.value = emptyList()
            save(emptyList())
        }
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val read = withContext(Dispatchers.IO) {
            runCatching {
                file()?.takeIf { it.isFile }?.readText()?.let { json.decodeFromString(serializer, it) }
            }.getOrNull()
        }
        // Anything recorded before the file was read stays in front of it.
        if (read != null) _entries.value = (_entries.value + read).take(MAX_ENTRIES)
    }

    private suspend fun save(list: List<Entry>) {
        withContext(Dispatchers.IO) {
            runCatching {
                val target = file() ?: return@runCatching
                target.parentFile?.mkdirs()
                val temporary = File(target.parentFile, "$FILE_NAME.tmp")
                temporary.writeText(json.encodeToString(serializer, list))
                if (!temporary.renameTo(target)) {
                    temporary.copyTo(target, overwrite = true)
                    temporary.delete()
                }
            }
        }
    }
}
