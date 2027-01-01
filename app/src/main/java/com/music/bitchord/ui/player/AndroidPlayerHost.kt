package com.music.bitchord.ui.player

import com.music.bitchord.wear.WearBridge
import com.music.bitchord.connect.LanConnect
import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.LastPlayerScreen
import com.music.bitchord.download.TranslateAhead
import com.music.bitchord.lyricsync.LyricsSync
import com.music.bitchord.playback.MusicOnlyPlayback
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.AudioRouting
import com.music.bitchord.playback.AutoMixVisualFeed
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import com.music.bitchord.playback.audio.bitperfect.DacVolume
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.ui.components.backdrop.backdrops.SnapshotBackdrop
import com.music.bitchord.ui.components.backdrop.backdrops.rememberSnapshotBackdrop
import com.music.bitchord.ui.components.backdrop.backdrops.snapshotBackdropSource
import com.music.bitchord.ui.components.isGlassSupported
import com.music.bitchord.ui.components.menuBackdropFrost
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The phone's answers to [PlayerHost]: AppSettings, the Media3 Canvas decoder,
 * AudioRouting and the music stream's volume, the party, and the lyric
 * translation endpoint — each exactly what the player read directly before it
 * moved into the shared module.
 */
class AndroidPlayerHost(context: Context) : PlayerHost {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())

    override val autoMixVisualState get() = AutoMixVisualFeed.state

    override fun onAutoMixScrubIntent() = AutoMixVisualFeed.cancel()

    @Composable
    override fun autoMixIncomingReveal(
        eased: () -> Float,
        reducedMotion: () -> Boolean,
        generation: Long,
        blur: Boolean,
    ): Modifier = androidAutoMixIncomingReveal(eased, reducedMotion, generation, blur)

    override val supportsAutoMixCanvas: Boolean get() = true

    override fun openAiChooser() {
        com.music.bitchord.ui.components.KoAlerts.aiChooser.value = true
    }


    override fun claudeTranslationLive(): Boolean =
        AppSettings.claudeTranslation.value && LyricsTranslation.aiKeyUsable && !LyricsTranslation.activeOverBudget()

    override val settings: PlayerSettingsSource = object : PlayerSettingsSource {
        override val animatedCanvas get() = AppSettings.animatedCanvas
        override val disableArtistVideo get() = AppSettings.disableArtistVideo
        override val audioQualityCellular get() = AppSettings.audioQualityCellular
        override val audioQualityWifi get() = AppSettings.audioQualityWifi
        override val canvasOverCellular get() = AppSettings.canvasOverCellular
        override val fullBleedArtwork get() = AppSettings.fullBleedArtwork
        override val portraitCoverArt get() = AppSettings.portraitCoverArt
        override val showTotalDuration get() = AppSettings.showTotalDuration
        override val hideSongStatus get() = AppSettings.hideSongStatus
        override val hideLyricsPreview get() = AppSettings.hideLyricsPreview
        override val showQueueHistory get() = AppSettings.showQueueHistory
        override val hideVolumeBar get() = AppSettings.hideVolumeBar
        override val hidePlayerHandle get() = AppSettings.hidePlayerHandle
        override val hideStatusBar get() = AppSettings.hideStatusBarInPlayer
        override val lastPlayerScreen get() = AppSettings.lastPlayerScreen
        override val playerTheme get() = AppSettings.playerTheme
        override val lyricsBlur get() = AppSettings.lyricsBlur
        override val appliedLyricsSync = LyricsSync.open(app).applied
        override val lyricsSourceOrder get() = AppSettings.lyricsSourceOrder
        override val meteredConnection get() = AppSettings.meteredConnection
        override val streamCeilingOverride get() = AppSettings.streamCeilingOverride
        override val preferUsbDac get() = AppSettings.preferUsbDac
        override val disableSpotifyCanvas get() = AppSettings.disableSpotifyCanvas
        override val prioritizeSpotifyCanvas get() = AppSettings.effectivePrioritizeSpotifyCanvas
        override val reduceAnimation get() = AppSettings.reduceAnimation
        override val reduceDynamicBlur get() = AppSettings.reduceDynamicBlur
        override val disableBlendEffects get() = AppSettings.disableBlendEffects
        override val showNerdStats get() = AppSettings.showNerdStats
        override val showLyricsSyncStats get() = AppSettings.showLyricsSyncStats
        override val showBestPart get() = AppSettings.showBestPart
        override val showListenTogetherButton get() = AppSettings.showListenTogetherButton
        override val smartAnalysis get() = AppSettings.smartAnalysis
        override val automixDetail get() = AppSettings.automixDetail
        override val automixSummary get() = AppSettings.automixSummary
        override val lyricsHintsSeen get() = AppSettings.lyricsHintsSeen
        // autoClaudeTranslation stays at its default (off): AutoLyricsTranslation asks from the service instead.
        override val autoTranslationEnabled: StateFlow<Boolean> = AppSettings.autoTranslation
            .map { it != AppSettings.AUTO_TRANSLATE_OFF }
            .stateIn(scope, SharingStarted.Eagerly, AppSettings.autoTranslation.value != AppSettings.AUTO_TRANSLATE_OFF)
        override val aiSelectionKey: StateFlow<String> = combine(
            AppSettings.aiProvider,
            AppSettings.claudeModel,
            AppSettings.geminiModel,
        ) { provider, cModel, gModel ->
            val model = if (provider == com.music.bitchord.data.lyrics.AiProviderId.GEMINI) gModel else cModel
            "${provider.wireName}:$model"
        }.stateIn(
            scope,
            SharingStarted.Eagerly,
            "${AppSettings.aiProvider.value.wireName}:${if (AppSettings.aiProvider.value == com.music.bitchord.data.lyrics.AiProviderId.GEMINI) AppSettings.geminiModel.value else AppSettings.claudeModel.value}",
        )
        override fun markLyricsHintSeen(key: String) = AppSettings.markLyricsHintSeen(key)
        override val closedTips get() = AppSettings.dismissedGuideTips
        override fun closeTip(key: String) = AppSettings.dismissGuideTip(key)
        override val aiUnset get() = AppSettings.guideAiUnset
        override val automixCooling get() = AppSettings.automixCooling
        override val smartFadeEnabled get() = AppSettings.smartFadeEnabled
        override val autoMixArtwork get() = AppSettings.autoMixArtwork
        override val smartMixInProgress get() = AppSettings.smartMixInProgress
        override val smartMixBlend get() = AppSettings.smartMixBlend
        override val smartMixView get() = AppSettings.smartMixView
        override val smartMixProgress get() = AppSettings.smartMixProgress
        override val smartMixPreview get() = AppSettings.smartMixPreview
        override val smartTransitionWindow get() = AppSettings.smartTransitionWindow
        override val spotifyCanvasAutoHide get() = AppSettings.effectiveSpotifyCanvasAutoHide
        override val syncedLyrics get() = AppSettings.syncedLyrics
        override val translationLanguage get() = AppSettings.translationLanguage
        override val versionAlignmentInProgress get() = AppSettings.versionAlignmentInProgress
        override val lyricsSubLineSize get() = AppSettings.lyricsSubLineSize

        override fun setLastPlayerScreen(value: LastPlayerScreen) = AppSettings.setLastPlayerScreen(value)
        override fun setGlobalLyricsSync(ms: Int) = AppSettings.setLyricsOffsetMs(ms)
        override fun setSongLyricsSync(trackKey: String, songMs: Int?) = LyricsSync.setSongMs(trackKey, songMs)
        override val karaokeFeature get() = AppSettings.karaokeFeature
        override val karaokeEnabled get() = AppSettings.karaokeEnabled
        override val karaokeMix get() = AppSettings.karaokeMix
        override val karaokeStatus get() = AppSettings.karaokeStatus
        override val karaokeUnsupported get() = com.music.bitchord.playback.karaoke.KaraokeDevice.unsupported
        override val karaokeVocalsOnly get() = com.music.bitchord.playback.karaoke.KaraokeDevice.vocalsOnly
        override fun setKaraokeEnabled(on: Boolean) {
            // A phone that can't run it never switches it on; the button says why instead.
            AppSettings.karaokeEnabled.value = on && AppSettings.karaokeFeature.value &&
                !com.music.bitchord.playback.karaoke.KaraokeDevice.unsupported.value
        }
        override fun setKaraokeLevel(stem: com.music.bitchord.ui.player.KaraokeStem, value: Float) =
            AppSettings.setKaraokeLevel(stem, value)
        override fun setMixViewOpen(open: Boolean) {
            AppSettings.mixViewOpen.value = open
        }
    }

    override fun cachedCanvas(song: Song): CanvasArtwork? = CanvasRepository.cached(song)

    override suspend fun canvasFor(song: Song): CanvasArtwork? = CanvasRepository.canvasFor(song)

    override suspend fun bestPartMs(song: Song): Long? =
        com.music.bitchord.ui.replay.year.BestParts.startFor(app, song)
            .takeIf { it.source != com.music.bitchord.ui.replay.year.BestPartStart.Source.FALLBACK }
            ?.startMs

    @Composable
    override fun CanvasVideo(spec: CanvasVideoSpec, modifier: Modifier) = AndroidCanvasVideo(spec, modifier)

    override val musicVideoSupported: Boolean get() = true

    @Composable
    override fun MusicVideo(videoId: String, fit: Boolean, onRenderedChanged: (Boolean) -> Unit, modifier: Modifier) =
        AndroidMusicVideo(videoId, fit, onRenderedChanged, modifier)

    override fun showsMusicVideoPicture(videoId: String): Boolean = MusicOnlyPlayback.showsPicture(videoId)

    override val musicVideoAspect: StateFlow<Float> get() = MusicVideoEngine.aspect

    override val musicVideoQuality: StateFlow<MusicVideoQualityUi> get() = MusicVideoEngine.quality

    override fun setMusicVideoQuality(height: Int?) = MusicVideoEngine.setQuality(height)

    @Composable
    override fun rememberRemoteArtworkUrl(song: Song?): String? =
        com.music.bitchord.ui.components.rememberRemoteArtworkUrl(song)

    // Lazy, all three: the player is not the first thing the process does, and
    // none of these objects should be woken for a launch that never opens it.
    override val volume: SystemVolume by lazy { CastAwareVolume(InAppVolume(MusicStreamVolume(app), scope), scope) }

    @Composable
    override fun rememberAudioOutputs(): List<AudioOutputDevice> {
        val outputs = rememberAndroidAudioOutputs()
        val cast by CastController.state.collectAsStateWithLifecycle()
        val watch by WearBridge.watchOutput.collectAsStateWithLifecycle()
        val pc by LanConnect.speakerPeer.collectAsStateWithLifecycle()
        // While a receiver is the speaker no output of this phone is the one
        // playing, so none of them is lit; the Cast, watch or PC row is.
        return if (cast.casting || watch.active || pc != null) outputs.map { it.copy(isActive = false) } else outputs
    }

    @Composable
    override fun rememberOutputPicker(onOpen: () -> Unit): () -> Unit = rememberAndroidOutputPicker(onOpen)

    override fun selectAudioOutput(id: Int?) {
        // Picking an output of this phone is picking this phone: the receiver
        // is let go of, and the music carries on here if it was playing.
        if (CastController.state.value.casting) CastController.disconnect(resumeHere = true)
        AudioRouting.select(id)
        WearBridge.leaveWatchOutput()
        LanConnect.leavePeer(resumeHere = true)
    }

    override val connectOutputs: StateFlow<List<ConnectOutputUi>> by lazy {
        combine(LanConnect.peers, LanConnect.speakerPeer) { peers, speaker ->
            peers.map { peer ->
                ConnectOutputUi(
                    id = peer.id,
                    name = peer.name,
                    form = peer.form,
                    active = peer.id == speaker,
                    playing = peer.state?.takeIf { it.active && it.playing && peer.id != speaker }?.track?.title,
                )
            }
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    }

    override fun selectConnectOutput(id: String) = LanConnect.selectPeer(id)

    override val watchOutput: StateFlow<WatchOutputUi> by lazy {
        WearBridge.watchOutput
            .map { WatchOutputUi(available = it.available, name = it.name, active = it.active) }
            .stateIn(scope, SharingStarted.Eagerly, WatchOutputUi())
    }

    override fun refreshWatchOutput() = WearBridge.refreshWatchOutput(app)

    override fun selectWatchOutput() {
        // One speaker at a time: a receiver lets go first, quietly, and the
        // watch picks the queue up from where the phone's player is.
        if (CastController.state.value.casting) CastController.disconnect(resumeHere = false)
        LanConnect.leavePeer(resumeHere = false)
        WearBridge.selectWatchOutput()
    }

    override val outputFormat: StateFlow<OutputFormatUi> by lazy {
        combine(AudioOutputStatus.current, BitPerfectOutput.status) { status, bitPerfect ->
            status.toOutputFormat(bitPerfect)
        }.stateIn(
            scope,
            SharingStarted.Eagerly,
            AudioOutputStatus.current.value.toOutputFormat(BitPerfectOutput.status.value),
        )
    }

    override val party: StateFlow<PartyUi> by lazy {
        ListenTogether.state
            .map { it.toPartyUi() }
            .stateIn(scope, SharingStarted.Eagerly, ListenTogether.state.value.toPartyUi())
    }

    override suspend fun translateLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
        fresh: Boolean,
        cacheOnly: Boolean,
    ): LyricsTranslationResult {
        // Active AI provider would be asked now: on in Settings, usable key, under limit.
        val aiLive = AppSettings.claudeTranslation.value &&
            LyricsTranslation.aiKeyUsable && !LyricsTranslation.activeOverBudget()
        val claudeLive = AppSettings.aiProvider.value == com.music.bitchord.data.lyrics.AiProviderId.CLAUDE && aiLive
        // Claude's answer is already paid for in a batch still out. A long
        // press asks anyway; a tap shows Google's meanwhile and swaps.
        val awaiting = !fresh && claudeLive && run {
            TranslateAhead.awaitLoaded()
            TranslateAhead.awaitingTranslation(trackId, targetLanguageTag)
        }
        fun mapped(result: LyricsTranslation.Result, standIn: Boolean): LyricsTranslationResult = when (result) {
            is LyricsTranslation.Result.Translated -> {
                val byClaude = result.engine == LyricsTranslation.Engine.CLAUDE
                val byAi = result.engine == LyricsTranslation.Engine.CLAUDE || result.engine == LyricsTranslation.Engine.GEMINI
                LyricsTranslationResult.Translated(
                    lines = result.lines,
                    byClaude = byClaude,
                    engine = result.engine,
                    // A Google answer read from storage only "fell back" when AI would have been asked.
                    claudeFellBack = result.claudeFellBack && !standIn && (!cacheOnly || aiLive),
                    claudeFailure = result.claudeFailure.takeIf { !standIn },
                    failedProvider = result.failedProvider.takeIf { !standIn },
                    sonnetStandIn = result.sonnetStandIn,
                    fromCache = result.fromCache,
                    kept = result.kept,
                    aheadPending = standIn && !byAi,
                )
            }
            is LyricsTranslation.Result.SameLanguage -> LyricsTranslationResult.SameLanguage(result.language)
            LyricsTranslation.Result.Unavailable -> LyricsTranslationResult.Unavailable
        }
        if (cacheOnly) {
            return mapped(LyricsTranslation.translate(trackId, lines, targetLanguageTag, cacheOnly = true), standIn = awaiting)
        }
        // A long press asks again: with Settings' "song background" on, the
        // song is looked up first (once per song), so the new translation
        // reads it knowing what it is about.
        if (fresh && aiLive) {
            val providerSnapshot = AppSettings.aiProvider.value
            val geminiModelSnapshot = AppSettings.geminiModel.value
            com.music.bitchord.data.lyrics.SongBackgrounds.nameOf(trackId)?.let { name ->
                runCatching {
                    com.music.bitchord.data.lyrics.SongBackgrounds.ensure(
                        name,
                        targetLanguageTag,
                        lines.map { it.text },
                        provider = providerSnapshot,
                        geminiModel = geminiModelSnapshot,
                    )
                }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
        }
        if (awaiting) {
            val stored = LyricsTranslation.translate(trackId, lines, targetLanguageTag, cacheOnly = true)
            if (stored !is LyricsTranslation.Result.Unavailable) return mapped(stored, standIn = true)
            // Nothing stored yet: a free Google answer now, and a nudge for the batch.
            TranslateAhead.checkNow()
            return mapped(LyricsTranslation.translate(trackId, lines, targetLanguageTag, googleOnly = true), standIn = true)
        }
        return mapped(LyricsTranslation.translate(trackId, lines, targetLanguageTag, fresh = fresh), standIn = false)
    }

    override val translationStoreChanges: kotlinx.coroutines.flow.Flow<Unit> by lazy {
        kotlinx.coroutines.flow.merge(
            LyricsTranslation.translationsChanged.map { },
            TranslateAhead.jobs
                .map { jobs -> jobs.sumOf { job -> job.tracks.count { it.status == TranslateAhead.TrackStatus.SENT } } to jobs.count { it.active } }
                .distinctUntilChanged()
                .map { },
        )
    }

    override fun openPlayingNow(): Boolean = com.music.bitchord.playback.PlayingRowTap.open()

    override suspend fun furiganaLyrics(trackId: String, lines: List<LyricLine>, storedOnly: Boolean): List<String?>? {
        val script = if (AppSettings.furiganaHangul.value) {
            com.music.bitchord.data.lyrics.Furigana.Script.HANGUL
        } else {
            com.music.bitchord.data.lyrics.Furigana.Script.HIRAGANA
        }
        return LyricsTranslation.claudeFurigana(trackId, lines, script, storedOnly = storedOnly)?.lines
    }

    override suspend fun romanizeLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
        preferClaude: Boolean,
        cacheOnly: Boolean,
    ): LyricsRomanizationResult {
        val mode = AppSettings.pronunciationMode.value
        if (cacheOnly) {
            // What is stored only. Claude's reading where one was written; the
            // free reading from Google's cached romanisation, except where
            // Settings reads with Claude — showing Google's there would turn
            // the next tap into "off" rather than the reading asked for.
            (LyricsTranslation.claudeReading(trackId, lines, targetLanguageTag, storedOnly = true, quiet = true) as? LyricsTranslation.RomanizationResult.Romanized)
                ?.let { return LyricsRomanizationResult.Romanized(it.lines, byClaude = it.engine == LyricsTranslation.Engine.CLAUDE, engine = it.engine) }
            if (mode == AppSettings.PRONOUNCE_CLAUDE) return LyricsRomanizationResult.Unavailable
        }
        // AI reading in the reader's own script where Settings asks for it,
        // or this one song was long-pressed for it; Google's romanisation otherwise.
        if (preferClaude || mode == AppSettings.PRONOUNCE_CLAUDE) {
            (LyricsTranslation.claudeReading(trackId, lines, targetLanguageTag, force = preferClaude) as? LyricsTranslation.RomanizationResult.Romanized)
                ?.let { return LyricsRomanizationResult.Romanized(it.lines, byClaude = it.engine == LyricsTranslation.Engine.CLAUDE, engine = it.engine) }
        } else if (mode == AppSettings.PRONOUNCE_FREE) {
            // A reading AI already wrote for this song — paid for once, or
            // translated ahead — is better than the free one, and costs nothing now.
            (LyricsTranslation.claudeReading(trackId, lines, targetLanguageTag, storedOnly = true) as? LyricsTranslation.RomanizationResult.Romanized)
                ?.let { return LyricsRomanizationResult.Romanized(it.lines, byClaude = it.engine == LyricsTranslation.Engine.CLAUDE, engine = it.engine) }
        }
        return when (val result = LyricsTranslation.romanize(trackId, lines, targetLanguageTag, cacheOnly = cacheOnly)) {
            is LyricsTranslation.RomanizationResult.Romanized -> {
                val korean = targetLanguageTag.trim().lowercase().substringBefore('-').substringBefore('_') == "ko"
                LyricsRomanizationResult.Romanized(
                    if (mode == AppSettings.PRONOUNCE_FREE && korean) inHangul(lines, result) else result.lines,
                )
            }
            LyricsTranslation.RomanizationResult.AlreadyRomanized -> LyricsRomanizationResult.AlreadyRomanized
            LyricsTranslation.RomanizationResult.Unavailable -> LyricsRomanizationResult.Unavailable
        }
    }

    /**
     * Google's romanisation of [original], line for line, written in Hangul —
     * the free reading. A line already in Hangul keeps its own words; a
     * language the reading cannot write keeps the romanisation.
     */
    private fun inHangul(original: List<LyricLine>, result: LyricsTranslation.RomanizationResult.Romanized): List<LyricLine> {
        fun read(romanized: String, source: String): String {
            if (source.any { it in '\uAC00'..'\uD7A3' } && source.none { it in '\u3040'..'\u30FF' || it in '\u4E00'..'\u9FFF' }) {
                return source
            }
            return com.music.bitchord.data.lyrics.HangulReading.convert(romanized, source, result.sourceLanguage) ?: romanized
        }
        return result.lines.mapIndexed { index, line ->
            val source = original.getOrNull(index) ?: return@mapIndexed line
            line.copy(
                text = if (line.text.isBlank()) line.text else read(line.text, source.text),
                background = line.background?.let { back ->
                    val sourceBack = source.background?.text.orEmpty()
                    if (back.text.isBlank()) back else back.copy(text = read(back.text, sourceBack))
                },
            )
        }
    }

    override val songMeaningAvailable: StateFlow<Boolean> by lazy {
        combine(
            AppSettings.aiProvider,
            AppSettings.claudeApiKey,
            LyricsTranslation.claudeKeyRejected,
            AppSettings.geminiApiKey,
            com.music.bitchord.data.lyrics.GeminiClient.keyRejected,
        ) { provider, claudeKey, claudeRejected, geminiKey, geminiRejected ->
            when (provider) {
                com.music.bitchord.data.lyrics.AiProviderId.CLAUDE -> claudeKey.isNotBlank() && !claudeRejected
                com.music.bitchord.data.lyrics.AiProviderId.GEMINI -> geminiKey.isNotBlank() && !geminiRejected
            }
        }.stateIn(scope, SharingStarted.Eagerly, LyricsTranslation.aiKeyUsable)
    }

    override suspend fun songMeaning(
        song: Song,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): LyricsTranslation.MeaningResult =
        LyricsTranslation.explain(
            trackId = song.videoId,
            title = song.title,
            artist = song.artist,
            lines = lines,
            targetLanguageTag = targetLanguageTag,
        )

    override fun showMessage(message: String) {
        main.post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
    }

    override val castState: StateFlow<CastUi> by lazy {
        CastController.ensureStarted(app)
        CastController.state
            .map { CastUi(supported = it.supported, connectedName = it.connectedName, connecting = it.connecting) }
            .stateIn(scope, SharingStarted.Eagerly, CastUi())
    }

    @Composable
    override fun CastDialog(hazeState: HazeState, onDismiss: () -> Unit) =
        com.music.bitchord.ui.components.CastDialog(hazeState = hazeState, onDismiss = onDismiss)

    @Composable
    override fun AudioPipelineDialog(hazeState: HazeState, isPlaying: Boolean, onDismiss: () -> Unit) =
        com.music.bitchord.ui.components.AudioPipelineDialog(
            hazeState = hazeState,
            onDismiss = onDismiss,
            isPlaying = isPlaying,
        )

    // The ⋯ menu's own material: a still of the player, blurred under each
    // panel exactly as [menuBackdropFrost] blurs it under the menu. Below
    // Android 12 there is no RenderEffect to blur it with.
    @Composable
    override fun rememberPlayerFrost(): PlayerFrost? {
        if (!isGlassSupported()) return null
        val backdrop = rememberSnapshotBackdrop()
        return remember(backdrop) { BackdropPlayerFrost(backdrop) }
    }

    // The phone is the platform that can turn picked lyrics into a picture: a
    // bitmap, a canvas, the gallery and the chooser are all Android's here. The
    // desktop has no answer to it, so it never sees the pick mode at all.
    override val lyricsShareAvailable: Boolean get() = true

    @Composable
    override fun LyricsShareSheet(
        hazeState: HazeState,
        request: LyricsShareRequest,
        onDismiss: () -> Unit,
    ) = AndroidLyricsShareSheet(hazeState = hazeState, request = request, onDismiss = onDismiss)
}

/**
 * The output's format line, and whether the track is reaching the DAC
 * bit-perfect. On the exclusive output the format is the one written to
 * the DAC, not the ordinary AudioTrack's, which is idle meanwhile.
 */
private fun AudioOutputStatus.Snapshot.toOutputFormat(bitPerfect: BitPerfectOutput.Status): OutputFormatUi {
    val encoding = if (bitPerfect.active) "${bitPerfect.outputBits}-bit PCM" else AudioOutputStatus.encodingLabel(this)
    val rate = (if (bitPerfect.active) bitPerfect.sampleRateHz else actualSampleRateHz)?.takeIf { it > 0 }
    val format = if (rate == null) {
        encoding
    } else {
        "$encoding · ${"%.1f".format(Locale.ROOT, rate / 1000f).removeSuffix(".0")} kHz"
    }
    val dacLimited = bitPerfect.active && bitPerfect.dacLimited
    return OutputFormatUi(
        summary = if (dacLimited) "$format · DAC max" else format,
        bitPerfect = bitPerfect.active && bitPerfect.exact,
        dacLimited = dacLimited,
    )
}

private fun ListenTogether.State.toPartyUi() = PartyUi(
    inParty = inParty,
    controlsLocked = controlsLocked,
    members = members,
    you = you,
    code = code,
)

/**
 * The volume bar's level: the receiver's while the music is on one, the DAC's
 * own while direct USB output drives it, the music stream's otherwise. The two are different numbers on different devices, and
 * the bar must never show one while moving the other.
 */
private class CastAwareVolume(
    private val system: SystemVolume,
    scope: CoroutineScope,
) : SystemVolume {
    override val level: StateFlow<Float> = combine(
        system.level,
        CastController.volume,
        CastController.state.map { it.casting },
        WearBridge.watchOutput,
        DacVolume.level,
        LanConnect.speakerVolume,
    ) { values ->
        val phone = values[0] as Float
        val receiver = values[1] as Float
        val casting = values[2] as Boolean
        val watch = values[3] as com.music.bitchord.wear.WatchOutputState
        val dac = values[4] as Float?
        val pc = values[5] as Float?
        when {
            casting -> receiver
            pc != null -> pc
            watch.active -> watch.volume
            // Direct USB: the music stream no longer reaches the DAC, so its
            // own hardware volume is the only one that means anything.
            dac != null -> dac
            else -> phone
        }
    }
        .stateIn(scope, SharingStarted.Eagerly, system.level.value)

    override fun set(level: Float) {
        when {
            CastController.state.value.casting -> CastController.setVolume(level)
            LanConnect.speakerPeer.value != null -> LanConnect.setPeerVolume(level)
            WearBridge.watchOutput.value.active -> WearBridge.setWatchVolume(level)
            DacVolume.level.value != null -> DacVolume.set(level)
            else -> system.set(level)
        }
    }

    override fun refresh() = system.refresh()
}

/**
 * KO: the phone's level — the app's own while "앱 내 볼륨" is on (the player
 * applies it, see `PrecisionAudioSink.setVolume`), the music stream's otherwise.
 */
private class InAppVolume(
    private val system: SystemVolume,
    scope: CoroutineScope,
) : SystemVolume {
    override val level: StateFlow<Float> = combine(
        system.level,
        com.music.bitchord.data.settings.AppSettings.independentVolume,
        com.music.bitchord.data.settings.AppSettings.appVolume,
        com.music.bitchord.data.settings.AppSettings.bitPerfectMode,
    ) { stream, own, app, bitPerfect -> if (own && bitPerfect == com.music.bitchord.data.settings.BitPerfectMode.OFF) app else stream }
        .stateIn(scope, SharingStarted.Eagerly, system.level.value)

    /** Bit-perfect output takes the samples as they are, so the app's own level can't apply there. */
    private fun ownLevel(): Boolean =
        com.music.bitchord.data.settings.AppSettings.independentVolume.value &&
            com.music.bitchord.data.settings.AppSettings.bitPerfectMode.value == com.music.bitchord.data.settings.BitPerfectMode.OFF

    override fun set(level: Float) {
        if (ownLevel()) {
            com.music.bitchord.data.settings.AppSettings.setAppVolume(level)
        } else {
            system.set(level)
        }
    }

    override fun refresh() = system.refresh()
}

/**
 * The music stream's volume. Hardware keys and the system panel change it
 * behind the app's back, so Settings is watched and the level follows.
 */
private class MusicStreamVolume(private val context: Context) : SystemVolume {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val _level = MutableStateFlow(read())
    override val level: StateFlow<Float> = _level.asStateFlow()

    init {
        context.contentResolver.registerContentObserver(
            Settings.System.CONTENT_URI,
            true,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = refresh()
            },
        )
    }

    private fun max(): Int = manager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15

    private fun read(): Float =
        (manager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).toFloat() / max()

    override fun set(level: Float) {
        manager?.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max()).roundToInt(), 0)
    }

    override fun refresh() {
        _level.value = read()
    }
}

private class BackdropPlayerFrost(private val backdrop: SnapshotBackdrop) : PlayerFrost {
    @Composable
    override fun Modifier.frostSource(): Modifier = snapshotBackdropSource(backdrop)

    override fun capture() = backdrop.capture()

    override fun release() = backdrop.release()

    override fun Modifier.frostPanel(shape: Shape, fill: Color): Modifier = menuBackdropFrost(backdrop, shape, fill)
}
