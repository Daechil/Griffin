package com.music.bitchord.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.music.bitchord.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * Throttles frequent transfer progress updates so StateFlow collectors aren't
 * flooded on every 64 KB buffer read while still emitting immediately on
 * completion or meaningful progress steps.
 */
internal class ProgressThrottle(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
    private val minDelta: Float = DEFAULT_MIN_DELTA,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var lastEmitMs = Long.MIN_VALUE
    private var lastFraction = -1f

    fun shouldEmit(fraction: Float, force: Boolean = false): Boolean {
        val clamped = fraction.coerceIn(0f, 1f)
        val now = nowMs()
        val completed = force || (clamped >= 1f && lastFraction < 1f)
        val elapsedEnough = lastEmitMs == Long.MIN_VALUE || (now - lastEmitMs) >= minIntervalMs
        val changedEnough = lastFraction < 0f || abs(clamped - lastFraction) >= minDelta
        if (completed || elapsedEnough || changedEnough) {
            lastEmitMs = now
            lastFraction = clamped
            return true
        }
        return false
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS = 100L
        const val DEFAULT_MIN_DELTA = 0.01f
    }
}

/**
 * BitChord ships as a sideloaded APK off GitHub Releases rather than through
 * a store, so there's nothing to push an update notice on its own — this
 * polls the repo's "latest release" once per launch and compares its tag
 * against the running build.
 *
 * The update itself is also handled here: the release's `.apk` asset is
 * downloaded into the app's cache and handed to the system package installer,
 * so the whole round trip stays inside the app instead of bouncing out to a
 * browser.
 */
object AppUpdateChecker {

    data class UpdateInfo(
        val version: String,
        val releaseUrl: String,
        val apkUrl: String?,
        /** SHA-256 GitHub published for the asset, without the `sha256:` prefix. */
        val apkSha256: String? = null,
        val apkSize: Long? = null,
        /** The release's own Markdown body, shown as this update's "what's new". */
        val notes: String?,
    )

    internal data class UpdateAsset(
        val name: String,
        val url: String,
        val sha256: String?,
        val size: Long?,
    )

    private const val CACHE_SUBDIR = "updates"

    // Upstream's releases, or — for this fork's numbered builds — the fork's
    // own, whose APKs install over this package. See app/build.gradle.kts.
    private val LATEST_RELEASE_URL =
        "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest"

    // With "Get beta versions" on: the newest releases, pre-releases among them —
    // "latest" never points at a pre-release.
    private val RECENT_RELEASES_URL =
        "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=$RECENT_RELEASES"
    private const val RECENT_RELEASES = 15

    private val json = Json { ignoreUnknownKeys = true }

    private val _available = MutableStateFlow<UpdateInfo?>(null)
    val available = _available.asStateFlow()

    /** Where this update's APK download currently stands, for the dialog's progress row. */
    sealed interface DownloadState {
        data object Idle : DownloadState
        data class Downloading(val fraction: Float) : DownloadState
        data class Ready(val file: File) : DownloadState
        data class Failed(val message: String) : DownloadState
    }

    private val _download = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val download = _download.asStateFlow()

    /** Set from the UI thread when the user cancels; polled between network reads. */
    @Volatile
    private var downloadCancelled = false

    /** In-flight APK download call so [cancelDownload] aborts blocked socket reads immediately. */
    @Volatile
    private var activeDownloadCall: Call? = null

    /** What a check found: a newer build, none, or why it could not tell. */
    sealed interface CheckResult {
        data object UpToDate : CheckResult
        data class Found(val info: UpdateInfo) : CheckResult
        data class Failed(val reason: FailReason, val httpCode: Int? = null) : CheckResult
    }

    enum class FailReason { OFFLINE, RATE_LIMITED, NO_RELEASE, HTTP, UNREADABLE }

    /** Why a GitHub answer was not a release, from its status and rate-limit header. */
    internal fun failureFor(code: Int, rateRemaining: String?): FailReason = when {
        (code == 403 || code == 429) && (rateRemaining == "0" || code == 429) -> FailReason.RATE_LIMITED
        code == 404 -> FailReason.NO_RELEASE
        else -> FailReason.HTTP
    }

    suspend fun check(): CheckResult = withContext(Dispatchers.IO) {
        val beta = com.music.bitchord.data.settings.AppSettings.betaUpdates.value
        try {
            val request = Request.Builder().url(if (beta) RECENT_RELEASES_URL else LATEST_RELEASE_URL).build()
            Http.transportClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) {
                    return@withContext CheckResult.Failed(
                        failureFor(response.code, response.header("x-ratelimit-remaining")),
                        response.code,
                    )
                }
                val body = response.body.string()
                val parsed = runCatching { json.parseToJsonElement(body) }.getOrNull()
                    ?: return@withContext CheckResult.Failed(FailReason.UNREADABLE)
                val release = if (beta) {
                    val list = parsed as? kotlinx.serialization.json.JsonArray
                        ?: return@withContext CheckResult.Failed(FailReason.UNREADABLE)
                    newestOf(list) ?: return@withContext CheckResult.Failed(FailReason.NO_RELEASE)
                } else {
                    parsed as? JsonObject ?: return@withContext CheckResult.Failed(FailReason.UNREADABLE)
                }
                val tag = release["tag_name"]?.jsonPrimitive?.contentOrNull
                    ?: return@withContext CheckResult.Failed(FailReason.UNREADABLE)
                val url = release["html_url"]?.jsonPrimitive?.contentOrNull
                    ?: return@withContext CheckResult.Failed(FailReason.UNREADABLE)
                // Upstream 1.10.1: the asset's published digest and size travel
                // with it, so the download is checked before the installer sees it.
                val asset = runCatching {
                    selectUpdateApk(release, Build.SUPPORTED_ABIS.toList(), BuildConfig.UPDATE_APK_PREFIX)
                }.getOrNull()
                val latest = tag.removePrefix("v")
                // KO: on the beta channel, every release since this build — not only the newest.
                val notes = (parsed as? kotlinx.serialization.json.JsonArray)
                    ?.let { notesBetween(it, BuildConfig.VERSION_NAME, latest, includeBeta = true) }
                    ?: release["body"]?.jsonPrimitive?.contentOrNull
                if (isNewer(latest, BuildConfig.VERSION_NAME)) {
                    val info = UpdateInfo(
                        version = latest,
                        releaseUrl = url,
                        apkUrl = asset?.url,
                        apkSha256 = asset?.sha256,
                        apkSize = asset?.size,
                        notes = notes,
                    )
                    _available.value = info
                    CheckResult.Found(info)
                } else {
                    CheckResult.UpToDate
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            CheckResult.Failed(FailReason.OFFLINE)
        } catch (_: Exception) {
            CheckResult.Failed(FailReason.UNREADABLE)
        }
    }

    /**
     * KO: the notes of the release this build came from (its tag is "v" and
     * the version name), for the what's-new window after an update. Null when
     * there is none to read or GitHub cannot be reached; asked again next launch.
     */
    suspend fun notesFor(version: String): String? = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val url = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/tags/v$version"
            Http.transportClient.newCall(Request.Builder().url(url).build()).awaitResponse().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body.string()
                (json.parseToJsonElement(body) as? JsonObject)?.get("body")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    /**
     * KO: the notes of every release after [seen] up to [current], newest first,
     * for the what's-new window — a beta skipped, or several updates at once,
     * are not lost. Just [current]'s when [seen] is unknown; null when GitHub
     * cannot be reached, and asked again next launch.
     */
    suspend fun notesSince(seen: String?, current: String, includeBeta: Boolean): String? = withContext(Dispatchers.IO) {
        if (seen.isNullOrBlank()) return@withContext notesFor(current)
        runCatchingCancellable {
            Http.transportClient.newCall(Request.Builder().url(RECENT_RELEASES_URL).build()).awaitResponse().use { response ->
                if (!response.isSuccessful) return@use null
                val list = json.parseToJsonElement(response.body.string())
                    as? kotlinx.serialization.json.JsonArray ?: return@use null
                notesBetween(list, seen, current, includeBeta)
            }
        }.getOrNull() ?: notesFor(current)
    }

    /**
     * The bodies of [releases] newer than [after] and up to [upTo], newest first,
     * each under a "## v<version>" line (see ReleaseNotesPages); betas only when
     * [includeBeta], and never under a stable [upTo], whose notes sum them up.
     * At most [MAX_COMBINED] releases. Null when none qualifies.
     */
    internal fun notesBetween(
        releases: kotlinx.serialization.json.JsonArray,
        after: String,
        upTo: String,
        includeBeta: Boolean,
    ): String? {
        val picked = releases.mapNotNull { it as? JsonObject }
            .filter { it["draft"]?.jsonPrimitive?.contentOrNull != "true" }
            .mapNotNull { release ->
                val version = release["tag_name"]?.jsonPrimitive?.contentOrNull?.removePrefix("v") ?: return@mapNotNull null
                val body = release["body"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                (version to body).takeIf {
                    isNewer(version, after) && !isNewer(version, upTo) &&
                        (includeBeta || !isBeta(version) || version == upTo) &&
                        // A stable release's notes already sum up the betas before it.
                        (isBeta(upTo) || !isBeta(version))
                }
            }
            .sortedWith { a, b -> if (isNewer(a.first, b.first)) -1 else if (isNewer(b.first, a.first)) 1 else 0 }
            .take(MAX_COMBINED)
        if (picked.isEmpty()) return null
        if (picked.size == 1) return picked.single().second
        // Each body's own footer goes; ReleaseNotesPages would only find the last one.
        return picked.joinToString("\n\n") { (version, body) -> "## v$version\n\n${ReleaseNotesPages.withoutFooter(body).trim()}" }
    }

    private const val MAX_COMBINED = 6

    /**
     * The highest version among [releases], stable or beta: drafts and
     * releases without a tag left out. Null when none is left.
     */
    internal fun newestOf(releases: kotlinx.serialization.json.JsonArray): JsonObject? =
        releases.mapNotNull { it as? JsonObject }
            .filter { it["draft"]?.jsonPrimitive?.contentOrNull != "true" }
            .mapNotNull { release ->
                release["tag_name"]?.jsonPrimitive?.contentOrNull?.removePrefix("v")?.let { tag -> tag to release }
            }
            .fold(null as Pair<String, JsonObject>?) { best, candidate ->
                if (best == null || isNewer(candidate.first, best.first)) candidate else best
            }
            ?.second

    /** Whether [version] is a beta: "1.10.1-ko.120-beta" before 2.0, "2.0.0-beta.1" since. */
    fun isBeta(version: String): Boolean = BETA.containsMatchIn(version)

    private val BETA = Regex("""-beta(\.\d+)?$""")

    /** For tests: [isNewer] on two version names. */
    internal fun newer(latest: String, current: String): Boolean = isNewer(latest, current)

    /**
     * Wipes any APK left over from a previous run. Called once at cold start
     * so a downloaded update is only ever "Install Now" for the session that
     * downloaded it — the next launch starts clean rather than trying to work
     * out whether a leftover file is still good.
     */
    suspend fun clearCache(context: Context) = withContext(Dispatchers.IO) {
        File(context.cacheDir, CACHE_SUBDIR).listFiles()?.forEach { it.delete() }
    }

    /**
     * One release carries the phone app and the TV app, each as a universal
     * APK plus per-ABI splits:
     *
     *     BitChord-v1.8.apk     BitChord-v1.8_arm64-v8a.apk     ...
     *     BitChordTV-v1.8.apk   BitChordTV-v1.8_arm64-v8a.apk   ...
     *
     * so this app's APKs are the ones named with its own
     * [BuildConfig.UPDATE_APK_PREFIX] — "BitChord-" never matches a TV file,
     * since the prefix ends at the hyphen. The universal build (no `_ABI`
     * suffix) is taken first, as it installs anywhere; failing that, the split
     * for this device's ABI. A release with neither leaves
     * [UpdateInfo.apkUrl] null and the UI falls back to opening the releases
     * page.
     */
    /**
     * Pick this device's APK: its own ABI split first, then the universal file.
     * Every asset's published digest and size travel with it so the download
     * can be verified before the installer sees it.
     */
    internal fun selectUpdateApk(
        release: JsonObject,
        supportedAbis: List<String>,
        prefix: String,
    ): UpdateAsset? {
        val apks = release["assets"]?.jsonArray
            ?.mapNotNull { it as? JsonObject }
            ?.mapNotNull { asset ->
                val name = asset["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val ours = name.startsWith(prefix, ignoreCase = true) &&
                    name.endsWith(".apk", ignoreCase = true) &&
                    asset["state"]?.jsonPrimitive?.contentOrNull == "uploaded"
                if (!ours) return@mapNotNull null
                val digest = asset["digest"]?.jsonPrimitive?.contentOrNull
                    ?.removePrefix("sha256:")
                    ?.takeIf { it.length == 64 }
                val size = asset["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                UpdateAsset(name, url, digest, size)
            }
            .orEmpty()

        supportedAbis.forEach { abi ->
            apks.firstOrNull { it.name.substringBeforeLast('.').endsWith("_$abi", ignoreCase = true) }
                ?.let { return it }
        }
        return apks.firstOrNull { asset ->
            asset.name.substringBeforeLast('.').substringAfter(prefix).none { it == '_' }
        }
    }

    /**
     * Streams the current update's APK into the app cache, reporting progress
     * through [download]. A finished file survives a cancelled dialog: until
     * the state is reset, "Install Now" comes straight back without a second
     * download.
     */
    suspend fun downloadApk(context: Context): Unit = withContext(Dispatchers.IO) {
        val info = _available.value ?: return@withContext
        val url = info.apkUrl ?: return@withContext
        downloadCancelled = false
        val progressThrottle = ProgressThrottle()
        _download.value = DownloadState.Downloading(0f)
        progressThrottle.shouldEmit(0f)

        var target: File? = null
        try {
            runCatchingCancellable {
                val dir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
                // Drop anything left over from an earlier attempt.
                dir.listFiles()?.forEach { it.delete() }
                val file = File(dir, "bitchord-${info.version}.apk")
                target = file

                val request = Request.Builder().url(url).build()
                val digest = MessageDigest.getInstance("SHA-256")
                var readTotal = 0L
                val call = Http.transportClient.newCall(request)
                activeDownloadCall = call
                call.awaitResponse().use { response ->
                    check(response.isSuccessful) { "Download failed: HTTP ${response.code}" }
                    val body = response.body
                    val total = body.contentLength().takeIf { it > 0 }

                    body.byteStream().use { input ->
                        file.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                if (downloadCancelled) {
                                    file.delete()
                                    _download.value = DownloadState.Idle
                                    return@withContext
                                }
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                readTotal += read
                                total?.let {
                                    val fraction = (readTotal.toFloat() / it).coerceIn(0f, 1f)
                                    if (progressThrottle.shouldEmit(fraction, force = readTotal >= it)) {
                                        _download.value = DownloadState.Downloading(fraction)
                                    }
                                }
                            }
                        }
                    }
                }
                val actual = digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
                val expectedSize = info.apkSize
                val failure = when {
                    expectedSize != null && readTotal != expectedSize -> "Downloaded APK size does not match the release"
                    info.apkSha256 != null && !info.apkSha256.equals(actual, ignoreCase = true) ->
                        "Downloaded APK failed its SHA-256 check"
                    else -> null
                }
                if (failure != null) {
                    // Never leave a file that failed verification where a later
                    // install could pick it up.
                    file.delete()
                    error(failure)
                }
                // Verify the archive's package on IO right after download so the
                // UI Install click never blocks parsing a large APK on the main thread.
                val archive = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        context.packageManager.getPackageArchiveInfo(
                            file.absolutePath,
                            PackageManager.PackageInfoFlags.of(0),
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
                    }
                }.getOrNull()
                if (!isExpectedPackage(archive?.packageName, context.packageName)) {
                    file.delete()
                    error("Downloaded APK is not ${context.packageName}")
                }
                _download.value = DownloadState.Ready(file)
            }.onFailure { error ->
                target?.delete()
                _download.value = if (downloadCancelled) {
                    DownloadState.Idle
                } else {
                    DownloadState.Failed(error.message ?: "Download failed")
                }
            }
        } catch (cancelled: CancellationException) {
            target?.delete()
            if (_download.value is DownloadState.Downloading) {
                _download.value = DownloadState.Idle
            }
            throw cancelled
        } finally {
            activeDownloadCall = null
        }
    }

    /** Stops an in-flight download; cancels the active HTTP call and aborts the read loop. */
    fun cancelDownload() {
        downloadCancelled = true
        activeDownloadCall?.cancel()
    }

    /** Back to square one after a failure, so the dialog offers Download again. */
    fun resetDownload() {
        _download.value = DownloadState.Idle
    }

    /**
     * Hands a downloaded APK to the system installer.
     *
     * Sideloaded apps need the user's blessing per app ("install unknown apps");
     * without it the installer intent silently does nothing on most ROMs, so
     * the user is sent to that one switch first and taps Install again after.
     * Some TV builds have no such settings screen; there the installer is
     * launched anyway and shows its own "not allowed" prompt with a way in.
     */
    fun installApk(context: Context, file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val opened = runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .setData(Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.isSuccess
            if (opened) return
        }
        // Digest, size and package identity were already verified on Dispatchers.IO
        // during [downloadApk], so tapping Install stays non-blocking on the UI thread.
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        context.startActivity(
            Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                .addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK,
                ),
        )
    }

    internal const val LEGACY_PACKAGE = "com.music.bitchord.ko"
    internal const val CURRENT_PACKAGE = "com.griffin.music"

    /**
     * Whether a downloaded APK's package is expected for this install; an unreadable archive is not.
     * Also allows the one-way 2.2.0 migration from the legacy id ([LEGACY_PACKAGE]) to [CURRENT_PACKAGE]
     * (installing it side-by-side as a new app), while still refusing unrelated or dev/prod mismatches.
     */
    internal fun isExpectedPackage(archivePackage: String?, ownPackage: String): Boolean =
        archivePackage != null && (
            archivePackage == ownPackage ||
                (ownPackage == LEGACY_PACKAGE && archivePackage == CURRENT_PACKAGE)
            )

    /**
     * A version split into its numeric dotted parts, this fork's build number
     * ("-ko.7" — a release of its own, not a pre-release), and whether it
     * carries any other "-suffix" (e.g. "-beta2").
     */
    private data class ParsedVersion(
        val parts: List<Int>,
        val isPreRelease: Boolean,
        val koBuild: Int? = null,
        val betaNumber: Int? = null,
    )

    private val KO_BUILD = Regex("""-ko\.(\d+)""")

    /** KO: Griffin's own numbering since 2.0.0: "2.0.0-beta.3" is the third beta of 2.0.0. */
    private val BETA_NUMBER = Regex("""-beta\.(\d+)$""")

    private fun parseVersion(raw: String): ParsedVersion {
        val koBuild = KO_BUILD.find(raw)?.groupValues?.get(1)?.toIntOrNull()
        val rest = KO_BUILD.replace(raw, "")
        val dash = rest.indexOf('-')
        val base = if (dash >= 0) rest.substring(0, dash) else rest
        val beta = BETA_NUMBER.find(raw)?.groupValues?.get(1)?.toIntOrNull()
        return ParsedVersion(base.split(".").map { it.toIntOrNull() ?: 0 }, dash >= 0, koBuild, beta)
    }

    /**
     * Numeric, dot-separated comparison — "1.10" outranks "1.9" — with one
     * extra rule: a "-betaN" build (see the debug build type's
     * `versionNameSuffix` in app/build.gradle.kts) is treated as older than a
     * plain release of the same numbers, since the beta by definition predates
     * the tag it was testing toward. Without this, a beta and the release it
     * matches compare equal and testers never get nudged onto the real build.
     */
    private fun isNewer(latest: String, current: String): Boolean {
        val l = parseVersion(latest)
        val c = parseVersion(current)
        for (i in 0 until maxOf(l.parts.size, c.parts.size)) {
            val a = l.parts.getOrElse(i) { 0 }
            val b = c.parts.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        // Same upstream version: the later fork build wins.
        val lb = l.koBuild ?: 0
        val cb = c.koBuild ?: 0
        if (lb != cb) return lb > cb
        // Two betas of one version: the later beta number.
        if (l.isPreRelease && c.isPreRelease) {
            val ln = l.betaNumber ?: 0
            val cn = c.betaNumber ?: 0
            if (ln != cn) return ln > cn
        }
        return c.isPreRelease && !l.isPreRelease
    }

    /** Cancellable OkHttp execution: cancels the underlying [Call] if the coroutine is cancelled. */
    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }
}
