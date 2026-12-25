package com.music.bitchord.data.sources.lossless

import android.os.Looper
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.encodeUtf8
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Where session records are kept. BitChordApplication points these at an
 * encrypted store at startup; until then nothing persists.
 */
object LosslessStore {
    @Volatile var read: (key: String) -> String? = { null }
    @Volatile var write: (key: String, value: String?) -> Unit = { _, _ -> }

    /**
     * Saves a DASH manifest the provider handed over as text and returns a URL
     * the player can open it from, or null when it can't be saved — the stream
     * is then passed over like any other unplayable one.
     */
    @Volatile var manifestFile: (name: String, mpd: String) -> String? = { _, _ -> null }
}

/** The broker wants its one-time browser check (a captcha) before it will answer. */
class VerificationRequired(val url: String = "") : Exception("Verification required")

class ZarzException(
    message: String,
    val rateLimited: Boolean = false,
    val retryAfterSeconds: Long? = null,
) : Exception(message)

/**
 * Coroutine context hint marking whether a lossless lookup is user-facing foreground work
 * (`foreground = true`) or speculative background/prefetch work (`foreground = false`).
 * Non-foreground callers Fail-Fast on long broker cooldowns even near the tail end.
 */
internal class LosslessPriority(
    val foreground: Boolean,
    val searchDispatch: ((Boolean) -> Unit)? = null,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LosslessPriority>
}

/**
 * Shared HTTP 429 cooldown tracker across Tidal and Qobuz for `api.zarz.moe` (both share the
 * same broker IP bucket). Short cooldowns (<= [SHORT_WAIT_CEILING_SECONDS]) are waited and
 * retried up to [MAX_RATE_LIMIT_RETRIES] times; longer cooldowns Fail-Fast immediately instead
 * of stalling playback for up to [MAX_RATE_LIMIT_DELAY_SECONDS].
 */
class BrokerThrottle(
    internal var clock: () -> Long = System::currentTimeMillis,
    internal var sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val lock = Any()
    private var blockedUntilMs: Long = 0L
    private var lastWindowLong: Boolean = false

    val isRateLimited: Boolean
        get() = remainingMs() > 0L

    fun remainingMs(nowMs: Long = clock()): Long = synchronized(lock) {
        val rem = blockedUntilMs - nowMs
        if (rem <= 0L) {
            lastWindowLong = false
            0L
        } else {
            rem
        }
    }

    fun isLongWindow(nowMs: Long = clock()): Boolean = synchronized(lock) {
        if (blockedUntilMs <= nowMs) {
            lastWindowLong = false
            false
        } else {
            lastWindowLong
        }
    }

    /** Records a broker cooldown of [delayMs] (clamped to [MAX_RATE_LIMIT_DELAY_SECONDS]). */
    fun recordRateLimit(delayMs: Long, nowMs: Long = clock()): Long {
        val clamped = delayMs.coerceIn(0L, MAX_RATE_LIMIT_DELAY_SECONDS * 1_000L)
        val until = nowMs + clamped
        synchronized(lock) {
            if (until > blockedUntilMs) blockedUntilMs = until
            if (clamped > SHORT_WAIT_CEILING_SECONDS * 1_000L) lastWindowLong = true
        }
        return clamped
    }

    /**
     * Checks the shared cooldown before issuing a broker call.
     * Throws a rate-limited [ZarzException] immediately on >10s cooldowns (or for background
     * callers during any remaining tail of a long cooldown).
     */
    suspend fun beforeRequest(foreground: Boolean = true) {
        val waitMs = synchronized(lock) {
            val now = clock()
            val rem = blockedUntilMs - now
            if (rem <= 0L) {
                lastWindowLong = false
                return
            }
            if (rem > SHORT_WAIT_CEILING_SECONDS * 1_000L || (!foreground && lastWindowLong)) {
                val secs = (rem + 999L) / 1_000L
                throw ZarzException(
                    "Broker rate-limited (retry after ${secs}s)",
                    rateLimited = true,
                    retryAfterSeconds = secs,
                )
            }
            rem
        }
        if (waitMs > 0L) sleeper(waitMs)
    }

    /**
     * Handles an HTTP 429 reply. Records the shared cooldown, then either sleeps and returns
     * `true` to retry (cooldown <= 10s, within [MAX_RATE_LIMIT_RETRIES], and allowed for
     * [foreground]) or returns `false` so the caller Fails-Fast immediately.
     */
    suspend fun onRateLimited(
        retryAfterMs: Long?,
        attempt: Int,
        foreground: Boolean = true,
    ): Boolean {
        val rawDelay = retryAfterMs ?: (RATE_LIMIT_BASE_MS * (1L shl attempt.coerceIn(0, 4)))
        val clamped = recordRateLimit(rawDelay)
        // Even a search abandoned on the wire must record the shared cooldown before leaving.
        coroutineContext[LosslessPriority]?.searchDispatch?.invoke(false)
        val longNow = clamped > SHORT_WAIT_CEILING_SECONDS * 1_000L || isLongWindow()
        if (clamped > SHORT_WAIT_CEILING_SECONDS * 1_000L) return false
        if (!foreground && longNow) return false
        if (attempt >= MAX_RATE_LIMIT_RETRIES) return false
        if (clamped > 0L) sleeper(clamped)
        return true
    }

    fun reset() = synchronized(lock) {
        blockedUntilMs = 0L
        lastWindowLong = false
    }

    companion object {
        const val SHORT_WAIT_CEILING_SECONDS = 10L
        const val MAX_RATE_LIMIT_DELAY_SECONDS = 900L
        const val RATE_LIMIT_BASE_MS = 1_200L
        const val MAX_RATE_LIMIT_RETRIES = 2
    }
}

/**
 * A signed session with the `api.zarz.moe` broker the SpotiFLAC / Mornye Tidal
 * and Qobuz extensions stream through (LGPL-3.0, github.com/mornyeapp/Mornye —
 * `signed_session/`). Ported from GripS (Laya), where it is multiplatform; here
 * it runs on [Http.transportClient], the transport that never carries the
 * WebDAV credential.
 *
 * The handshake: `/bootstrap` either hands back a session or a challenge URL;
 * the challenge is a captcha page that redirects to [CALLBACK] carrying a
 * `grant`, which `/session/exchange` trades for a session id and secret. Every
 * call after that is HMAC-signed with a key that rolls every [WINDOW_SECONDS].
 * The broker scopes a session to [appVersion], so each provider holds its own.
 */
class ZarzSession(
    val appVersion: String,
    internal val throttle: BrokerThrottle = sharedThrottle,
    private val refreshScope: CoroutineScope = defaultRefreshScope,
    internal var clock: () -> Long = System::currentTimeMillis,
    internal var sleeper: suspend (Long) -> Unit = { delay(it) },
    private val userAgent: () -> String = { "Mornye/$appVersion" },
    private val onForget: () -> Unit = {},
) {

    @Serializable
    private data class Record(
        @SerialName("install_id") val installId: String = randomHex(16),
        @SerialName("session_id") val sessionId: String = "",
        @SerialName("session_secret") val sessionSecret: String = "",
        @SerialName("expires_at") val expiresAt: String = "",
    ) {
        fun expiry(): Instant? = expiresAt.takeIf { it.isNotBlank() }?.let {
            try { Instant.parse(it) } catch (_: DateTimeParseException) { null }
        }
        fun held() = sessionId.isNotBlank() && sessionSecret.isNotBlank()
        fun usable(now: Instant) = held() && (expiry()?.let { now < it } ?: true)
        fun sameCredentials(other: Record): Boolean =
            sessionId == other.sessionId && sessionSecret == other.sessionSecret
        fun cleared() = copy(sessionId = "", sessionSecret = "", expiresAt = "")
    }

    internal data class TestReply(
        val code: Int,
        val text: String,
        val headers: Map<String, String> = emptyMap(),
    )

    private class Reply(
        val code: Int,
        val text: String,
        val headers: Map<String, String> = emptyMap(),
    ) {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    private sealed interface RefreshOutcome {
        data object Renewed : RefreshOutcome
        data object NotDue : RefreshOutcome
        data object Skipped : RefreshOutcome
        data object Forgotten : RefreshOutcome
        data object Rejected : RefreshOutcome
        data class Challenge(val url: String) : RefreshOutcome
        data class Transient(val cause: Throwable) : RefreshOutcome
    }

    private sealed interface RecoveryResult {
        data object Recovered : RecoveryResult
        data object Forgotten : RecoveryResult
        data object Rejected : RecoveryResult
        data class Challenge(val url: String) : RecoveryResult
        data class Transient(val cause: Throwable) : RecoveryResult
    }

    private val key = "zarz_session_" + appVersion.substringBefore('@')
    private val mutex = Mutex()
    private val stateLock = Any()
    private val persistLock = Any()
    private val refreshLock = Any()
    private var generation = 0L
    private var forgetGeneration = 0L
    private var lastEarlyRenewAttemptMs = Long.MIN_VALUE
    private var lastBootstrapFailureMs = Long.MIN_VALUE
    private var lastRefreshSuccessMs = Long.MIN_VALUE
    private var ambiguousBootstrapFailures = 0
    private var consecutiveRefusals = 0
    private var activeRefresh: Deferred<RefreshOutcome>? = null
    private var activeRegrant: Deferred<RecoveryResult>? = null
    @Volatile private var record: Record = LosslessStore.read(key)
        ?.let { runCatching { json.decodeFromString(Record.serializer(), it) }.getOrNull() }
        ?: Record()
    private val _verified = MutableStateFlow(record.held())
    private val _refusedUntilMs = MutableStateFlow<Long?>(null)

    /** Test seam: replaces HTTP transport in JVM unit tests without touching the network. */
    @Volatile
    internal var transportForTest: (suspend (method: String, url: String, body: String?, headers: Map<String, String>) -> Pair<Int, String>)? = null

    /** Test seam: replaces HTTP transport with response headers (e.g., `Retry-After`). */
    @Volatile
    internal var transportReplyForTest: (suspend (method: String, url: String, body: String?, headers: Map<String, String>) -> TestReply)? = null

    /** Test seam: invoked each time [parse] decodes a JSON reply. */
    @Volatile
    internal var parseObserverForTest: (() -> Unit)? = null

    /** Whether a usable session is held, for the Sources screen. */
    val verified: StateFlow<Boolean> get() = _verified

    /** Epoch ms until which opaque-403 refusals pause this provider in memory, or null. */
    val refusedUntilMs: StateFlow<Long?> get() = _refusedUntilMs

    /** True while this provider is in its in-memory opaque-403 refusal window; clears once elapsed. */
    fun isRefused(nowMs: Long = clock()): Boolean = synchronized(stateLock) { isRefusedLocked(nowMs) }

    private fun isRefusedLocked(nowMs: Long): Boolean {
        val until = _refusedUntilMs.value ?: return false
        if (nowMs >= until) { clearRefusalLocked(); return false }
        return true
    }

    private fun clearRefusalLocked() { consecutiveRefusals = 0; _refusedUntilMs.value = null }

    private fun recordOpaqueRefusal() = synchronized(stateLock) {
        val nowMs = clock()
        if (_refusedUntilMs.value?.let { nowMs >= it } == true) clearRefusalLocked()
        if (++consecutiveRefusals >= REFUSAL_THRESHOLD) _refusedUntilMs.value = nowMs + REFUSAL_COOLDOWN_MS
    }

    private val _expiresAt = MutableStateFlow(record.expiry()?.takeIf { record.usable(nowInstant()) }?.toEpochMilli())

    /**
     * When the session held ends, as the broker stated it (epoch ms), or null
     * when none is held or it states no end. Moves later when the session is
     * renewed, which happens by itself during its last hour of use.
     */
    val expiresAtMs: StateFlow<Long?> get() = _expiresAt

    private val _pastEnd = MutableStateFlow(record.held() && !record.usable(nowInstant()))

    /** True while a session is held in storage but its [Record.expiresAt] has already passed. */
    val pastEnd: StateFlow<Boolean> get() = _pastEnd

    private val _renewing = MutableStateFlow(false)

    /**
     * True only while a `/session/refresh` or silent `/bootstrap` request is on the wire, whoever asked for it
     * (alarm, reboot, the expiry watcher, or a track request), so background progress never misses a path.
     */
    val renewing: StateFlow<Boolean> get() = _renewing

    private val _expired = MutableStateFlow(false)

    /** The last session ran out or was revoked (not [forget]); cleared once verified again or switched by hand. */
    val expired: StateFlow<Boolean> get() = _expired

    private val _lost = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * Fires when a session the listener held is lost: past its end, or refused
     * by the broker. The app turns the source off and says so once. Not
     * replayed (an old loss must not be reported twice); a listener that starts
     * after one reads [expired] — see
     * [com.music.bitchord.data.sources.LosslessSource.lossesOf].
     */
    val lost: SharedFlow<Unit> get() = _lost

    private fun nowInstant(): Instant = Instant.ofEpochMilli(clock())

    /**
     * Tries to silently re-grant a session that has passed its end without waiting
     * for the next request. Respects refusal window and shared throttle; transient
     * failures keep the session intact for the next check.
     */
    suspend fun check(foreground: Boolean = false, allowWhileRefused: Boolean = false): Boolean {
        val now = nowInstant()
        val needsRegrant = synchronized(stateLock) {
            if (!record.held() || record.usable(now)) return@synchronized false
            _expiresAt.value = null
            _pastEnd.value = true
            true
        }
        if (!needsRegrant) return false
        return regrantPastEnd(foreground = foreground, allowWhileRefused = allowWhileRefused) is RecoveryResult.Recovered
    }

    /**
     * Renews a session in its last hour (no captcha), then [check]s it. Called
     * by the expiry watcher, so a session is extended even when nothing streams
     * through it; requests alone would leave an idle one to run out.
     */
    suspend fun renewOrCheck() {
        refresh(onlyIfDue = true, foreground = false)
        check(foreground = false, allowWhileRefused = false)
    }

    /**
     * Renews now, whatever time is left (an expiry reminder was tapped or fired): the
     * new end (epoch ms), or null when there was no session to renew or the
     * broker refused, which leaves verifying again by hand.
     */
    suspend fun renewNow(): Long? {
        val renewed = refresh(onlyIfDue = false, foreground = false, allowWhileRefused = true)
        val regranted = check(foreground = false, allowWhileRefused = true)
        return if (renewed || regranted) _expiresAt.value else null
    }

    /**
     * Proactively renews an active session (or silently re-grants a held past-end session)
     * on foreground return, throttled to at most once per [EARLY_RENEW_INTERVAL_MS] (1 hour)
     * per provider. Transient failures are swallowed and leave the existing session intact.
     */
    suspend fun renewEarly(): Boolean {
        val nowMs = clock()
        val now = Instant.ofEpochMilli(nowMs)
        val (shouldAttempt, pastEndNow) = synchronized(stateLock) {
            if (!record.held() || isRefusedLocked(nowMs)) return@synchronized false to false
            if (lastEarlyRenewAttemptMs != Long.MIN_VALUE && nowMs - lastEarlyRenewAttemptMs < EARLY_RENEW_INTERVAL_MS) {
                return@synchronized false to false
            }
            lastEarlyRenewAttemptMs = nowMs
            val isPastEnd = !record.usable(now)
            if (isPastEnd) {
                _expiresAt.value = null
                _pastEnd.value = true
            }
            true to isPastEnd
        }
        if (!shouldAttempt) return false
        return runCatchingCancellable {
            if (pastEndNow) {
                check(foreground = false, allowWhileRefused = false)
            } else {
                refresh(onlyIfDue = false, foreground = false)
            }
        }.onFailure {
            TrackLog.w(TAG, "$appVersion: early session renewal failed: ${it.message}")
        }.getOrDefault(false)
    }

    /** Must be called while holding [stateLock]. */
    private fun applyStateLocked(next: Record, clearExpiredIfValid: Boolean = true): Long {
        record = next
        val gen = ++generation
        val now = nowInstant()
        val held = next.held()
        val usable = next.usable(now)
        _verified.value = held
        _expiresAt.value = next.expiry()?.takeIf { usable }?.toEpochMilli()
        _pastEnd.value = held && !usable
        if (clearExpiredIfValid && usable) {
            _expired.value = false
            ambiguousBootstrapFailures = 0
            lastBootstrapFailureMs = Long.MIN_VALUE
            clearRefusalLocked()
        }
        return gen
    }

    /** Drops [stale] (if still the one held) and reports it lost. Must be called under [stateLock]. */
    private fun loseLocked(stale: Record): Pair<Record, Long>? {
        if (record != stale || stale.sessionId.isBlank()) return null
        clearRefusalLocked()
        ambiguousBootstrapFailures = 0
        lastBootstrapFailureMs = Long.MIN_VALUE
        val cleared = stale.cleared()
        val gen = applyStateLocked(cleared, clearExpiredIfValid = false)
        _expired.value = true
        _lost.tryEmit(Unit)
        return cleared to gen
    }

    private fun loseOffMain(stale: Record) {
        val toPersist = synchronized(stateLock) { loseLocked(stale) } ?: return
        persistOffMain(toPersist.first, toPersist.second)
    }

    private suspend fun loseSuspend(stale: Record) {
        val toPersist = synchronized(stateLock) { loseLocked(stale) } ?: return
        persistSuspend(toPersist.first, toPersist.second)
    }

    private fun writeRecord(next: Record, gen: Long) {
        val encoded = json.encodeToString(Record.serializer(), next)
        synchronized(persistLock) {
            val currentGen = synchronized(stateLock) { generation }
            if (gen != currentGen) return
            LosslessStore.write(key, encoded)
        }
    }

    private suspend fun persistSuspend(next: Record, gen: Long) {
        withContext(Dispatchers.IO) { writeRecord(next, gen) }
    }

    private fun persistOffMain(next: Record, gen: Long) {
        val isMainThread = runCatching { Looper.getMainLooper()?.thread === Thread.currentThread() }
            .getOrDefault(false)
        if (isMainThread) {
            persistScope.launch { writeRecord(next, gen) }
        } else {
            writeRecord(next, gen)
        }
    }

    /** Re-reads the store; the app calls this once [LosslessStore] is wired, in case it was read before. */
    fun reload() {
        val loaded = LosslessStore.read(key)
            ?.let { runCatching { json.decodeFromString(Record.serializer(), it) }.getOrNull() }
        val shouldRegrant = synchronized(stateLock) {
            val next = loaded ?: record
            applyStateLocked(next, clearExpiredIfValid = false)
            next.held() && !next.usable(nowInstant())
        }
        if (shouldRegrant) {
            refreshScope.launch { check(foreground = false, allowWhileRefused = false) }
        }
    }

    /** Drops the session by hand (the switch): no [lost] report, and no longer [expired]. */
    fun forget() {
        com.music.bitchord.playback.SourceLinkCache.clear()
        onForget()
        val (cleared, gen) = synchronized(stateLock) {
            _expired.value = false
            clearRefusalLocked()
            forgetGeneration++
            lastEarlyRenewAttemptMs = Long.MIN_VALUE
            lastBootstrapFailureMs = Long.MIN_VALUE
            lastRefreshSuccessMs = Long.MIN_VALUE
            ambiguousBootstrapFailures = 0
            val next = record.cleared()
            next to applyStateLocked(next, clearExpiredIfValid = false)
        }
        synchronized(refreshLock) {
            activeRegrant = null
        }
        persistOffMain(cleared, gen)
    }

    /**
     * The captcha page to show, or "" when the broker granted a session
     * outright. Bootstrap is unsigned; the `state` it carries is echoed back on
     * the callback and is not checked here — the grant is only ever read from a
     * page this app opened itself, inside its own WebView.
     */
    suspend fun verificationUrl(): String = mutex.withLock {
        val (snap, startForgetGen) = synchronized(stateLock) { record to forgetGeneration }
        val response = sendWithRateLimit(
            method = "GET",
            url = "$BASE/bootstrap?app_version=${appVersion.urlEncoded()}&install_id=${snap.installId}",
            body = null,
            headers = emptyMap(),
            foreground = true,
            label = "/bootstrap",
        )
        if (response.code !in 200..299) {
            val error = runCatching { parse(response) }.getOrNull()
            throw ZarzException(formatHttpError(response.code, "/bootstrap", error))
        }
        val body = parse(response)
        val session = body.str("session_id")
        if (session.isNotBlank() && body.str("session_secret").isNotBlank()) {
            val candidate = snap.copy(
                sessionId = session,
                sessionSecret = body.str("session_secret"),
                expiresAt = body.str("expires_at"),
            )
            if (!candidate.usable(nowInstant())) {
                throw ZarzException("Verification returned an already-expired session; check device clock")
            }
            val committed = synchronized(stateLock) {
                if (forgetGeneration != startForgetGen) return@synchronized null
                lastRefreshSuccessMs = clock()
                val next = record.copy(
                    sessionId = session,
                    sessionSecret = body.str("session_secret"),
                    expiresAt = body.str("expires_at"),
                )
                next to applyStateLocked(next)
            }
            committed?.let { persistSuspend(it.first, it.second) }
            return ""
        }
        body.challengeUrl().takeIf { it.isNotBlank() }
            ?: throw ZarzException("Verification service returned neither a session nor a challenge")
    }

    /** Trades the grant from the captcha callback for a session. */
    suspend fun completeGrant(grant: String) = mutex.withLock {
        val (snap, startForgetGen) = synchronized(stateLock) { record to forgetGeneration }
        val body = buildJsonObject {
            put("grant", grant)
            put("install_id", snap.installId)
            put("app_version", appVersion)
            put("platform", PLATFORM)
        }.toString()
        val response = sendWithRateLimit(
            method = "POST",
            url = "$BASE/session/exchange",
            body = body,
            headers = emptyMap(),
            foreground = true,
            label = "/session/exchange",
        )
        if (response.code !in 200..299) {
            val error = runCatching { parse(response) }.getOrNull()
            throw ZarzException(formatHttpError(response.code, "/session/exchange", error))
        }
        val fields = parse(response)
        if (fields.str("session_id").isBlank() || fields.str("session_secret").isBlank()) {
            throw ZarzException("Verification response held no session")
        }
        val candidate = snap.copy(
            sessionId = fields.str("session_id"),
            sessionSecret = fields.str("session_secret"),
            expiresAt = fields.str("expires_at"),
        )
        if (!candidate.usable(nowInstant())) {
            throw ZarzException("Verification returned an already-expired session; check device clock")
        }
        val committed = synchronized(stateLock) {
            if (forgetGeneration != startForgetGen) return@synchronized null
            lastRefreshSuccessMs = clock()
            val next = record.copy(
                sessionId = fields.str("session_id"),
                sessionSecret = fields.str("session_secret"),
                expiresAt = fields.str("expires_at"),
            )
            next to applyStateLocked(next)
        }
        if (committed != null) {
            persistSuspend(committed.first, committed.second)
            TrackLog.d(TAG, "$appVersion: verified")
        }
    }

    /**
     * A signed POST to [path] under [BASE]. Throws [VerificationRequired] when
     * the broker wants the captcha again — the session is dropped then, so the
     * Sources screen shows "Verify".
     */
    suspend fun post(
        path: String,
        body: JsonObject,
        headers: Map<String, String> = emptyMap(),
        foreground: Boolean? = null,
    ): JsonObject = call("POST", path, body.toString(), { headers }, resolveForeground(foreground))

    /**
     * A signed POST whose [headers] are built afresh on every attempt (including
     * retries after 401/428/429/503 or credential rotation) so one-use tickets
     * are never replayed.
     */
    suspend fun post(
        path: String,
        body: JsonObject,
        foreground: Boolean? = null,
        headers: suspend () -> Map<String, String>,
    ): JsonObject = call("POST", path, body.toString(), headers, resolveForeground(foreground))

    /** A signed GET; [path] may carry a query, which (as in Mornye) is not part of the signature. */
    suspend fun get(path: String, foreground: Boolean? = null): JsonObject =
        call("GET", path, null, { emptyMap() }, resolveForeground(foreground))

    private suspend fun resolveForeground(explicit: Boolean?): Boolean =
        explicit ?: coroutineContext[LosslessPriority]?.foreground ?: true

    private suspend fun sendWithRateLimit(
        method: String,
        url: String,
        body: String?,
        headers: Map<String, String>,
        foreground: Boolean,
        label: String,
    ): Reply {
        var rateLimitRetries = 0
        while (true) {
            throttle.beforeRequest(foreground)
            val response = send(method, url, body, headers)
            if (response.code != 429) return response
            val error = runCatching { parse(response) }.getOrNull()
            val retryAfterMs = parseRetryAfterMs(response.header("Retry-After"), error, clock())
            if (throttle.onRateLimited(retryAfterMs, rateLimitRetries, foreground)) {
                rateLimitRetries++
                continue
            }
            val secs = retryAfterMs?.let { (it + 999L) / 1_000L }
                ?: (throttle.remainingMs() + 999L) / 1_000L
            val retrySecs = secs.takeIf { it > 0L }
            throw ZarzException(
                formatHttpError(429, label, error, retrySecs),
                rateLimited = true,
                retryAfterSeconds = retrySecs,
            )
        }
    }

    private class RateLimitBudget(
        var attempts: Int = 0,
        var lastSignedRecord: Record? = null,
        var recoveredPastEnd: Boolean = false,
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<RateLimitBudget>
    }

    private suspend fun call(
        method: String,
        path: String,
        text: String?,
        headers: suspend () -> Map<String, String>,
        foreground: Boolean,
    ): JsonObject {
        val existingBudget = coroutineContext[RateLimitBudget]
        return if (existingBudget != null) {
            callWithBudget(method, path, text, headers, foreground, existingBudget)
        } else {
            val budget = RateLimitBudget()
            withContext(budget) {
                callWithBudget(method, path, text, headers, foreground, budget)
            }
        }
    }

    private suspend fun callWithBudget(
        method: String,
        path: String,
        text: String?,
        headers: suspend () -> Map<String, String>,
        foreground: Boolean,
        budget: RateLimitBudget,
    ): JsonObject {
        refresh(onlyIfDue = true, foreground = foreground)
        var providerRetries = 0
        var concurrentCredRetries = 0
        var ticketSessionRetries = 0
        var recoveredOnce = false
        val cleanPath = path.substringBefore('?')
        while (true) {
            val beforeHeaders = synchronized(stateLock) {
                if (record.held() && !record.usable(nowInstant())) {
                    _expiresAt.value = null
                    _pastEnd.value = true
                }
                record
            }
            if (!beforeHeaders.held()) {
                throw VerificationRequired()
            }
            if (isRefused()) {
                throw ZarzException("$appVersion: provider refused requests for $cleanPath")
            }
            if (!beforeHeaders.usable(nowInstant())) {
                if (recoveredOnce || budget.recoveredPastEnd) {
                    TrackLog.w(TAG, "$appVersion: session past its end after recovery (${beforeHeaders.expiresAt.ifBlank { "none held" }})")
                    mutex.withLock { loseSuspend(beforeHeaders) }
                    throw VerificationRequired()
                }
                ensureUsablePastEnd(foreground)
                recoveredOnce = true
                budget.recoveredPastEnd = true
                continue
            }
            throttle.beforeRequest(foreground)
            // Built per attempt outside [mutex] so a nested /tickets POST never
            // deadlocks, and any ticket failure surfaces without dropping a good
            // session. Ensure the ticket and outer signature belong to the same
            // session: if credentials rotate between minting and signing, re-mint
            // up to [MAX_TICKET_SESSION_RETRIES] times.
            budget.lastSignedRecord = null
            val attemptHeaders = headers()
            val mintedFor = budget.lastSignedRecord ?: beforeHeaders
            throttle.beforeRequest(foreground)
            val (current, startForgetGen) = synchronized(stateLock) { record to forgetGeneration }
            if (!current.held()) {
                throw VerificationRequired()
            }
            if (!current.usable(nowInstant())) {
                if (recoveredOnce || budget.recoveredPastEnd) {
                    TrackLog.w(TAG, "$appVersion: session past its end after recovery (${current.expiresAt.ifBlank { "none held" }})")
                    mutex.withLock { loseSuspend(current) }
                    throw VerificationRequired()
                }
                ensureUsablePastEnd(foreground)
                recoveredOnce = true
                budget.recoveredPastEnd = true
                continue
            }
            if (attemptHeaders.isNotEmpty() && !current.sameCredentials(mintedFor)) {
                if (ticketSessionRetries < MAX_TICKET_SESSION_RETRIES) {
                    ticketSessionRetries++
                    continue
                }
                throw ZarzException("Session credentials rotated while minting headers for $cleanPath")
            }
            val signed = signedHeaders(
                current, method, "/v2$cleanPath", text.orEmpty(),
                clock(), randomHex(12),
            )
            val response = send(method, BASE + path, text, signed + attemptHeaders)
            if (response.code in 200..299) {
                val parsed = parse(response)
                synchronized(stateLock) {
                    if (cleanPath == "/tickets") clearRefusalLocked()
                    else ambiguousBootstrapFailures = 0
                }
                budget.lastSignedRecord = current
                return parsed
            }
            if (response.code != 429) coroutineContext[LosslessPriority]?.searchDispatch?.invoke(false)
            val error = runCatching { parse(response) }.getOrNull()
            val safeCode = sanitizeErrorCode(error?.str("code").orEmpty())
            val safeOrigin = sanitizeErrorOrigin(error?.str("origin").orEmpty())
            val safeAction = sanitizeErrorAction(error?.str("action").orEmpty())
            val retryAfterMs = parseRetryAfterMs(response.header("Retry-After"), error, clock())

            when {
                response.code == 429 -> {
                    val attempt = budget.attempts
                    if (throttle.onRateLimited(retryAfterMs, attempt, foreground)) {
                        budget.attempts = attempt + 1
                    } else {
                        val secs = retryAfterMs?.let { (it + 999L) / 1_000L }
                            ?: (throttle.remainingMs() + 999L) / 1_000L
                        val retrySecs = secs.takeIf { it > 0L }
                        throw ZarzException(
                            formatHttpError(429, cleanPath, error, retrySecs),
                            rateLimited = true,
                            retryAfterSeconds = retrySecs,
                        )
                    }
                }
                canRetryProvider(response.code, safeCode, safeOrigin, error, retryAfterMs) && providerRetries < 2 -> {
                    providerRetries++
                    sleeper(retryAfterMs?.coerceAtLeast(0L) ?: PROVIDER_RETRY_MS)
                }
                rejectsSession(response.code, safeCode, safeOrigin) -> {
                    val challenge = error?.challengeUrl().orEmpty()
                    if (challenge.isNotBlank()) {
                        logSessionRefusal(cleanPath, response.code, safeCode, safeOrigin, safeAction, current)
                        mutex.withLock { loseSuspend(current) }
                        throw VerificationRequired(challenge)
                    }

                    // If another coroutine already rotated credentials while this call was in flight,
                    // re-sign and retry immediately without dropping or re-refreshing the session.
                    val latest = synchronized(stateLock) { record }
                    if (!latest.sameCredentials(current) && latest.usable(nowInstant()) && concurrentCredRetries < 2) {
                        concurrentCredRetries++
                        continue
                    }

                    // Confirmed rejected a second time after recovery -> drop session now.
                    if (recoveredOnce || budget.recoveredPastEnd) {
                        logSessionRefusal(cleanPath, response.code, safeCode, safeOrigin, safeAction, current)
                        mutex.withLock { loseSuspend(current) }
                        throw VerificationRequired()
                    }

                    // 1st rejection without challengeUrl: a 428 VERIFY_REQUIRED can arrive while
                    // /session/refresh still succeeds without clearing it, so go straight to silent
                    // /bootstrap; 401/403 try forced refresh first, then silent /bootstrap.
                    val recovery = if (response.code == 428) {
                        trySilentBootstrap(current, startForgetGen, foreground)
                    } else {
                        recoverRejectedSession(current, startForgetGen, foreground)
                    }
                    when (recovery) {
                        RecoveryResult.Recovered -> {
                            recoveredOnce = true
                            continue
                        }
                        RecoveryResult.Forgotten -> throw VerificationRequired()
                        is RecoveryResult.Challenge -> {
                            logSessionRefusal(cleanPath, response.code, safeCode, safeOrigin, safeAction, current)
                            mutex.withLock { loseSuspend(current) }
                            throw VerificationRequired(recovery.url)
                        }
                        is RecoveryResult.Transient -> {
                            TrackLog.w(
                                TAG,
                                "$appVersion: keeping session after transient recovery failure on $cleanPath: ${recovery.cause.message}",
                            )
                            throw recovery.cause
                        }
                        RecoveryResult.Rejected -> {
                            logSessionRefusal(cleanPath, response.code, safeCode, safeOrigin, safeAction, current)
                            mutex.withLock { loseSuspend(current) }
                            throw VerificationRequired()
                        }
                    }
                }
                else -> {
                    if (isOpaqueRefusal(cleanPath, response.code, safeCode, safeOrigin)) {
                        recordOpaqueRefusal()
                    }
                    throw ZarzException(formatHttpError(response.code, cleanPath, error))
                }
            }
        }
    }

    private fun logSessionRefusal(
        cleanPath: String,
        statusCode: Int,
        safeCode: String,
        safeOrigin: String,
        safeAction: String,
        current: Record,
    ) {
        val left = current.expiry()?.let { Duration.between(nowInstant(), it).toMinutes() }
        val details = buildList {
            if (safeCode.isNotEmpty()) add("code=$safeCode")
            if (safeOrigin.isNotEmpty()) add("origin=$safeOrigin")
            if (safeAction.isNotEmpty()) add("action=$safeAction")
        }.joinToString(", ")
        TrackLog.w(
            TAG,
            "$appVersion: broker refused the session on $cleanPath: HTTP $statusCode" +
                (if (details.isNotEmpty()) " [$details]" else "") +
                ", ${left ?: "?"} min were left",
        )
    }

    private suspend fun recoverRejectedSession(
        used: Record,
        startForgetGen: Long,
        foreground: Boolean,
    ): RecoveryResult {
        when (val refreshResult = runSingleFlightRefresh(onlyIfDue = false, foreground = foreground)) {
            RefreshOutcome.Renewed -> return RecoveryResult.Recovered
            RefreshOutcome.Forgotten -> return RecoveryResult.Forgotten
            is RefreshOutcome.Challenge -> return RecoveryResult.Challenge(refreshResult.url)
            is RefreshOutcome.Transient -> return RecoveryResult.Transient(refreshResult.cause)
            RefreshOutcome.Rejected, RefreshOutcome.Skipped, RefreshOutcome.NotDue -> {
                // Forced refresh did not recover (or was itself rejected without challenge):
                // attempt one silent /v2/bootstrap before giving up.
                return trySilentBootstrap(used, startForgetGen, foreground)
            }
        }
    }

    private suspend fun ensureUsablePastEnd(foreground: Boolean) {
        when (val result = regrantPastEnd(foreground = foreground, allowWhileRefused = false)) {
            RecoveryResult.Recovered -> return
            RecoveryResult.Forgotten -> throw VerificationRequired()
            is RecoveryResult.Challenge -> throw VerificationRequired(result.url)
            RecoveryResult.Rejected -> throw VerificationRequired()
            is RecoveryResult.Transient -> throw result.cause
        }
    }

    /**
     * Single-flight silent re-grant for a held session past its `expires_at`.
     * Runs inside detached [refreshScope] so caller cancellation never aborts an
     * in-flight grant/persist, while [forgetGeneration] ensures [forget] wins.
     */
    private suspend fun regrantPastEnd(
        foreground: Boolean,
        allowWhileRefused: Boolean = false,
    ): RecoveryResult {
        var startedHere = false
        val deferred: Deferred<RecoveryResult> = synchronized(refreshLock) {
            activeRegrant?.takeIf { !it.isCompleted }?.let { return@synchronized it }
            val nowMs = clock()
            val now = Instant.ofEpochMilli(nowMs)
            val (used, startForgetGen, earlyResult) = synchronized(stateLock) {
                if (!record.held()) return@synchronized Triple(record, forgetGeneration, RecoveryResult.Forgotten)
                if (record.usable(now)) return@synchronized Triple(record, forgetGeneration, RecoveryResult.Recovered)
                _expiresAt.value = null
                _pastEnd.value = true
                if (!allowWhileRefused && isRefusedLocked(nowMs)) {
                    return@synchronized Triple(
                        record,
                        forgetGeneration,
                        RecoveryResult.Transient(ZarzException("$appVersion: provider refused requests for /bootstrap")),
                    )
                }
                Triple(record, forgetGeneration, null)
            }
            if (earlyResult != null) return earlyResult
            val created = refreshScope.async(start = CoroutineStart.LAZY) {
                val res = trySilentBootstrap(
                    used = used,
                    startForgetGen = startForgetGen,
                    foreground = foreground,
                    forExpired = true,
                    allowWhileRefused = allowWhileRefused,
                )
                if (res is RecoveryResult.Challenge || res is RecoveryResult.Rejected) {
                    mutex.withLock {
                        val stillSameForget = synchronized(stateLock) { forgetGeneration == startForgetGen }
                        if (stillSameForget) loseSuspend(used)
                    }
                }
                res
            }
            activeRegrant = created
            created.invokeOnCompletion {
                synchronized(refreshLock) {
                    if (activeRegrant === created) activeRegrant = null
                }
            }
            startedHere = true
            created
        }
        if (startedHere) deferred.start()
        return deferred.await()
    }

    private suspend fun trySilentBootstrap(
        used: Record,
        startForgetGen: Long,
        foreground: Boolean,
        forExpired: Boolean = false,
        allowWhileRefused: Boolean = false,
    ): RecoveryResult = mutex.withLock {
        val nowMs = clock()
        val now = Instant.ofEpochMilli(nowMs)
        val snap = synchronized(stateLock) {
            if (forgetGeneration != startForgetGen) return@withLock RecoveryResult.Forgotten
            if (forExpired && record.usable(now)) return@withLock RecoveryResult.Recovered
            if (!forExpired && !record.sameCredentials(used) && record.usable(now)) {
                return@withLock RecoveryResult.Recovered
            }
            if (!allowWhileRefused && isRefusedLocked(nowMs)) {
                return@withLock RecoveryResult.Transient(
                    ZarzException("$appVersion: provider refused requests for /bootstrap"),
                )
            }
            if (lastBootstrapFailureMs != Long.MIN_VALUE && nowMs - lastBootstrapFailureMs < BOOTSTRAP_COOLDOWN_MS) {
                return@withLock RecoveryResult.Transient(
                    ZarzException("Silent bootstrap cooling down after recent transient failure"),
                )
            }
            record
        }

        val response = try {
            throttle.beforeRequest(foreground)
            _renewing.value = true
            send(
                "GET",
                "$BASE/bootstrap?app_version=${appVersion.urlEncoded()}&install_id=${snap.installId}",
                null,
                emptyMap(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ZarzException) {
            synchronized(stateLock) { lastBootstrapFailureMs = clock() }
            return@withLock RecoveryResult.Transient(e)
        } catch (e: IOException) {
            synchronized(stateLock) { lastBootstrapFailureMs = clock() }
            return@withLock RecoveryResult.Transient(e)
        } finally {
            _renewing.value = false
        }

        if (response.code == 429) {
            val error = runCatching { parse(response) }.getOrNull()
            val retryAfterMs = parseRetryAfterMs(response.header("Retry-After"), error, clock())
            val clamped = throttle.recordRateLimit(retryAfterMs ?: BrokerThrottle.RATE_LIMIT_BASE_MS)
            synchronized(stateLock) { lastBootstrapFailureMs = clock() }
            val retrySecs = ((clamped + 999L) / 1_000L).takeIf { it > 0L }
            return@withLock RecoveryResult.Transient(
                ZarzException(
                    formatHttpError(429, "/bootstrap", error, retrySecs),
                    rateLimited = true,
                    retryAfterSeconds = retrySecs,
                ),
            )
        }
        if (response.code == 408 || response.code == 425 || response.code in 500..599) {
            val error = runCatching { parse(response) }.getOrNull()
            synchronized(stateLock) { lastBootstrapFailureMs = clock() }
            return@withLock RecoveryResult.Transient(
                ZarzException(formatHttpError(response.code, "/bootstrap", error)),
            )
        }
        if (response.code !in 200..299) {
            val error = runCatching { parse(response) }.getOrNull()
            val challenge = error?.challengeUrl().orEmpty()
            if (challenge.isNotBlank()) return@withLock RecoveryResult.Challenge(challenge)
            val safeCode = sanitizeErrorCode(error?.str("code").orEmpty())
            val safeOrigin = sanitizeErrorOrigin(error?.str("origin").orEmpty())
            val safeAction = sanitizeErrorAction(error?.str("action").orEmpty())
            val rawAction = error?.str("action").orEmpty().trim().lowercase(Locale.US)
            if (isBootstrapSessionRejection(response.code, safeCode, safeOrigin, safeAction)) {
                return@withLock RecoveryResult.Rejected
            }
            val err = ZarzException(formatHttpError(response.code, "/bootstrap", error))
            if (error?.boolOrNull("retryable") == true || rawAction in RETRY_ACTIONS) {
                synchronized(stateLock) { lastBootstrapFailureMs = clock() }
                return@withLock RecoveryResult.Transient(err)
            }
            // JSON 4xx replies without a rejection code count toward the 3-strike threshold;
            // 3xx and HTML (captive portal / proxy / Cloudflare) never count as strikes.
            if (response.code in 400..499 && !isHtmlReply(response) && error != null) {
                return@withLock recordAmbiguousBootstrapFailure(err)
            }
            synchronized(stateLock) { lastBootstrapFailureMs = clock() }
            return@withLock RecoveryResult.Transient(err)
        }
        if (isHtmlReply(response)) {
            synchronized(stateLock) { lastBootstrapFailureMs = clock() }
            return@withLock RecoveryResult.Transient(ZarzException("Verification service returned HTML instead of JSON"))
        }

        val body = runCatching { parse(response) }.getOrNull() ?: run {
            return@withLock recordAmbiguousBootstrapFailure(ZarzException("Malformed /bootstrap response"))
        }
        val sessionId = body.str("session_id")
        val sessionSecret = body.str("session_secret")
        if (sessionId.isNotBlank() && sessionSecret.isNotBlank()) {
            val candidate = snap.copy(
                sessionId = sessionId,
                sessionSecret = sessionSecret,
                expiresAt = body.str("expires_at"),
            )
            if (!candidate.usable(nowInstant())) {
                return@withLock RecoveryResult.Rejected
            }
            val committed = synchronized(stateLock) {
                if (forgetGeneration != startForgetGen) return@synchronized null
                lastRefreshSuccessMs = clock()
                lastBootstrapFailureMs = Long.MIN_VALUE
                val next = record.copy(
                    sessionId = sessionId,
                    sessionSecret = sessionSecret,
                    expiresAt = body.str("expires_at"),
                )
                next to applyStateLocked(next)
            }
            if (committed == null) return@withLock RecoveryResult.Forgotten
            persistSuspend(committed.first, committed.second)
            TrackLog.d(TAG, "$appVersion: silently re-bootstrapped session")
            return@withLock RecoveryResult.Recovered
        }
        val challenge = body.challengeUrl()
        if (challenge.isNotBlank()) {
            RecoveryResult.Challenge(challenge)
        } else {
            recordAmbiguousBootstrapFailure(
                ZarzException("Verification service returned neither a session nor a challenge"),
            )
        }
    }

    private fun recordAmbiguousBootstrapFailure(error: ZarzException): RecoveryResult = synchronized(stateLock) {
        ambiguousBootstrapFailures++
        if (ambiguousBootstrapFailures >= MAX_AMBIGUOUS_BOOTSTRAP_FAILURES) {
            ambiguousBootstrapFailures = 0
            lastBootstrapFailureMs = Long.MIN_VALUE
            RecoveryResult.Rejected
        } else {
            lastBootstrapFailureMs = clock()
            RecoveryResult.Transient(error)
        }
    }

    private fun isHtmlReply(response: Reply): Boolean {
        val ct = response.header("Content-Type").orEmpty()
        if (ct.contains("text/html", ignoreCase = true) || ct.contains("application/xhtml+xml", ignoreCase = true)) {
            return true
        }
        return HTML_BODY_RE.containsMatchIn(response.text)
    }

    /** Must be called while holding [stateLock]. */
    private fun isDueRefreshLocked(snap: Record, now: Instant): Boolean {
        val expiry = snap.expiry() ?: return false
        if (Duration.between(now, expiry) > Duration.ofHours(1)) return false
        val nowMs = now.toEpochMilli()
        if (lastRefreshSuccessMs != Long.MIN_VALUE && nowMs >= lastRefreshSuccessMs &&
            nowMs - lastRefreshSuccessMs < MIN_DUE_REFRESH_INTERVAL_MS
        ) {
            return false
        }
        return true
    }

    /** Mornye refreshes within the last hour of a session's life; a failure leaves the old one in use. */
    private suspend fun refresh(onlyIfDue: Boolean, foreground: Boolean = false, allowWhileRefused: Boolean = false): Boolean =
        runSingleFlightRefresh(onlyIfDue = onlyIfDue, foreground = foreground, allowWhileRefused = allowWhileRefused) is RefreshOutcome.Renewed

    /**
     * Runs [performRefreshLocked] inside detached [refreshScope] with single-flight [activeRefresh],
     * so caller cancellation (e.g., skipping a track) never cancels an in-flight token rotation
     * and encrypted persistence, while [generation]/[forgetGeneration] still guard against [forget].
     */
    private suspend fun runSingleFlightRefresh(onlyIfDue: Boolean, foreground: Boolean, allowWhileRefused: Boolean = false): RefreshOutcome {
        val now = nowInstant()
        var startedHere = false
        val deferred: Deferred<RefreshOutcome> = synchronized(refreshLock) {
            activeRefresh?.takeIf { !it.isCompleted }?.let { return@synchronized it }
            val (snap, due, refused) = synchronized(stateLock) {
                Triple(record, !onlyIfDue || isDueRefreshLocked(record, now), isRefusedLocked(now.toEpochMilli()))
            }
            if (!snap.usable(now) || (!allowWhileRefused && refused)) return RefreshOutcome.Skipped
            if (!due) return RefreshOutcome.NotDue
            val created = refreshScope.async(start = CoroutineStart.LAZY) {
                performRefreshLocked(onlyIfDue = onlyIfDue, foreground = foreground, allowWhileRefused = allowWhileRefused)
            }
            activeRefresh = created
            created.invokeOnCompletion {
                synchronized(refreshLock) {
                    if (activeRefresh === created) activeRefresh = null
                }
            }
            startedHere = true
            created
        }
        if (startedHere) deferred.start()
        return deferred.await()
    }

    private suspend fun performRefreshLocked(onlyIfDue: Boolean, foreground: Boolean, allowWhileRefused: Boolean = false): RefreshOutcome = mutex.withLock {
        val now = nowInstant()
        val nowMs = now.toEpochMilli()
        lateinit var currentSnap: Record
        var gen = 0L
        var forgetGen = 0L
        var due = false
        var refused = false
        synchronized(stateLock) {
            currentSnap = record
            gen = generation
            forgetGen = forgetGeneration
            due = !onlyIfDue || isDueRefreshLocked(record, now)
            refused = isRefusedLocked(nowMs)
            if (!onlyIfDue && currentSnap.usable(now) && (allowWhileRefused || !refused)) lastEarlyRenewAttemptMs = nowMs
        }
        if (!currentSnap.usable(now) || (!allowWhileRefused && refused)) return@withLock RefreshOutcome.Skipped
        if (!due) return@withLock RefreshOutcome.NotDue
        val text = buildJsonObject { put("install_id", currentSnap.installId) }.toString()
        try {
            throttle.beforeRequest(foreground)
            val signed = signedHeaders(currentSnap, "POST", "/v2/session/refresh", text, now.toEpochMilli(), randomHex(12))
            // Ends before the new end is published and saved, so progress can't come back after the completion notice.
            val response = try {
                _renewing.value = true
                send("POST", "$BASE/session/refresh", text, signed)
            } finally {
                _renewing.value = false
            }
            if (response.code in 200..299) {
                val fields = parse(response)
                val candidate = currentSnap.copy(
                    sessionId = fields.str("session_id").ifBlank { currentSnap.sessionId },
                    sessionSecret = fields.str("session_secret").ifBlank { currentSnap.sessionSecret },
                    expiresAt = fields.str("expires_at").ifBlank { currentSnap.expiresAt },
                )
                if (!candidate.usable(nowInstant())) {
                    return@withLock RefreshOutcome.Transient(
                        ZarzException("Session refresh returned an already-expired session; check device clock"),
                    )
                }
                val committed = synchronized(stateLock) {
                    if (forgetGeneration != forgetGen) return@synchronized RefreshCommit.Forgotten
                    if (generation != gen) return@synchronized RefreshCommit.Stale
                    lastRefreshSuccessMs = clock()
                    RefreshCommit.Committed(candidate, applyStateLocked(candidate))
                }
                return@withLock when (committed) {
                    RefreshCommit.Forgotten -> RefreshOutcome.Forgotten
                    RefreshCommit.Stale -> RefreshOutcome.Skipped
                    is RefreshCommit.Committed -> {
                        persistSuspend(committed.record, committed.gen)
                        TrackLog.d(TAG, "$appVersion: session renewed until ${committed.record.expiresAt}")
                        RefreshOutcome.Renewed
                    }
                }
            }

            val error = runCatching { parse(response) }.getOrNull()
            when {
                response.code == 429 -> {
                    val retryAfterMs = parseRetryAfterMs(response.header("Retry-After"), error, clock())
                    val clamped = throttle.recordRateLimit(retryAfterMs ?: BrokerThrottle.RATE_LIMIT_BASE_MS)
                    val retrySecs = ((clamped + 999L) / 1_000L).takeIf { it > 0L }
                    TrackLog.w(
                        TAG,
                        "$appVersion: session refresh rate-limited (${formatHttpError(429, "/session/refresh", error, retrySecs)})",
                    )
                    RefreshOutcome.Transient(
                        ZarzException(
                            formatHttpError(429, "/session/refresh", error, retrySecs),
                            rateLimited = true,
                            retryAfterSeconds = retrySecs,
                        ),
                    )
                }
                response.code in 500..599 -> {
                    TrackLog.w(TAG, "$appVersion: session refresh transient HTTP ${response.code}")
                    RefreshOutcome.Transient(ZarzException(formatHttpError(response.code, "/session/refresh", error)))
                }
                else -> {
                    val challenge = error?.challengeUrl().orEmpty()
                    TrackLog.w(TAG, "$appVersion: session refresh returned HTTP ${response.code}")
                    if (challenge.isNotBlank()) {
                        RefreshOutcome.Challenge(challenge)
                    } else {
                        val safeCode = sanitizeErrorCode(error?.str("code").orEmpty())
                        val safeOrigin = sanitizeErrorOrigin(error?.str("origin").orEmpty())
                        if (isOpaqueRefusal("/session/refresh", response.code, safeCode, safeOrigin)) {
                            recordOpaqueRefusal()
                        }
                        RefreshOutcome.Rejected
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ZarzException) {
            TrackLog.w(TAG, "$appVersion: session refresh failed: ${e.message}")
            RefreshOutcome.Transient(e)
        } catch (e: IOException) {
            TrackLog.w(TAG, "$appVersion: session refresh network error: ${e.message}")
            RefreshOutcome.Transient(e)
        } catch (e: Exception) {
            TrackLog.w(TAG, "$appVersion: session refresh failed: ${e.message}")
            RefreshOutcome.Transient(ZarzException("Session refresh failed"))
        }
    }

    private sealed interface RefreshCommit {
        data object Forgotten : RefreshCommit
        data object Stale : RefreshCommit
        data class Committed(val record: Record, val gen: Long) : RefreshCommit
    }

    private suspend fun send(method: String, url: String, body: String?, headers: Map<String, String>): Reply =
        withContext(Dispatchers.IO) {
            val allHeaders = buildMap {
                put("Accept", "application/json")
                put("User-Agent", userAgent())
                putAll(headers)
            }
            if (method == "GET") coroutineContext[LosslessPriority]?.searchDispatch?.invoke(true)
            transportReplyForTest?.let { override ->
                val reply = override(method, url, body, allHeaders)
                return@withContext Reply(reply.code, reply.text, reply.headers)
            }
            transportForTest?.let { override ->
                val (code, replyText) = override(method, url, body, allHeaders)
                return@withContext Reply(code, replyText)
            }
            val request = Request.Builder().url(url).apply {
                allHeaders.forEach { (name, value) -> header(name, value) }
                method(method, body?.toRequestBody(JSON_TYPE))
            }.build()
            client.newCall(request).execute().use { resp ->
                val respHeaders = buildMap {
                    resp.headers("Retry-After").firstOrNull()?.let { put("Retry-After", it) }
                    resp.headers("Content-Type").firstOrNull()?.let { put("Content-Type", it) }
                }
                Reply(resp.code, resp.body.string(), respHeaders)
            }
        }

    private fun parse(response: Reply): JsonObject {
        parseObserverForTest?.invoke()
        return json.parseToJsonElement(response.text).jsonObject
    }

    private fun JsonObject.str(name: String): String =
        this[name]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()

    private fun JsonObject.boolOrNull(name: String): Boolean? =
        this[name]?.let { runCatching { it.jsonPrimitive.contentOrNull?.lowercase()?.toBooleanStrictOrNull() }.getOrNull() }

    private fun JsonObject.challengeUrl(): String =
        str("challenge_url").ifBlank { str("auth_url") }.ifBlank {
            str("challenge_id").takeIf { it.isNotBlank() }?.let {
                "$BASE/challenge?id=${it.urlEncoded()}&cb=${"$CALLBACK?cb_version=v2grant".urlEncoded()}"
            }.orEmpty()
        }

    private fun formatHttpError(statusCode: Int, cleanPath: String, error: JsonObject?, retryAfterSeconds: Long? = null): String {
        val code = sanitizeErrorCode(error?.str("code").orEmpty())
        val origin = sanitizeErrorOrigin(error?.str("origin").orEmpty())
        val action = sanitizeErrorAction(error?.str("action").orEmpty())
        val parts = buildList {
            if (code.isNotEmpty()) add("code=$code")
            if (origin.isNotEmpty()) add("origin=$origin")
            if (action.isNotEmpty()) add("action=$action")
            if (statusCode == 429 && retryAfterSeconds != null && retryAfterSeconds > 0L) add("retryAfter=${retryAfterSeconds}s")
        }
        return "HTTP $statusCode for $cleanPath" + if (parts.isNotEmpty()) " [${parts.joinToString(", ")}]" else ""
    }

    private fun signedHeaders(record: Record, method: String, path: String, body: String, nowMs: Long, nonce: String): Map<String, String> =
        signedHeaders(record.sessionId, record.sessionSecret, appVersion, method, path, body, nowMs, nonce)

    companion object {
        const val BASE = "https://api.zarz.moe/v2"

        /** Where the captcha page sends its grant. Never opened by the OS: the WebView catches it. */
        const val CALLBACK = "mornye://session-grant"
        internal const val UNRECOGNIZED = "<unrecognized>"
        internal const val EARLY_RENEW_INTERVAL_MS = 60L * 60_000L
        /** Floor between automatic `onlyIfDue` refreshes so <=1h sessions cannot loop every 5m or per request. */
        internal const val MIN_DUE_REFRESH_INTERVAL_MS = 15L * 60_000L
        internal const val BOOTSTRAP_COOLDOWN_MS = 2_000L
        internal const val MAX_AMBIGUOUS_BOOTSTRAP_FAILURES = 3
        internal const val REFUSAL_THRESHOLD = 2
        internal const val REFUSAL_COOLDOWN_MS = 30L * 60_000L
        private val RETRY_ACTIONS = setOf("retry", "wait", "retry_later", "backoff", "cooldown")
        private val HTML_BODY_RE = Regex("^\\s*<(?:!doctype\\s+html|html\\b|head\\b|body\\b)", RegexOption.IGNORE_CASE)
        internal const val MAX_PROVIDER_RETRY_SECONDS = 3L
        internal const val MAX_TICKET_SESSION_RETRIES = 2
        private const val SCHEME = "ZARZ-HMAC-V1"
        private const val PREFIX = "X-Zarz-"
        private const val PLATFORM = "extension"
        private const val WINDOW_SECONDS = 300L
        private const val CALL_TIMEOUT_SECONDS = 30L
        private const val PROVIDER_RETRY_MS = 1_500L
        private const val TAG = "BitChord"
        private val JSON_TYPE = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val random = SecureRandom()
        private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val defaultRefreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Shared broker rate-limit throttle across Tidal and Qobuz (`api.zarz.moe`). */
        val sharedThrottle = BrokerThrottle()

        private val KNOWN_ERROR_CODES = setOf(
            "SESSION_INVALID",
            "REQUEST_AUTH_INVALID",
            "VERIFY_REQUIRED",
            "PROVIDER_UNAVAILABLE",
            "RATE_LIMITED",
            "TOO_MANY_REQUESTS",
            "V2_BUSY",
            "INVALID_TICKET",
            "TICKET_EXPIRED",
            "NOT_FOUND",
            "BAD_REQUEST",
            "FORBIDDEN",
            "INTERNAL_ERROR",
            "UPSTREAM_ERROR",
            "CHALLENGE_REQUIRED",
            "CHALLENGE_EXPIRED",
            "GRANT_INVALID",
        )
        private val KNOWN_ERROR_ORIGINS = setOf("gateway", "provider", "broker", "client", "upstream")
        private val KNOWN_ERROR_ACTIONS = setOf("retry", "reverify", "refresh", "bootstrap", "abort", "wait")

        private val RFC_850_FORMATTERS: List<DateTimeFormatter> = listOf(
            DateTimeFormatter.ofPattern("EEEE, dd-MMM-yy HH:mm:ss z", Locale.US),
            DateTimeFormatter.ofPattern("EEE, dd-MMM-yy HH:mm:ss z", Locale.US),
            DateTimeFormatter.ofPattern("EEEE, dd-MMM-yyyy HH:mm:ss z", Locale.US),
        )
        private val ASCTIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss yyyy", Locale.US).withZone(ZoneOffset.UTC)

        /** The broker's own calls: no redirects to follow, and a ceiling on the whole call. */
        private val client: OkHttpClient by lazy {
            Http.transportClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
        }

        internal fun sanitizeErrorCode(raw: String): String {
            val normalized = raw.trim().uppercase(Locale.US)
            return when {
                normalized.isEmpty() -> ""
                normalized in KNOWN_ERROR_CODES -> normalized
                else -> UNRECOGNIZED
            }
        }

        internal fun sanitizeErrorOrigin(raw: String): String {
            val normalized = raw.trim().lowercase(Locale.US)
            return when {
                normalized.isEmpty() -> ""
                normalized in KNOWN_ERROR_ORIGINS -> normalized
                else -> UNRECOGNIZED
            }
        }

        internal fun sanitizeErrorAction(raw: String): String {
            val normalized = raw.trim().lowercase(Locale.US)
            return when {
                normalized.isEmpty() -> ""
                normalized in KNOWN_ERROR_ACTIONS -> normalized
                else -> UNRECOGNIZED
            }
        }

        private val BOOTSTRAP_REJECTION_CODES = setOf(
            "SESSION_INVALID",
            "REQUEST_AUTH_INVALID",
            "VERIFY_REQUIRED",
            "CHALLENGE_REQUIRED",
            "CHALLENGE_EXPIRED",
            "GRANT_INVALID",
        )

        internal fun rejectsSession(statusCode: Int, safeCode: String, safeOrigin: String): Boolean {
            if (safeOrigin.isNotEmpty() && safeOrigin != "gateway") return false
            return (statusCode == 401 && safeCode == "SESSION_INVALID") ||
                (statusCode == 403 && safeCode == "REQUEST_AUTH_INVALID") ||
                (statusCode == 428 && safeCode == "VERIFY_REQUIRED")
        }

        internal fun isOpaqueRefusal(cleanPath: String, statusCode: Int, safeCode: String, safeOrigin: String): Boolean =
            statusCode == 403 && (cleanPath == "/session/refresh" || cleanPath == "/tickets") && !rejectsSession(statusCode, safeCode, safeOrigin)

        /**
         * Whether a non-2xx `/bootstrap` reply without a challenge URL is an explicit broker
         * session rejection rather than an intermediary error (proxy/Cloudflare 403 HTML,
         * 3xx captive portal, stray 404).
         */
        internal fun isBootstrapSessionRejection(
            statusCode: Int,
            safeCode: String,
            safeOrigin: String,
            safeAction: String = "",
        ): Boolean {
            if (statusCode !in 400..499) return false
            if (safeOrigin.isNotEmpty() && safeOrigin != "gateway" && safeOrigin != "broker") return false
            if (rejectsSession(statusCode, safeCode, if (safeOrigin == "broker") "" else safeOrigin)) return true
            if (safeCode in BOOTSTRAP_REJECTION_CODES) return true
            return safeAction == "reverify" && (safeOrigin == "gateway" || safeOrigin == "broker")
        }

        internal fun canRetryProvider(
            statusCode: Int,
            safeCode: String,
            safeOrigin: String,
            error: JsonObject?,
            retryAfterMs: Long?,
        ): Boolean {
            if (statusCode != 503 || safeOrigin != "provider" || safeCode != "PROVIDER_UNAVAILABLE") return false
            val retryable = error?.get("retryable")
                ?.let { runCatching { it.jsonPrimitive.contentOrNull?.lowercase(Locale.US)?.toBooleanStrictOrNull() }.getOrNull() }
            if (retryable == false) return false
            val retryMode = error?.get("retry_mode")
                ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                ?.trim()
                ?.lowercase(Locale.US)
                .orEmpty()
            if (retryMode.isNotEmpty() && retryMode != "same_operation") return false
            if (retryAfterMs != null && retryAfterMs > MAX_PROVIDER_RETRY_SECONDS * 1_000L) return false
            return true
        }

        /**
         * Parses HTTP `Retry-After` (integer seconds, IMF-fixdate, RFC 850, or asctime) and
         * JSON `retry_after_seconds` / `retry_after`, capped at [BrokerThrottle.MAX_RATE_LIMIT_DELAY_SECONDS].
         */
        internal fun parseRetryAfterMs(
            headerValue: String?,
            body: JsonObject?,
            nowMs: Long = System.currentTimeMillis(),
        ): Long? {
            val maxMs = BrokerThrottle.MAX_RATE_LIMIT_DELAY_SECONDS * 1_000L
            parseRetryAfterValue(headerValue, nowMs)?.let { return it.coerceIn(0L, maxMs) }
            val bodyRaw = body?.get("retry_after_seconds")
                ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                ?.takeIf { it.isNotBlank() }
                ?: body?.get("retry_after")
                    ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                    ?.takeIf { it.isNotBlank() }
            return parseRetryAfterValue(bodyRaw, nowMs)?.coerceIn(0L, maxMs)
        }

        private fun parseRetryAfterValue(raw: String?, nowMs: Long): Long? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            trimmed.toLongOrNull()?.let { seconds ->
                return seconds.coerceIn(0L, BrokerThrottle.MAX_RATE_LIMIT_DELAY_SECONDS) * 1_000L
            }
            trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { seconds ->
                val clamped = seconds.coerceIn(0.0, BrokerThrottle.MAX_RATE_LIMIT_DELAY_SECONDS.toDouble())
                return (clamped * 1_000.0).toLong()
            }
            val parsedInstant = parseHttpDate(trimmed, nowMs) ?: return null
            return (parsedInstant.toEpochMilli() - nowMs).coerceAtLeast(0L)
        }

        private fun parseHttpDate(value: String, nowMs: Long): Instant? {
            // 1. IMF-fixdate / RFC 1123: "Sun, 06 Nov 1994 08:49:37 GMT"
            runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }
                .getOrNull()?.let { return it }

            // 2. RFC 850 (obsolete): "Sunday, 06-Nov-94 08:49:37 GMT"
            val nowYear = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).year
            for (formatter in RFC_850_FORMATTERS) {
                val zdt = runCatching { ZonedDateTime.parse(value, formatter) }.getOrNull() ?: continue
                // RFC 7231 §7.1.1.1: 2-digit year more than 50 years in the future refers to previous century.
                val adjusted = if (zdt.year - nowYear > 50) zdt.minusYears(100) else zdt
                return adjusted.toInstant()
            }

            // 3. ANSI C asctime(): "Sun Nov  6 08:49:37 1994"
            val normalizedSpaces = value.replace(Regex("\\s+"), " ")
            return runCatching { ZonedDateTime.parse(normalizedSpaces, ASCTIME_FORMATTER).toInstant() }.getOrNull()
        }

        /** The `grant` on a captcha callback, or null when [url] is not one. */
        fun grantFrom(url: String): String? {
            if (!url.startsWith(CALLBACK)) return null
            return url.substringAfter('?', "").split('&')
                .firstOrNull { it.startsWith("grant=") }
                ?.removePrefix("grant=")
                ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
                ?.takeIf { it.isNotBlank() }
        }

        /** Hex SHA-256, as the broker hashes ticket resources and bodies. */
        fun sha256Hex(text: String): String = text.encodeUtf8().sha256().hex()

        /** Ported from Mornye's `protocol::signed_headers`; pure so it can be checked against fixed inputs. */
        fun signedHeaders(
            sessionId: String,
            sessionSecret: String,
            appVersion: String,
            method: String,
            path: String,
            body: String,
            nowMs: Long,
            nonce: String,
        ): Map<String, String> {
            val iso = Instant.ofEpochMilli(nowMs).toString()
            val timestamp = iso.substringBefore('.').removeSuffix("Z") + "." + (nowMs % 1000).toString().padStart(3, '0') + "Z"
            val hash = sha256Hex(body)
            val window = (nowMs / 1000) / WINDOW_SECONDS
            val rolling = hmac(sessionSecret, "$window:$sessionId")
            val signing = listOf(SCHEME, method, path, "", hash, timestamp, nonce, sessionId, appVersion, PLATFORM).joinToString("\n")
            return mapOf(
                "Session" to sessionId,
                "Timestamp" to timestamp,
                "Nonce" to nonce,
                "Body-SHA256" to hash,
                "Signature" to hmac(rolling, signing),
                "App-Version" to appVersion,
                "Platform" to PLATFORM,
            ).mapKeys { PREFIX + it.key }
        }

        private fun hmac(key: String, message: String): String =
            message.encodeUtf8().hmacSha256(key.encodeUtf8()).base64Url().trimEnd('=')

        private fun randomHex(bytes: Int): String =
            ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        internal fun String.urlEncoded(): String = URLEncoder.encode(this, "UTF-8").replace("+", "%20")
    }
}
