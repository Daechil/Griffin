package com.music.bitchord.data.sources.lossless

import com.music.bitchord.BuildConfig
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.runCatchingCancellable
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.lossless.ZarzSession.Companion.urlEncoded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** One catalogue row from a lossless provider, before it becomes a Song. */
data class LosslessTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Int?,
    val coverUrl: String?,
    val explicit: Boolean,
    val maxBitDepth: Int? = null,
    val maxSampleRateHz: Int? = null,
    val isrc: String? = null,
)

/** [transport] is `dash` when [url] is a manifest rather than the file itself. */
data class LosslessStream(val url: String, val format: StreamFormat, val transport: String? = null)

/**
 * Single-entry cache for Tidal's public client-credentials OAuth token.
 * [reject] clears the cache only if the currently cached token is still the exact [used]
 * reference that received a 401, eliminating the race where a stale 401 wipes a concurrently
 * refreshed token.
 */
internal class TidalTokenCache(
    private val clock: () -> Instant = Instant::now,
) {
    private class Entry(val token: String, val expiresAt: Instant)

    private val lock = Mutex()
    @Volatile private var current: Entry? = null

    suspend fun get(fetch: suspend () -> Pair<String, Int>): String = lock.withLock {
        val now = clock()
        current?.takeIf { it.token.isNotBlank() && now < it.expiresAt }?.let { return it.token }
        val (fresh, lifetimeSec) = fetch()
        if (fresh.isBlank()) throw ZarzException("Tidal gave no access token")
        val expiresAt = clock() + Duration.ofSeconds((lifetimeSec - 60).coerceAtLeast(60).toLong())
        current = Entry(fresh, expiresAt)
        fresh
    }

    suspend fun reject(used: String) = lock.withLock {
        val cached = current ?: return@withLock
        if (cached.token === used) {
            current = null
        }
    }

    internal fun peek(): String? = current?.token

    internal suspend fun clear() = lock.withLock {
        current = null
    }
}

/**
 * Shared in-flight and TTL search cache for built-in lossless catalogues.
 *
 * Only clean answers (including empty lists) are cached for [ttlMs]. Errors, 401/403/428/429,
 * cancellations, and timeouts are never cached. Cancelling one caller never fails others or
 * poisons the cache; if every caller disappears before the request is dispatched, the unsent
 * request is cancelled instead of sent. A foreground caller joining a background request that
 * fails fast on HTTP 429 retries once under foreground rules instead of inheriting that 429.
 */
internal class LosslessSearchCache<T>(
    private val ttlMs: Long = SEARCH_CACHE_TTL_MS,
    private val scope: CoroutineScope = defaultScope,
    internal var clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry<T>(
        val work: Deferred<Result<T>>,
        val startedAtMs: Long,
        val foreground: Boolean,
        var waiters: Int = 1,
        var dispatched: Boolean = false,
        @Volatile var lastAccessMs: Long = startedAtMs,
    )

    private val entries = ConcurrentHashMap<String, Entry<T>>()

    suspend fun get(
        key: String,
        foreground: Boolean,
        produce: suspend () -> T,
    ): T {
        var retriedForeground = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val entry = synchronized(entries) {
                val now = clock()
                val live = entries[key]?.takeIf {
                    (it.work.isActive || now - it.startedAtMs < ttlMs) &&
                        (!retriedForeground || it.foreground)
                }
                if (live != null) {
                    live.lastAccessMs = now
                    live.waiters++
                    live
                } else {
                    if (entries.size >= MAX_ENTRIES) pruneLocked(now)
                    lateinit var created: Entry<T>
                    // Joining, leaving and crossing the send boundary must agree on the last waiter.
                    val priority = LosslessPriority(foreground) { dispatched ->
                        synchronized(entries) {
                            if (created.waiters == 0) throw CancellationException("No active callers")
                            created.dispatched = dispatched
                        }
                    }
                    var succeeded = false
                    val work = scope.async(priority, start = CoroutineStart.LAZY) {
                        try {
                            val value = produce()
                            succeeded = true
                            Result.success(value)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Result.failure(error)
                        }
                    }
                    created = Entry(work, now, foreground)
                    entries[key] = created
                    work.invokeOnCompletion { cause ->
                        if (cause != null || !succeeded) entries.remove(key, created)
                    }
                    created
                }
            }
            val result = try {
                currentCoroutineContext().ensureActive()
                entry.work.start()
                entry.work.await()
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) throw cancelled
                entries.remove(key, entry)
                continue
            } finally {
                val cancel = synchronized(entries) {
                    entry.waiters--
                    val abandoned = entry.waiters == 0 && !entry.dispatched && !entry.work.isCompleted
                    if (abandoned) entries.remove(key, entry)
                    abandoned
                }
                if (cancel) entry.work.cancel()
            }

            if (result.isSuccess) return result.getOrThrow()
            entries.remove(key, entry)
            val err = result.exceptionOrNull()!!
            if (!retriedForeground && foreground && !entry.foreground && err is ZarzException && err.rateLimited) {
                retriedForeground = true
                continue
            }
            throw err
        }
    }

    fun clear() = entries.clear()

    fun clearCompleted() {
        entries.entries.removeIf { !it.value.work.isActive }
    }

    internal fun size(): Int = entries.size

    private fun pruneLocked(now: Long) {
        entries.entries.removeIf { !it.value.work.isActive && now - it.value.startedAtMs >= ttlMs }
        if (entries.size >= MAX_ENTRIES) {
            entries.entries
                .filterNot { it.value.work.isActive }
                .minByOrNull { it.value.lastAccessMs }
                ?.let { entries.remove(it.key, it.value) }
        }
    }

    companion object {
        const val SEARCH_CACHE_TTL_MS = 10 * 60_000L
        const val MAX_ENTRIES = 128
        private val defaultScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/**
 * The built-in Tidal and Qobuz sources: catalogue search against each service's
 * own public web API, streams through the broker the SpotiFLAC extensions use —
 * see [ZarzSession]. Logic ported from SpotiFLAC-Extension `tidal-web` and
 * `qobuz-web` (LGPL-3.0), by way of GripS.
 */
sealed class LosslessProvider(val id: String, val label: String, appVersion: String) {
    internal val searchCache = LosslessSearchCache<List<LosslessTrack>>()

    // GRIFFIN: broker requests send Mornye/$appVersion; catalogue requests keep LosslessProvider.userAgent.
    val session = ZarzSession(
        appVersion = appVersion,
        userAgent = { "Mornye/$appVersion" },
        onForget = { clearSearchCache() },
    )

    suspend fun search(query: String, limit: Int): List<LosslessTrack> {
        if (session.isRefused()) return emptyList()
        val foreground = coroutineContext[LosslessPriority]?.foreground ?: true
        val cacheKey = "$limit:${query.trim().lowercase(Locale.ROOT)}"
        return searchCache.get(cacheKey, foreground) { fetchSearch(query, limit) }
    }

    protected abstract suspend fun fetchSearch(query: String, limit: Int): List<LosslessTrack>

    /** Drops every cached search answer (used on session forget or provider off). */
    internal fun clearSearchCache() = searchCache.clear()

    /** Drops completed search answers while keeping in-flight lookups shared (manual quality upgrade). */
    internal fun clearCompletedSearchCache() = searchCache.clearCompleted()

    /**
     * Null when the provider has no lossless copy; throws [VerificationRequired] when unverified.
     * [advertised] is what the search said of the track, for a broker that leaves the stream's own
     * resolution out.
     */
    abstract suspend fun stream(trackId: String, advertised: StreamFormat? = null): LosslessStream?

    /** One-use ticket the broker wants before a stream call, bound to the track being asked for. */
    protected suspend fun ticket(provider: String, resource: String): String {
        val payload = session.post(
            "/tickets",
            buildJsonObject {
                put("capability", "download_ticket")
                put("provider", provider)
                put("resource_hash", ZarzSession.sha256Hex("$provider:track:${resource.lowercase()}"))
            },
        )
        return (payload.str("ticket_id").ifBlank { payload.str("ticket") }).ifBlank {
            throw ZarzException("Ticket response held no ticket")
        }
    }

    data object Tidal : LosslessProvider("tidal", "Tidal", "tidal-web@1.2.5") {
        private const val API = "https://tidal.com/v1"
        private const val CLIENT_ID = "txNoH4kkV41MfH25"
        private const val CLIENT_KEY = "dQjy0MinCEvxi1O4UmxvxWnDjt4cgHBPw8ll6nYBk98="
        internal val tokenCache = TidalTokenCache()

        /** Tidal's signed-out web session: search answers nothing else since 2026-11-20. */
        private suspend fun accessToken(): String = tokenCache.get {
            val response = http(
                "https://auth.tidal.com/v1/oauth2/token",
                method = "POST",
                body = "client_id=$CLIENT_ID&client_secret=${CLIENT_KEY.urlEncoded()}&grant_type=client_credentials",
                contentType = "application/x-www-form-urlencoded",
            )
            val body = response.second?.jsonObject ?: throw ZarzException("Tidal token request failed (HTTP ${response.first})")
            val accessToken = body.str("access_token")
            val lifetime = body["expires_in"]?.jsonPrimitive?.intOrNull ?: 3600
            accessToken to lifetime
        }

        override suspend fun fetchSearch(query: String, limit: Int): List<LosslessTrack> {
            val url = "$API/search/tracks?query=${query.urlEncoded()}&limit=$limit&offset=0" +
                "&countryCode=US&locale=en_US&deviceType=BROWSER"
            val usedToken = accessToken()
            val (code, body) = http(url, headers = mapOf("Authorization" to "Bearer $usedToken"))
            if (code == 401) tokenCache.reject(usedToken)
            val items = body?.jsonObject?.get("items")?.jsonArray ?: throw ZarzException("Tidal search failed (HTTP $code)")
            return items.mapNotNull { element ->
                val track = element.jsonObject
                if (track["streamReady"]?.jsonPrimitive?.contentOrNull == "false") return@mapNotNull null
                val version = track.str("version")
                LosslessTrack(
                    id = track.str("id").ifBlank { return@mapNotNull null },
                    title = track.str("title") + if (version.isNotBlank()) " ($version)" else "",
                    artist = track["artists"]?.jsonArray?.joinToString(", ") { it.jsonObject.str("name") }
                        ?.ifBlank { null } ?: track["artist"]?.jsonObject?.str("name").orEmpty(),
                    album = track["album"]?.jsonObject?.str("title")?.ifBlank { null },
                    durationSec = track["duration"]?.jsonPrimitive?.intOrNull,
                    coverUrl = track["album"]?.jsonObject?.str("cover")?.takeIf { it.isNotBlank() }
                        ?.let { "https://resources.tidal.com/images/${it.replace('-', '/')}/640x640.jpg" },
                    explicit = track["explicit"]?.jsonPrimitive?.contentOrNull == "true",
                    isrc = track.str("isrc").ifBlank { null },
                )
            }
        }

        // LOSSLESS (16/44.1). The broker answers with a plain FLAC URL or, more
        // often now, a DASH manifest of FLAC segments, which is saved where
        // ExoPlayer can open it.
        override suspend fun stream(trackId: String, advertised: StreamFormat?): LosslessStream? {
            val startedAt = Instant.now()
            var ticketAt = startedAt
            val payload = session.post(
                "/dl/tid",
                buildJsonObject {
                    put("id", trackId)
                    put("quality", "LOSSLESS")
                },
            ) {
                mapOf("X-Zarz-Ticket" to ticket("tid", trackId)).also { ticketAt = Instant.now() }
            }
            slowBroker("Tidal", trackId, startedAt, ticketAt)
            val data = payload["data"] as? JsonObject ?: return null
            if (data.str("assetPresentation").equals("PREVIEW", ignoreCase = true)) return null
            val manifest = runCatching {
                String(Base64.getDecoder().decode(data.str("manifest").ifBlank { return null }), Charsets.UTF_8)
            }.getOrNull() ?: return null
            val format = StreamFormat(
                codec = "flac",
                sampleRateHz = data["sampleRate"]?.jsonPrimitive?.intOrNull,
                bitDepth = data["bitDepth"]?.jsonPrimitive?.intOrNull,
            )
            if (!manifest.trimStart().startsWith("{")) {
                // Only the track id names the file, and it must not carry a path.
                if (!trackId.all { it.isLetterOrDigit() }) return null
                val file = LosslessStore.manifestFile("tidal-$trackId.mpd", manifest) ?: run {
                    TrackLog.w(TAG, "Tidal: $trackId is a DASH manifest that could not be saved; skipping")
                    return null
                }
                return LosslessStream(
                    url = file,
                    format = tidalFormat(manifest, format.sampleRateHz, format.bitDepth),
                    transport = "dash",
                )
            }
            val bts = json.parseToJsonElement(manifest).jsonObject
            val url = bts["urls"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull ?: return null
            val mime = bts.str("mimeType").lowercase()
            return LosslessStream(
                url = url,
                format = if ("flac" in mime || mime.isBlank()) format else format.copy(codec = mime.substringAfter('/'), bitDepth = null),
            )
        }
    }

    data object Qobuz : LosslessProvider("qobuz", "Qobuz", "qobuz-web@1.2.21") {
        private const val WIDGET_APP_ID = "735532640"
        private const val APP_ID = "798273057"

        /**
         * The broker's signed Qobuz catalogue first, as qobuz-web does; Qobuz's
         * own public API, which answers this app id with nothing for most
         * queries, only when that fails — and never while the broker is actively
         * rate-limited, since streaming would Fail-Fast anyway.
         */
        override suspend fun fetchSearch(query: String, limit: Int): List<LosslessTrack> {
            val params = "query=${query.urlEncoded()}&limit=$limit&offset=0"
            val body = runCatchingCancellable { session.get("/qbz/track/search?$params&app_id=$APP_ID") }
                .onFailure { err ->
                    if (err is VerificationRequired) throw err
                    if ((err is ZarzException && err.rateLimited) || isRateLimited || session.isRefused()) throw err
                    TrackLog.w(TAG, "Qobuz: signed search failed: ${err.message}")
                }
                .getOrNull()
                ?: http("https://www.qobuz.com/api.json/0.2/track/search?$params", headers = mapOf("X-App-Id" to WIDGET_APP_ID)).second?.jsonObject
            val items = body?.get("tracks")?.jsonObject?.get("items")?.jsonArray
                ?: throw ZarzException("Qobuz search returned no track list")
            return items.mapNotNull { element ->
                val track = element.jsonObject
                if (track["streamable"]?.jsonPrimitive?.contentOrNull == "false") return@mapNotNull null
                val version = track.str("version")
                val album = track["album"] as? JsonObject
                val maxBitDepth = track["maximum_bit_depth"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
                val maxSampleRateHz = hertz(track.str("maximum_sampling_rate"))
                LosslessTrack(
                    id = track.str("id").ifBlank { return@mapNotNull null },
                    title = track.str("title") + if (version.isNotBlank()) " ($version)" else "",
                    artist = (track["performer"] as? JsonObject)?.str("name")?.ifBlank { null }
                        ?: (album?.get("artist") as? JsonObject)?.str("name").orEmpty(),
                    album = album?.str("title")?.ifBlank { null },
                    durationSec = track["duration"]?.jsonPrimitive?.intOrNull,
                    coverUrl = (album?.get("image") as? JsonObject)?.str("large")?.ifBlank { null },
                    explicit = track["parental_warning"]?.jsonPrimitive?.contentOrNull == "true",
                    maxBitDepth = maxBitDepth,
                    maxSampleRateHz = maxSampleRateHz,
                    isrc = track.str("isrc").ifBlank { null },
                )
            }
        }

        /** Qobuz states a rate in kHz in most places and in Hz in some. */
        private fun hertz(stated: String): Int? = stated.toDoubleOrNull()?.takeIf { it > 0.0 }?.let {
            if (it < 1000.0) kotlin.math.round(it * 1000.0).toInt() else it.toInt()
        }

        override suspend fun stream(trackId: String, advertised: StreamFormat?): LosslessStream? {
            val trackUrl = "https://open.qobuz.com/track/$trackId"
            val startedAt = Instant.now()
            var ticketAt = startedAt
            // The broker hashes the ticket on `url`, not the id — see qobuz-web's fetchProviderDownloadInfo.
            val payload = session.post(
                "/dl/qbz",
                buildJsonObject {
                    put("quality", "hi-res-max")
                    put("upload_to_r2", false)
                    put("id", trackId)
                    put("type", "track")
                    put("url", trackUrl)
                },
            ) {
                mapOf("X-Zarz-Ticket" to ticket("qbz", trackUrl)).also { ticketAt = Instant.now() }
            }
            slowBroker("Qobuz", trackId, startedAt, ticketAt)
            val nested = payload["data"] as? JsonObject
            val url = listOf(payload, nested).firstNotNullOfOrNull { obj ->
                obj?.let { o -> listOf("download_url", "url", "link").map { o.str(it) }.firstOrNull(String::isNotBlank) }
            } ?: return null
            fun said(name: String) = payload.str(name).ifBlank { nested?.str(name).orEmpty() }.trim()
            return LosslessStream(
                url = url,
                format = qobuzFormat(
                    label = said("quality_label"),
                    bitDepth = said("bit_depth").toIntOrNull()?.takeIf { it > 0 },
                    sampleRateHz = hertz(said("sampling_rate")),
                    advertised = advertised,
                ),
            )
        }
    }

    companion object {
        private const val TAG = "BitChord"
        private const val SLOW_BROKER_MS = 3_000L
        private val json = Json { ignoreUnknownKeys = true }
        private val FORM_OR_JSON = mapOf(
            "application/json" to "application/json".toMediaType(),
            "application/x-www-form-urlencoded" to "application/x-www-form-urlencoded".toMediaType(),
        )

        /**
         * Sent on catalogue API calls (`tidal.com`, `qobuz.com`). Matches Mornye's app
         * User-Agent (`Mornye/{version}`); set at build time from LOSSLESS_USER_AGENT,
         * defaulting to `Mornye/5.5.1`. Broker calls to `api.zarz.moe` send `Mornye/$appVersion`.
         */
        val userAgent: String get() = BuildConfig.LOSSLESS_USER_AGENT

        /** True while the shared `api.zarz.moe` broker cooldown is active. */
        val isRateLimited: Boolean get() = ZarzSession.sharedThrottle.isRateLimited

        /** Remaining milliseconds of the shared broker cooldown, or 0 when clear. */
        val rateLimitRemainingMs: Long get() = ZarzSession.sharedThrottle.remainingMs()

        val all: List<LosslessProvider> get() = listOf(Tidal, Qobuz)

        fun byId(id: String): LosslessProvider? = all.firstOrNull { it.id == id }

        /**
         * Proactively renews all currently verified lossless providers sequentially on foreground
         * return (subject to each session's 1-hour throttle).
         */
        suspend fun renewEarly() {
            all.forEach { provider ->
                if (provider.session.verified.value) {
                    provider.session.renewEarly()
                }
            }
        }

        /** Test seam for catalogue HTTP calls (`tidal.com`, `qobuz.com`). */
        @Volatile
        internal var httpForTest: (suspend (url: String, method: String, headers: Map<String, String>, body: String?) -> Pair<Int, String>)? = null

        /** Catalogue calls: the transport without the WebDAV credential, bounded as a whole. */
        private val client: OkHttpClient by lazy {
            Http.transportClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .callTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        private fun JsonObject.str(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

        /** Names a broker stream that took over [SLOW_BROKER_MS], split into its ticket and download calls. */
        private fun slowBroker(label: String, trackId: String, startedAt: Instant, ticketAt: Instant) {
            val now = Instant.now()
            val total = Duration.between(startedAt, now).toMillis()
            if (total < SLOW_BROKER_MS) return
            TrackLog.d(
                TAG,
                "  🐢 $label broker took ${total}ms for $trackId " +
                    "(ticket ${Duration.between(startedAt, ticketAt).toMillis()}ms, link ${Duration.between(ticketAt, now).toMillis()}ms)",
            )
        }

        private suspend fun http(
            url: String,
            method: String = "GET",
            headers: Map<String, String> = emptyMap(),
            body: String? = null,
            contentType: String? = null,
        ): Pair<Int, JsonElement?> = withContext(Dispatchers.IO) {
            val allHeaders = buildMap {
                put("Accept", "application/json")
                put("User-Agent", userAgent)
                putAll(headers)
            }
            if (method == "GET") coroutineContext[LosslessPriority]?.searchDispatch?.invoke(true)
            httpForTest?.let { override ->
                val (code, text) = override(url, method, allHeaders, body)
                val parsed = if (code in 200..299) runCatching { json.parseToJsonElement(text) }.getOrNull() else null
                return@withContext code to parsed
            }
            val request = Request.Builder().url(url).apply {
                allHeaders.forEach { (name, value) -> header(name, value) }
                method(method, body?.toRequestBody(contentType?.let(FORM_OR_JSON::get)))
            }.build()
            client.newCall(request).execute().use { response ->
                val text = response.body.string()
                response.code to if (response.isSuccessful) runCatching { json.parseToJsonElement(text) }.getOrNull() else null
            }
        }
    }
}

/**
 * What a Tidal DASH manifest holds, by its own `codecs`: asked for lossless,
 * Tidal still answers AAC for a track it has nothing better of. The bit depth
 * comes with the answer, not the manifest, and only means something for FLAC.
 */
internal fun tidalFormat(manifest: String, sampleRateHz: Int?, bitDepth: Int?): StreamFormat {
    val stated = CODECS.findAll(manifest).map { it.groupValues[1].lowercase() }.toList()
    val codec = when {
        stated.any { "flac" in it } -> "flac"
        stated.any { it.startsWith("mp4a") } -> "aac"
        stated.isEmpty() && FLAC_TYPE.containsMatchIn(manifest) -> "flac"
        else -> stated.firstOrNull()
    }
    return StreamFormat(codec, sampleRateHz = sampleRateHz, bitDepth = bitDepth.takeIf { codec == "flac" })
}

/** What a Qobuz format id promises: a depth, and the lowest and highest rate it is used for. */
private class QobuzTier(val bits: Int, val lowestHz: Int, val highestHz: Int)

private val QOBUZ_TIERS = mapOf(
    "6" to QobuzTier(16, 44_100, 48_000),
    "7" to QobuzTier(24, 44_100, 96_000),
    "27" to QobuzTier(24, 96_000, 192_000),
)

/**
 * What a Qobuz stream holds. The broker answers with the format id it served ([label]) and leaves
 * [bitDepth] and [sampleRateHz] out; stated, they win. The id is a range, so [advertised], the
 * best the catalogue has of the track, narrows it. Neither may raise the other: a CD copy of a
 * hi-res track is a CD copy, and an id above what the catalogue has makes nothing 24-bit. Where
 * they leave a choice the lower figure is claimed, and an id not known here claims nothing.
 */
internal fun qobuzFormat(label: String, bitDepth: Int?, sampleRateHz: Int?, advertised: StreamFormat?): StreamFormat {
    if (label == "5") return StreamFormat(codec = "mp3", kbps = 320, sampleRateHz = sampleRateHz)
    val tier = QOBUZ_TIERS[label] ?: return StreamFormat("flac", sampleRateHz = sampleRateHz, bitDepth = bitDepth)
    val mostBits = advertised?.bitDepth ?: tier.bits
    val mostHz = advertised?.sampleRateHz
    val bits = minOf(tier.bits, mostBits)
    val hz = when {
        mostHz != null && mostBits <= tier.bits && mostHz <= tier.highestHz -> mostHz
        bits < 24 -> 44_100
        mostHz == null -> tier.lowestHz
        // Cut down to fit, a master stays in its own family: 192 kHz to 96, 176.4 to 88.2.
        else -> generateSequence(mostHz) { it / 2 }.first { it <= tier.highestHz }
    }
    return StreamFormat(
        codec = "flac",
        sampleRateHz = sampleRateHz ?: hz.takeIf { bitDepth == null || bitDepth == bits },
        bitDepth = bitDepth ?: bits,
    )
}

private val FLAC_TYPE = Regex("""\bmimeType\s*=\s*["']audio/(x-)?flac["']""", RegexOption.IGNORE_CASE)
private val CODECS = Regex("""\bcodecs\s*=\s*["']([^"']+)["']""")
