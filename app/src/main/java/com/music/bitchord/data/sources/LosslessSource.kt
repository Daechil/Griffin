package com.music.bitchord.data.sources

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.VerificationRequired
import com.music.bitchord.playback.StreamContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import java.util.Collections

/**
 * The built-in Tidal or Qobuz source, ported from GripS. Silent — no search, no
 * stream — until the listener has passed the broker's one-time check from the
 * Sources screen, so an unverified source costs the resolver nothing.
 */
class LosslessSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    val provider: LosslessProvider = providerFor(config.kind)

    override val configId: String get() = config.id
    override val kind: SourceKind get() = config.kind
    override val displayName: String get() = config.label.ifBlank { kind.label }
    override val fixedLosslessCeiling: Boolean get() = kind == SourceKind.TIDAL

    private val rowFormats: MutableMap<String, StreamFormat> = Collections.synchronizedMap(
        object : LinkedHashMap<String, StreamFormat>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, StreamFormat>) = size > MAX_ROW_META
        },
    )

    override fun advertisedLosslessFormat(trackId: String): StreamFormat? = rowFormats[trackId]

    override suspend fun health(): SourceHealth =
        if (provider.session.verified.value) SourceHealth.Ok("Verified") else SourceHealth.Rejected("Verifies when turned on")

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        if (!provider.session.verified.value || provider.session.isRefused()) return emptyList()
        return provider.search(query, limit).map { track ->
            if (track.maxBitDepth != null || track.maxSampleRateHz != null) {
                rowFormats[track.id] = StreamFormat(
                    codec = "flac",
                    bitDepth = track.maxBitDepth,
                    sampleRateHz = track.maxSampleRateHz,
                )
            } else {
                rowFormats.remove(track.id)
            }
            Song(
                videoId = SourceRegistry.trackKey(config.id, track.id),
                title = track.title,
                artist = track.artist.ifBlank { "Unknown Artist" },
                albumName = track.album,
                thumbnailUrl = track.coverUrl,
                durationText = track.durationSec?.let { "${it / 60}:${(it % 60).toString().padStart(2, '0')}" },
                sourceQuality = "LOSSLESS",
                isExplicit = track.explicit,
                sourceIsrc = track.isrc,
            )
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        if (!provider.session.verified.value || provider.session.isRefused()) return null
        val stream = try {
            provider.stream(trackId, advertisedLosslessFormat(trackId))
        } catch (e: VerificationRequired) {
            TrackLog.w(TAG, "${provider.label}: verification ended (run out or broker wants its captcha); verify again on the Sources screen")
            return null
        } ?: return null
        // A DASH manifest has no extension to sniff; say what it is, as an
        // addon that names its transport does.
        stream.transport?.let { StreamContainer.declare(stream.url, it) }
        TrackLog.d(TAG, "  ✓ ${provider.label} ${stream.format.summary} ${stream.url.take(96)}")
        return SourceStream(url = stream.url, format = stream.format, sourceTrackId = trackId) // KO: sourceTrackId
    }

    companion object {
        private const val TAG = "BitChord"
        private const val MAX_ROW_META = 256

        fun providerFor(kind: SourceKind): LosslessProvider = when (kind) {
            SourceKind.QOBUZ -> LosslessProvider.Qobuz
            else -> LosslessProvider.Tidal
        }

        /**
         * The switch is the only control: turning it on always verifies afresh
         * (the old session is dropped first), turning it off drops the session.
         * Returns the provider to verify, or null.
         */
        fun toggled(on: Boolean, provider: LosslessProvider): LosslessProvider? {
            provider.session.forget()
            return provider.takeIf { on }
        }

        /** [provider]'s session losses, starting with one already standing when collection begins. */
        fun lossesOf(provider: LosslessProvider): Flow<Unit> =
            provider.session.lost.onSubscription { if (provider.session.expired.value) emit(Unit) }

        fun kindOf(provider: LosslessProvider): SourceKind =
            if (provider == LosslessProvider.Qobuz) SourceKind.QOBUZ else SourceKind.TIDAL

        /** Whether lossless is in use: the quality for the connection in hand asks for it. */
        val losslessInUse: Flow<Boolean> = combine(
            AppSettings.audioQualityWifi, AppSettings.audioQualityCellular,
            AppSettings.meteredConnection, AppSettings.streamCeilingOverride,
        ) { _, _, _, _ -> AppSettings.effectiveAudioQuality == AudioQuality.LOSSLESS }

        /** Switches every [provider] row off in [SourceRegistry]; true when one was on. */
        internal fun switchOffInRegistry(provider: LosslessProvider): Boolean {
            // KO: with auto verify on, the switch stays on and the check comes to the listener.
            if (LosslessAutoVerify.enabled.value) return false
            val on = SourceRegistry.configs.value.filter { it.kind == kindOf(provider) && it.enabled }
            on.forEach { SourceRegistry.setEnabled(it.id, false) }
            return on.isNotEmpty()
        }

        /** A session's end as the Sources screen and reminders show it: the device's short date and time. */
        fun shortDateTime(epochMs: Long): String =
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                .format(java.util.Date(epochMs))

        /** A near-term time on the Sources screen (e.g. a 30-minute refusal cooldown). */
        fun shortTime(epochMs: Long): String =
            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                .format(java.util.Date(epochMs))

        /** How often a held session's end date is compared with the clock. */
        const val CHECK_EVERY_MS = 5 * 60_000L

        /**
         * A lost session ([com.music.bitchord.data.sources.lossless.ZarzSession.lost])
         * switches its source off at once, so the switch and its status are
         * never wrong, whatever the quality. The notice ([notify], once) waits
         * until lossless is in use ([inUse]): on a capped quality the user is
         * told when they come back to it, not about a source they are not
         * listening to; dropped if they verify again first. A session is also
         * compared with the clock every [CHECK_EVERY_MS], since a capped quality
         * makes no request that would find it expired. Call once at startup,
         * after the sources are loaded.
         */
        fun watchExpiry(
            scope: CoroutineScope,
            inUse: Flow<Boolean> = losslessInUse,
            switchOff: (LosslessProvider) -> Boolean = ::switchOffInRegistry,
            notify: suspend (LosslessProvider) -> Unit,
        ) {
            LosslessProvider.all.forEach { provider ->
                val owed = MutableStateFlow(false)
                scope.launch { lossesOf(provider).collect { if (switchOff(provider)) owed.value = true } }
                // A session already gone before this run (cleared in an earlier
                // one, the switch left on) is never reported again, so the row
                // would sit "on" with nothing behind it: no session, no switch.
                // Silent: the notice stays with a real loss, which is the
                // collector above's to switch off, as it owes the notice only
                // for a switch it turned off itself.
                scope.launch {
                    provider.session.verified.collect { if (!it && !provider.session.expired.value) switchOff(provider) }
                }
                scope.launch {
                    while (true) {
                        provider.session.renewOrCheck()
                        delay(CHECK_EVERY_MS)
                    }
                }
                scope.launch {
                    combine(owed, inUse) { due, wanted -> due && wanted }.distinctUntilChanged().collect { due ->
                        if (!due) return@collect
                        owed.value = false
                        if (provider.session.expired.value) notify(provider)
                    }
                }
            }
        }
        /**
         * GRIFFIN: proactively renews verified & enabled lossless sessions on foreground return
         * (subject to each session's 1-hour per-provider throttle). Must be installed on the main
         * thread because [ProcessLifecycleOwner] requires main-thread registration.
         */
        fun installForegroundRenewal(
            scope: CoroutineScope,
            observe: (DefaultLifecycleObserver) -> Unit = { ProcessLifecycleOwner.get().lifecycle.addObserver(it) },
        ) {
            val observer = object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    scope.launch { renewEarlyForEnabled() }
                }
            }
            runCatching { observe(observer) }
                .onFailure { TrackLog.w(TAG, "Lossless foreground renewal can't observe lifecycle", it) }
        }

        internal suspend fun renewEarlyForEnabled() {
            val enabledKinds = SourceRegistry.configs.value
                .filter { it.enabled && it.kind.isLossless }
                .map { it.kind }
                .toSet()
            LosslessProvider.all.forEach { provider ->
                if (kindOf(provider) in enabledKinds && provider.session.verified.value) {
                    provider.session.renewEarly()
                }
            }
        }
    }
}
