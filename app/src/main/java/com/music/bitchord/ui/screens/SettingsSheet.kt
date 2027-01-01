package com.music.bitchord.ui.screens

import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.wear.WatchInstaller
import android.content.Context
import androidx.annotation.StringRes
import android.content.Intent
import android.media.AudioFormat
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOff
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Brightness4
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.MusicOff
import androidx.compose.material.icons.rounded.MotionPhotosOff
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.WebAssetOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.Wifi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import com.music.bitchord.data.lyrics.translationLanguageName
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import com.music.bitchord.ui.components.titleAlpha
import com.music.bitchord.ui.components.topBarContentPadding
import com.music.bitchord.ui.components.topBarControlBottom
import com.music.bitchord.ui.components.IosSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import kotlin.math.abs
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import com.music.bitchord.ui.haptics.HapticsSettings
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import com.music.bitchord.AppIcon
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.music.bitchord.ui.lockscreen.LockScreenAccess
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import com.music.bitchord.ui.components.PillSegmentedControl
import com.music.bitchord.ui.components.isGlassSupported
import com.music.bitchord.ui.components.languageDisplayNameRes
import com.music.bitchord.ui.components.GuideShortcut
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.SearchField
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.performance.resolvePerformanceRefreshRate
import com.music.bitchord.ui.performance.supportedPerformanceRefreshRates
import com.music.bitchord.data.model.Account
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.OutputPcmMode
import com.music.bitchord.data.settings.BitPerfectMode
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import com.music.bitchord.data.settings.AutomixPerformanceMode
import com.music.bitchord.playback.smart.AutomixModels
import com.music.bitchord.R
import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessReminderAlarms
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.data.settings.ThemeMode
import com.music.bitchord.data.settings.AppFont
import com.music.bitchord.data.settings.PlayerTheme
import com.music.bitchord.data.stats.Backup
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.ui.player.fullBleedArtworkAvailable
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import java.util.Locale

/**
 * Grouped settings, in the shape phones have taught people to expect: inset
 * cards of rows, a leading glyph per row, the current value on the right, and a
 * plain-language footer under any group whose effect isn't obvious from its
 * title. Anything with more than two choices opens a sheet rather than pushing
 * a row of chips into the layout.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    /** The window's width, for the gates that depend on it. */
    windowWidth: Dp,
    signedIn: Boolean,
    account: Account?,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onAccountScrobbling: () -> Unit,
    onEqualizer: () -> Unit,
    onOpenReplay: () -> Unit,
    /** Opens [DriveBackupScreen], under Backup and Restore. */
    onDriveBackup: () -> Unit,
    onLyricsSources: () -> Unit,
    /** Opens the Home order and visibility editor. */
    onCustomizeHome: () -> Unit,
    onTranslationLanguage: () -> Unit,
    /** Opens the Claude API key alert (AI lyric translation), hosted by the activity above the tab bar. */
    onClaudeKey: () -> Unit = {},
    /** The Claude model, speech-level and literalness pickers, and the usage sheet — hosted the same way. */
    onClaudeModel: () -> Unit = {},
    onClaudeSpeech: () -> Unit = {},
    onClaudeMode: () -> Unit = {},
    onClaudeUsage: () -> Unit = {},
    onClaudeLog: () -> Unit = {},
    onSources: () -> Unit,
    onListenTogether: () -> Unit,
    onWearOs: () -> Unit,
    /** Opens [ConnectScreen]: the BitChord desktop app on the same network. */
    onConnect: () -> Unit = {},
    onSpotifyCanvasAuth: () -> Unit,
    onAppLanguage: () -> Unit,
    onEditSignatureApi: () -> Unit,
    /** Opens the app-wide proxy editor, under Network. */
    onEditProxy: () -> Unit = {},
    /**
     * Asks before [mode] is turned on: it hands volume to the DAC at full
     * scale. Shown in the app's frosted alert, which needs the app's blur.
     */
    onConfirmBitPerfect: (BitPerfectMode) -> Unit,
    /** Asks before a DAC with no settable volume may play at full scale. */
    onConfirmFixedVolume: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    /**
     * The category this page is, or null for the main page — which lists the
     * categories rather than their rows, until something is typed into its
     * search field.
     */
    section: SettingsCategory? = null,
    /** Opens one category as a page of its own. */
    onOpenSection: (SettingsCategory) -> Unit = {},
    /** Opens a choice with more options than its row can show, as a page. */
    onOpenChoice: (SettingsChoiceKind) -> Unit = {},
    /** KO: the help page's "take me there" buttons. */
    onGuideShortcut: (GuideShortcut, SettingsFocus?) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current

    val wifiQuality by AppSettings.audioQualityWifi.collectAsStateWithLifecycle()
    val cellularQuality by AppSettings.audioQualityCellular.collectAsStateWithLifecycle()
    val metered by AppSettings.meteredConnection.collectAsStateWithLifecycle()
    val crossfade by AppSettings.crossfadeSeconds.collectAsStateWithLifecycle()
    val smartFade by AppSettings.smartFadeEnabled.collectAsStateWithLifecycle()
    val hapticFeedback by AppSettings.hapticFeedbackEnabled.collectAsStateWithLifecycle()
    val automixModels by AutomixModels.state.collectAsStateWithLifecycle()
    val automixPerformance by AppSettings.automixPerformanceMode.collectAsStateWithLifecycle()
    val automixSameAlbum by AppSettings.automixSameAlbum.collectAsStateWithLifecycle()
    val skipSilence by AppSettings.skipSilence.collectAsStateWithLifecycle()
    val smartTrackBuffering by AppSettings.smartTrackBuffering.collectAsStateWithLifecycle()
    val sleepTimerFadeOut by AppSettings.sleepTimerFadeOut.collectAsStateWithLifecycle()
    val dolbyAtmos by AppSettings.dolbyAtmos.collectAsStateWithLifecycle()
    val directSourceStream by AppSettings.directSourceStream.collectAsStateWithLifecycle()
    // A property of the hardware, so it is read once rather than remembered
    // against a key that can never change — see [DeviceCodecs.playsDolbyAtmos],
    // which caches the codec-list walk for the life of the process.
    val dolbyAtmosSupported = DeviceCodecs.playsDolbyAtmos
    val spatialAudio by AppSettings.spatialAudio.collectAsStateWithLifecycle()
    val nerdStats by AppSettings.showNerdStats.collectAsStateWithLifecycle()
    val bestPart by AppSettings.showBestPart.collectAsStateWithLifecycle()
    val listenTogetherButton by AppSettings.showListenTogetherButton.collectAsStateWithLifecycle()
    val keepScreenOn by AppSettings.keepScreenOn.collectAsStateWithLifecycle()
    val lockScreenPlayer by AppSettings.lockScreenPlayer.collectAsStateWithLifecycle()
    val lockScreenWhenPaused by AppSettings.lockScreenWhenPaused.collectAsStateWithLifecycle()
    val lockScreenLargeClock by AppSettings.lockScreenLargeClock.collectAsStateWithLifecycle()
    val lockScreenAnimatedArtwork by AppSettings.lockScreenAnimatedArtwork.collectAsStateWithLifecycle()
    val lockScreenTallArtwork by AppSettings.lockScreenTallArtwork.collectAsStateWithLifecycle()
    val lockScreenQuickActions by AppSettings.lockScreenQuickActions.collectAsStateWithLifecycle()
    val lockScreenKeepAwake by AppSettings.lockScreenKeepAwake.collectAsStateWithLifecycle()
    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val disableBlendEffects by AppSettings.disableBlendEffects.collectAsStateWithLifecycle()
    val liquidGlass by AppSettings.liquidGlass.collectAsStateWithLifecycle()
    val glassPerformance by AppSettings.glassPerformance.collectAsStateWithLifecycle()
    val progressiveBlur by AppSettings.progressiveBlur.collectAsStateWithLifecycle()
    val liquidGlassSupported = isGlassSupported()
    val lyricsBlur by AppSettings.lyricsBlur.collectAsStateWithLifecycle()
    val animatedCanvas by AppSettings.animatedCanvas.collectAsStateWithLifecycle()
    val disableArtistVideo by AppSettings.disableArtistVideo.collectAsStateWithLifecycle()
    val canvasOverCellular by AppSettings.canvasOverCellular.collectAsStateWithLifecycle()
    val signatureApiEnabled by AppSettings.signatureApiEnabled.collectAsStateWithLifecycle()
    val signatureApiUrl by AppSettings.signatureApiUrl.collectAsStateWithLifecycle()
    val proxyEnabled by AppSettings.proxyEnabled.collectAsStateWithLifecycle()
    val proxyProtocol by AppSettings.proxyProtocol.collectAsStateWithLifecycle()
    val proxyHost by AppSettings.proxyHost.collectAsStateWithLifecycle()
    val proxyPort by AppSettings.proxyPort.collectAsStateWithLifecycle()
    val fullBleedArtwork by AppSettings.fullBleedArtwork.collectAsStateWithLifecycle()
    val portraitCoverArt by AppSettings.portraitCoverArt.collectAsStateWithLifecycle()
    val fullBleedDetailArtwork by AppSettings.fullBleedDetailArtwork.collectAsStateWithLifecycle()
    val showTotalDuration by AppSettings.showTotalDuration.collectAsStateWithLifecycle()
    val playerTheme by AppSettings.playerTheme.collectAsStateWithLifecycle()
    val syncedLyrics by AppSettings.syncedLyrics.collectAsStateWithLifecycle()
    val resumeOnHeadphones by AppSettings.resumeOnHeadphones.collectAsStateWithLifecycle()
    val keepDownloadTranslations by AppSettings.keepDownloadTranslations.collectAsStateWithLifecycle()
    val lockScreenLyrics by AppSettings.lockScreenLyrics.collectAsStateWithLifecycle()
    val floatingLyrics by AppSettings.floatingLyrics.collectAsStateWithLifecycle()
    val floatingLyricsLocked by AppSettings.floatingLyricsLocked.collectAsStateWithLifecycle()
    val claudeMonthlyCap by AppSettings.claudeMonthlyCap.collectAsStateWithLifecycle()
    val claudeSonnetStandIn by AppSettings.claudeSonnetStandIn.collectAsStateWithLifecycle()
    // Read again each time the sheet comes back to the front, which is how a
    // grant made in the system's own screen shows up here.
    val settingsLifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow
        .collectAsStateWithLifecycle()
    val canDrawOverlays = remember(settingsLifecycle) {
        com.music.bitchord.lockscreen.LockScreenLyrics.canShow(context)
    }
    val openOverlayPermission: () -> Unit = {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
    val hideLyricsPreview by AppSettings.hideLyricsPreview.collectAsStateWithLifecycle()
    val lyricsSources by AppSettings.lyricsSources.collectAsStateWithLifecycle()
    val translationLanguage by AppSettings.translationLanguage.collectAsStateWithLifecycle()
    val claudeTranslation by AppSettings.claudeTranslation.collectAsStateWithLifecycle()
    val aiProvider by AppSettings.aiProvider.collectAsStateWithLifecycle()
    val claudeApiKey by AppSettings.claudeApiKey.collectAsStateWithLifecycle()
    val geminiApiKey by AppSettings.geminiApiKey.collectAsStateWithLifecycle()
    val activeApiKey = activeAiKey(aiProvider, claudeApiKey, geminiApiKey)
    val geminiModel by AppSettings.geminiModel.collectAsStateWithLifecycle()
    val geminiFreeTier by AppSettings.geminiFreeTier.collectAsStateWithLifecycle()
    val geminiUsage by AppSettings.geminiUsage.collectAsStateWithLifecycle()
    val geminiTodayRequests by AppSettings.geminiTodayRequests.collectAsStateWithLifecycle()
    val claudeModel by AppSettings.claudeModel.collectAsStateWithLifecycle()
    val claudeSpeech by AppSettings.claudeSpeech.collectAsStateWithLifecycle()
    val claudeMode by AppSettings.claudeMode.collectAsStateWithLifecycle()
    val claudeUsage by AppSettings.claudeUsage.collectAsStateWithLifecycle()
    val claudeLog by com.music.bitchord.data.lyrics.ClaudeDiagnostics.entries.collectAsStateWithLifecycle()
    val aheadJobs by com.music.bitchord.download.TranslateAhead.jobs.collectAsStateWithLifecycle()
    val aheadIntro by AppSettings.translateAheadIntro.collectAsStateWithLifecycle()
    val keepClaudeTranslations by AppSettings.keepClaudeTranslations.collectAsStateWithLifecycle()
    val keptLimitMb by AppSettings.keptStoreLimitMb.collectAsStateWithLifecycle()
    val downloadTranslationsBatch by AppSettings.downloadTranslationsBatch.collectAsStateWithLifecycle()
    val askNotifications = com.music.bitchord.ui.components.rememberNotificationAsk()
    val aheadWatchHours by AppSettings.aheadWatchHours.collectAsStateWithLifecycle()
    val aheadWatches by com.music.bitchord.download.TranslateAhead.watches.collectAsStateWithLifecycle()
    val storageOpen by com.music.bitchord.ui.components.KoAlerts.storage.collectAsStateWithLifecycle()
    var storageUse by remember { mutableStateOf<com.music.bitchord.data.lyrics.LyricsTranslation.StorageUse?>(null) }
    // Measured again each time the storage page closes, since it can clear things.
    LaunchedEffect(storageOpen) {
        if (!storageOpen) storageUse = com.music.bitchord.data.lyrics.LyricsTranslation.storageUse()
    }
    val claudeKeyRejected by com.music.bitchord.data.lyrics.LyricsTranslation.claudeKeyRejected
        .collectAsStateWithLifecycle()
    val geminiKeyRejected by com.music.bitchord.data.lyrics.GeminiClient.keyRejected
        .collectAsStateWithLifecycle()
    val theme by AppSettings.themeMode.collectAsStateWithLifecycle()
    val appFont by AppSettings.appFont.collectAsStateWithLifecycle()
    val sessionId by AppSettings.audioSessionId.collectAsStateWithLifecycle()
    val outputPcmMode by AppSettings.outputPcmMode.collectAsStateWithLifecycle()
    val preferUsbDac by AppSettings.preferUsbDac.collectAsStateWithLifecycle()
    val bitPerfectMode by AppSettings.bitPerfectMode.collectAsStateWithLifecycle()
    val bitPerfectStatus by BitPerfectOutput.status.collectAsStateWithLifecycle()
    val bitPerfectReady by BitPerfectOutput.ready.collectAsStateWithLifecycle()
    val dacVolume by BitPerfectOutput.hardwareVolume.collectAsStateWithLifecycle()
    val usbAllowFixedVolume by AppSettings.usbAllowFixedVolume.collectAsStateWithLifecycle()
    val convertForLimitedDac by AppSettings.convertForLimitedDac.collectAsStateWithLifecycle()
    val loudnessNormalization by AppSettings.loudnessNormalization.collectAsStateWithLifecycle()
    val loudnessOffOnSpeaker by AppSettings.loudnessOffOnSpeaker.collectAsStateWithLifecycle()
    val outputStatus by AudioOutputStatus.current.collectAsStateWithLifecycle()
    val playingFormat by NerdStats.current.collectAsStateWithLifecycle()
    val playingDolbyAtmos = playingFormat?.isDolbyAtmos == true
    val cacheLimitBytes by AppSettings.audioCacheLimitBytes.collectAsStateWithLifecycle()
    val showCacheFolder by AppSettings.showCacheFolder.collectAsStateWithLifecycle()
    val downloadQuality by AppSettings.downloadQuality.collectAsStateWithLifecycle()
    val wifiOnlyDownloads by AppSettings.wifiOnlyDownloads.collectAsStateWithLifecycle()
    val exportDownloads by AppSettings.exportDownloads.collectAsStateWithLifecycle()
    val syncDownloadedPlaylists by AppSettings.syncDownloadedPlaylists.collectAsStateWithLifecycle()
    val downloadLikedSongs by AppSettings.downloadLikedSongs.collectAsStateWithLifecycle()
    val stopOnTaskRemoved by AppSettings.stopOnTaskRemoved.collectAsStateWithLifecycle()
    val hideVolumeBar by AppSettings.hideVolumeBar.collectAsStateWithLifecycle()
    val hidePlayerHandle by AppSettings.hidePlayerHandle.collectAsStateWithLifecycle()
    val hideStatusBarInPlayer by AppSettings.hideStatusBarInPlayer.collectAsStateWithLifecycle()
    val hideSongStatus by AppSettings.hideSongStatus.collectAsStateWithLifecycle()
    // KO: autoPlayOnBluetoothConnection row is hidden below; Griffin's resumeOnHeadphones supersedes it.
    val showQueueHistory by AppSettings.showQueueHistory.collectAsStateWithLifecycle()
    val swipeToPlayNext by AppSettings.swipeToPlayNext.collectAsStateWithLifecycle()
    val dontRepeatSuggestions by AppSettings.dontRepeatSuggestions.collectAsStateWithLifecycle()
    val preferMusicOnly by AppSettings.preferMusicOnly.collectAsStateWithLifecycle()
    val squareVideoThumbnails by AppSettings.squareVideoThumbnails.collectAsStateWithLifecycle()
    val hideRecents by AppSettings.hideRecents.collectAsStateWithLifecycle()
    val hideHomeVideos by AppSettings.hideHomeVideos.collectAsStateWithLifecycle()
    val hideTopPicks by AppSettings.hideTopPicks.collectAsStateWithLifecycle()
    val homeSpeedDial by AppSettings.homeSpeedDial.collectAsStateWithLifecycle()
    val hideHomeChips by AppSettings.hideHomeChips.collectAsStateWithLifecycle()
    val hideHomeMoods by AppSettings.hideHomeMoods.collectAsStateWithLifecycle()
    val smartVersionAlignment by AppSettings.smartVersionAlignment.collectAsStateWithLifecycle()
    val filterNonMusicAudio by AppSettings.filterNonMusicAudio.collectAsStateWithLifecycle()
    val localMusicFolderUri by AppSettings.localMusicFolderUri.collectAsStateWithLifecycle()
    val highPerformanceMode by AppSettings.highPerformanceMode.collectAsStateWithLifecycle()
    val performanceRefreshRate by AppSettings.performanceRefreshRate.collectAsStateWithLifecycle()
    val currentDisplay = LocalView.current.display
    val supportedRefreshRates = remember(currentDisplay) {
        currentDisplay.supportedPerformanceRefreshRates()
    }
    val selectedPerformanceRefreshRate = remember(currentDisplay, performanceRefreshRate) {
        currentDisplay.resolvePerformanceRefreshRate(performanceRefreshRate)
    }

    LaunchedEffect(selectedPerformanceRefreshRate, performanceRefreshRate) {
        if (selectedPerformanceRefreshRate != performanceRefreshRate) {
            AppSettings.setPerformanceRefreshRate(selectedPerformanceRefreshRate)
        }
    }

    // Scrobbling states
    val lastfmEnabled by AppSettings.lastfmEnabled.collectAsStateWithLifecycle()
    val lastfmUsername by AppSettings.lastfmUsername.collectAsStateWithLifecycle()
    val lastfmSessionKey by AppSettings.lastfmSessionKey.collectAsStateWithLifecycle()
    val lastfmScrobbleEnabled by AppSettings.lastfmScrobbleEnabled.collectAsStateWithLifecycle()
    val lastfmNowPlayingEnabled by AppSettings.lastfmNowPlaying.collectAsStateWithLifecycle()
    val scrobbleMinDuration by AppSettings.scrobbleMinDuration.collectAsStateWithLifecycle()
    val scrobbleDelayPercent by AppSettings.scrobbleDelayPercent.collectAsStateWithLifecycle()
    val scrobbleDelaySeconds by AppSettings.scrobbleDelaySeconds.collectAsStateWithLifecycle()
    val listenBrainzEnabled by AppSettings.listenBrainzEnabled.collectAsStateWithLifecycle()
    val listenBrainzToken by AppSettings.listenBrainzToken.collectAsStateWithLifecycle()

    val replayGenres by AppSettings.replayGenres.collectAsStateWithLifecycle()

    // Read here so the row can say "In a party · ABC123" rather than making
    // somebody open the screen to find out whether they are still in one.
    val party by ListenTogether.state.collectAsStateWithLifecycle()

    // Filters the rows below — see [SettingsSearch]. Blank shows everything,
    // exactly as if the field weren't there.
    // Saveable so a search survives a trip into one of the pages it found.
    var searchQuery by rememberSaveable { mutableStateOf("") }
    // What the last export or import did, shown on the row that did it rather
    // than as a toast: a backup is the one action here whose outcome nobody can
    // check by looking at the app afterwards. Held per direction, or an import's
    // result reports itself under the word "Export".
    var exportStatus by remember { mutableStateOf<String?>(null) }
    var importStatus by remember { mutableStateOf<String?>(null) }
    var confirmImport by remember { mutableStateOf(false) }
    var confirmClearSongCache by remember { mutableStateOf(false) }
    var confirmDeleteAutomixModel by remember { mutableStateOf(false) }
    var showPerformanceWarning by remember { mutableStateOf(false) }
    var showPerformanceConfirmation by remember { mutableStateOf(false) }
    val backupScope = rememberCoroutineScope()

    val batterySettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        showPerformanceConfirmation = true
    }
    val localMusicFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { folder ->
        if (folder == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                folder,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        AppSettings.setLocalMusicFolderUri(folder.toString())
    }

    /**
     * Both halves go through the system document picker rather than a path of
     * this app's own choosing. That is what puts the file somewhere the user can
     * actually find it — Drive, Files, a folder they already back up — and it
     * means neither direction needs a storage permission, since the grant
     * arrives with the document they picked.
     */
    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { target ->
        if (target == null) return@rememberLauncherForActivityResult
        backupScope.launch {
            exportStatus = Backup.exportTo(context, target).fold(
                onSuccess = { months ->
                    context.getString(R.string.export_succeeded, context.countOfMonths(months))
                },
                onFailure = {
                    context.getString(R.string.export_failed, it.message ?: context.getString(R.string.unknown_error))
                },
            )
        }
    }
    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { source ->
        if (source == null) return@rememberLauncherForActivityResult
        backupScope.launch {
            importStatus = Backup.importFrom(context, source).fold(
                onSuccess = {
                    context.getString(R.string.import_succeeded, context.countOfMonths(it.months), it.from)
                },
                onFailure = {
                    context.getString(R.string.import_failed, it.message ?: context.getString(R.string.unknown_error))
                },
            )
        }
    }
    // The Claude answers on this device, as one zip — see LyricsTranslation.backUpTranslations.
    val translationsBackUpPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { target ->
        if (target == null) return@rememberLauncherForActivityResult
        backupScope.launch {
            val count = runCatching {
                context.contentResolver.openOutputStream(target)?.use {
                    com.music.bitchord.data.lyrics.LyricsTranslation.backUpTranslations(it)
                }
            }.getOrNull()
            Toast.makeText(
                context,
                if (count == null) {
                    context.getString(R.string.translations_back_up_failed)
                } else {
                    context.getString(R.string.translations_back_up_done, count)
                },
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    val translationsRestorePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { source ->
        if (source == null) return@rememberLauncherForActivityResult
        backupScope.launch {
            val restored = runCatching {
                context.contentResolver.openInputStream(source)?.use {
                    com.music.bitchord.data.lyrics.LyricsTranslation.restoreTranslations(it)
                }
            }.getOrNull()
            Toast.makeText(
                context,
                if (restored == null) {
                    context.getString(R.string.translations_restore_failed)
                } else {
                    context.getString(R.string.translations_restore_done, restored.added, restored.skipped)
                },
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    var showListenBrainzTokenDialog by remember { mutableStateOf(false) }

    // Read off the main thread: PackageManager is an IPC to system_server and was
    // on the first frame of every Settings open.
    val version by produceState("1.0", context) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull()
        } ?: "1.0"
    }

    // Made fresh on every pass rather than remembered: it tallies the rows
    // that answered to the query, and that tally has to start from zero each
    // time the query changes.
    //
    // A category page shows all of its rows, so it searches for nothing. The
    // main page searches every category at once: typed into, it lays out the
    // rows that answer from all of them, as the single page Settings once was.
    val search = SettingsSearch(if (section == null) searchQuery else "", inPage = section != null)
    val searching = section == null && searchQuery.isNotBlank()
    fun shows(category: SettingsCategory) = section == category || searching
    // An asset read, so off the main thread too; the watch rows simply arrive a beat later.
    val watchAvailable by produceState(false, context) {
        value = withContext(Dispatchers.IO) { WatchInstaller.available(context) }
    }

    // What is left after a keystroke is a different list, and the offset the
    // last one was scrolled to means nothing in it.
    val scrollState = rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }
    var isFirstSearchComposition by remember { mutableStateOf(true) }
    LaunchedEffect(searchQuery) {
        if (isFirstSearchComposition) {
            // Skip the initial composition — on Activity recreation, and on
            // coming back from a page opened here: rememberSaveable already
            // restored the scroll position and the query it belongs to.
            isFirstSearchComposition = false
        } else {
            isFirstSearchComposition = false
            scrollState.scrollTo(0)
        }
    }

    // KO: a page's groups as chips to jump between, on the pages of several; see SettingsJumpChips.
    val jumpTargets = remember(section) { if (section?.sectioned == true) SettingsJumpTargets() else null }
    // KO: the row the guide sent someone to, scrolled to and shimmered; see SettingsSpotlight.
    val spotlightHost = remember(section) { section?.let { SettingsSpotlightHost(it) } }
    Box(modifier.fillMaxWidth().onGloballyPositioned { jumpTargets?.page = it; spotlightHost?.viewport = it }) {
    CompositionLocalProvider(LocalJumpTargets provides jumpTargets, LocalSettingsSpotlight provides spotlightHost) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(scrollState)
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(section?.title ?: R.string.settings))
        if (jumpTargets != null) SettingsJumpChipsInPage(jumpTargets, scrollState, contentPadding)
        if (section == null) {
            SearchField(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                onSubmit = {},
                placeholder = stringResource(R.string.settings_search_hint),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
            )

            SearchableSettingsGroup(search) {
                val accountTitle = stringResource(R.string.account_integrations)
                // What the row opens is the scrobbling screen, so the services it
                // signs into are worth typing at this field even though none of
                // them is named on the row itself.
                row(accountTitle, "scrobbling", "last.fm", "listenbrainz", "로그인", "보관함", "재생목록", "좋아요", "재생 기록", "기록 보내기") {
                    val avatarUrl = account?.thumbnailUrl?.takeIf { signedIn }
                    SettingsRow(
                        icon = SfIcons.Person,
                        iconContent = avatarUrl?.let { url ->
                            {
                                AsyncImage(
                                    model = url,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(ICON_SIZE).clip(CircleShape),
                                )
                            }
                        },
                        title = accountTitle,
                        subtitle = account?.email?.takeIf { it.isNotBlank() }
                            ?: stringResource(if (signedIn) R.string.signed_in else R.string.not_signed_in),
                        onClick = onAccountScrobbling,
                    )
                }
                // Sits with the account rather than with Playback: a party is up to
                // five signed-in people, and being signed in is the whole of what
                // the row needs before it will do anything.
                val listenTogetherTitle = stringResource(R.string.listen_together)
                row(listenTogetherTitle, "jam", "party", "sync", "friends", "방", "방 코드", "방장", "친구", "초대") {
                    SettingsRow(
                        icon = SfIcons.Groups,
                        title = listenTogetherTitle,
                        subtitle = party.code?.let {
                            stringResource(R.string.listen_together_in_party, it)
                        } ?: stringResource(R.string.listen_together_subtitle),
                        badge = party.members.size.takeIf { party.inParty && it > 1 }?.toString(),
                        onClick = onListenTogether,
                    )
                }
                // The other way to play with another device: your own PC, on
                // the same network, as Spotify Connect does it.
                val connectTitle = stringResource(R.string.connect_to_pc)
                row(connectTitle, "pc", "desktop", "computer", "laptop", "devices", "connect", "transfer", "휴대폰 연결", "휴대폰과 PC 연결", "기기", "페어링") {
                    ConnectSettingsRow(onClick = onConnect)
                }
            }

            SearchableSettingsGroup(search) {
                val helpTitle = stringResource(R.string.help_title)
                row(helpTitle, *HELP_SEARCH_WORDS) {
                    SettingsRow(
                        icon = SettingsCategory.HELP.icon,
                        title = helpTitle,
                        onClick = { onOpenSection(SettingsCategory.HELP) },
                    )
                }
            }

            // The row that used to sit at the top of this group was called
            // "Lossless / HQ Audio" and toggled `SourceRegistry.setModuleEnabled` —
            // it switched the *module source* on and off, not lossless. Sources
            // above lists that as the module's own row now. Lossless itself is no
            // longer a setting at all — see
            // [SourceResolver.requestForNow][com.music.bitchord.data.sources.SourceResolver.requestForNow].
            SearchableSettingsGroup(search, header = stringResource(R.string.audio_quality)) {
                val sourceTitle = stringResource(R.string.source)
                val sourceSubtitle = stringResource(R.string.sources_subtitle)
                row(sourceTitle, sourceSubtitle, "addon", "lossless", "애드온", "무손실", "음질 업그레이드", "tidal", "qobuz") {
                    SettingsRow(
                        icon = SfIcons.Extension,
                        title = sourceTitle,
                        subtitle = sourceSubtitle,
                        onClick = onSources,
                    )
                }
                // One line on purpose: it qualifies the row above rather than
                // being a setting of its own, so it reads as part of Sources.
                val directSourceTitle = stringResource(R.string.direct_source_stream)
                // Drawn like the animated-cover cellular line: no icon, no divider.
                row(directSourceTitle, "고음질", "무손실", "addon", "direct", "prefetch", "read-ahead", divided = false) {
                    // Off for the length of a party: holding every fetch until a
                    // track is about to play would leave this phone behind the
                    // others at each sync — see [DirectSourceGate.isActive].
                    SettingsSubRow(
                        title = directSourceTitle,
                        checked = directSourceStream && !party.inParty,
                        onCheckedChange = AppSettings::setDirectSourceStream,
                        subtitle = stringResource(R.string.direct_source_stream_in_party).takeIf { party.inParty },
                        enabled = !party.inParty,
                    )
                }
                val onWifiTitle = stringResource(R.string.on_wifi)
                row(onWifiTitle, "wi-fi", "streaming quality") {
                    SettingsRow(
                        icon = SfIcons.Wifi,
                        title = onWifiTitle,
                        badge = stringResource(R.string.in_use).takeIf { metered == false },
                        value = wifiQuality.localizedLabel(),
                        onClick = { onOpenChoice(SettingsChoiceKind.AUDIO_QUALITY_WIFI) },
                    )
                }
                val onMobileDataTitle = stringResource(R.string.on_mobile_data)
                row(onMobileDataTitle, "cellular", "streaming quality") {
                    SettingsRow(
                        icon = SfIcons.SignalCellularAlt,
                        title = onMobileDataTitle,
                        badge = stringResource(R.string.in_use).takeIf { metered == true },
                        value = cellularQuality.localizedLabel(),
                        onClick = { onOpenChoice(SettingsChoiceKind.AUDIO_QUALITY_CELLULAR) },
                    )
                }
                // Sits with the quality ceilings rather than with Playback: it
                // decides which version of a track gets fetched, the same question
                // the two rows above answer, and not how one is played back.
                //
                // Greyed rather than hidden where the device can't decode E-AC-3.
                // A missing row reads as a feature the app doesn't have; a disabled
                // one with a reason under it is the difference between "BitChord
                // has no Atmos" and "this phone has no Dolby decoder", and only the
                // second is true. The stored preference is left untouched either
                // way — see [AppSettings.dolbyAtmos].
                val dolbyAtmosTitle = stringResource(R.string.dolby_atmos)
                row(dolbyAtmosTitle, "surround", "e-ac-3") {
                    BypassedByBitPerfect(bitPerfectReady) {
                        SettingsRow(
                            iconPainter = painterResource(R.drawable.ic_dolby_atmos),
                            title = dolbyAtmosTitle,
                            subtitle = stringResource(
                                if (dolbyAtmosSupported) {
                                    R.string.dolby_atmos_subtitle
                                } else {
                                    R.string.dolby_atmos_unavailable
                                },
                            ),
                            enabled = dolbyAtmosSupported,
                            trailing = {
                                IosSwitch(
                                    checked = dolbyAtmos && dolbyAtmosSupported,
                                    onCheckedChange = AppSettings::setDolbyAtmos,
                                    enabled = dolbyAtmosSupported,
                                )
                            },
                            onClick = { AppSettings.setDolbyAtmos(!dolbyAtmos) },
                        )
                    }
                }
            }

            // The categories, each a page of its own — until there is a query,
            // when their rows answer here instead (below).
            if (!searching) {
                SettingsCategoryList(onOpen = onOpenSection)
                if (watchAvailable) {
                    SettingsGroup {
                        WearOsSettingsRow(onClick = onWearOs)
                    }
                }
            }
        }

        // KO: Settings in groups by what they are for; rows that are this build's own
        // carry a Griffin tag (see SettingsGroupScope.griffin). Search still finds each row.


        if (shows(SettingsCategory.PLAYBACK)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_sound),
            footer = stringResource(R.string.bit_perfect_bypassed_footer).takeIf { bitPerfectReady },
            headerInPage = true,
        ) {

            val outputPrecisionTitle = stringResource(R.string.output_precision)
            row(outputPrecisionTitle, "pcm", "bit depth", "sample rate", "dac") {
                SettingsRow(
                    icon = SfIcons.GraphicEq,
                    title = outputPrecisionTitle,
                    subtitle = buildString {
                        append(outputStatus.sink)
                        append(" · ")
                        append(outputStatus.deviceName)
                        (outputStatus.actualSampleRateHz ?: outputStatus.sampleRatesHz.firstOrNull())
                            ?.let { append(" · ${it / 1000.0} kHz") }
                        append(" · ")
                        append(AudioOutputStatus.encodingLabel(outputStatus))
                    },
                )
                SegmentedControl(
                    options = OutputPcmMode.entries.map(OutputPcmMode::label),
                    selectedIndex = OutputPcmMode.entries.indexOf(outputPcmMode),
                    onSelect = { AppSettings.setOutputPcmMode(OutputPcmMode.entries[it]) },
                    modifier = Modifier.padding(start = TEXT_INSET, end = ROW_INSET, bottom = 14.dp),
                )
            }
            val preferUsbDacTitle = stringResource(R.string.prefer_usb_dac)
            row(preferUsbDacTitle, "headphone", "output") {
                SettingsSubRow(
                    title = preferUsbDacTitle,
                    checked = preferUsbDac,
                    onCheckedChange = AppSettings::setPreferUsbDac,
                    badge = stringResource(R.string.connected).takeIf { outputStatus.isUsb },
                )
            }
            val bitPerfectTitle = stringResource(R.string.bit_perfect_output)
            row(bitPerfectTitle, "usb", "dac", "exclusive", "hi-res", "bitperfect") {
                // The mode and the device it names can both be long, so they
                // go under the title rather than beside it, where they left
                // the title and status no room.
                SettingsRow(
                    icon = SfIcons.Usb,
                    title = bitPerfectTitle,
                    subtitleContent = {
                        Column {
                            Text(
                                text = bitPerfectSubtitle(bitPerfectMode, bitPerfectStatus),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = bitPerfectMode.localizedLabel(),
                                modifier = Modifier.padding(top = 2.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                    onClick = { onOpenChoice(SettingsChoiceKind.BIT_PERFECT) },
                )
            }
            // The DAC's own attenuator: the only volume direct USB has, since
            // nothing upstream may scale a sample. It and the row after it
            // belong to Bit-perfect output, so neither is divided from it.
            dacVolume?.let { volume ->
                val dacVolumeTitle = stringResource(R.string.dac_volume)
                row(dacVolumeTitle, "volume", "usb", "dac", divided = false) {
                    SliderRow(
                        icon = SfIcons.VolumeUp,
                        title = dacVolumeTitle,
                        subtitle = stringResource(R.string.dac_volume_subtitle),
                        value = "%.1f dB".format(volume.currentDb),
                        sliderValue = volume.currentDb.toFloat(),
                        onSliderValue = { BitPerfectOutput.setHardwareVolume(it.toDouble()) },
                        valueRange = volume.minDb.toFloat()..volume.maxDb.toFloat(),
                        steps = 0,
                    )
                }
            }
            if (bitPerfectMode == BitPerfectMode.USB_DIRECT) {
                val fixedVolumeTitle = stringResource(R.string.usb_allow_fixed_volume)
                row(fixedVolumeTitle, "volume", "usb", "dac", divided = false) {
                    SettingsSubRow(
                        title = fixedVolumeTitle,
                        subtitle = stringResource(R.string.usb_allow_fixed_volume_subtitle),
                        checked = usbAllowFixedVolume,
                        onCheckedChange = { on ->
                            if (on) onConfirmFixedVolume() else AppSettings.setUsbAllowFixedVolume(false)
                        },
                    )
                }
            }
            if (bitPerfectMode != BitPerfectMode.OFF && bitPerfectMode.isSupported) {
                val convertTitle = stringResource(R.string.convert_for_limited_dac)
                row(convertTitle, "convert", "resample", "usb", "dac", "bitperfect", divided = false) {
                    SettingsSubRow(
                        title = convertTitle,
                        subtitle = stringResource(R.string.convert_for_limited_dac_subtitle),
                        checked = convertForLimitedDac,
                        onCheckedChange = AppSettings::setConvertForLimitedDac,
                    )
                }
            }
            val loudnessTitle = stringResource(R.string.loudness_normalization)
            row(loudnessTitle, "음량", "loudness", "volume", "normalize", "replaygain", "lufs") {
                BypassedByBitPerfect(bitPerfectReady) {
                    SettingsRow(
                        icon = SfIcons.VolumeUp,
                        title = loudnessTitle,
                        subtitle = stringResource(R.string.loudness_normalization_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = loudnessNormalization,
                                onCheckedChange = AppSettings::setLoudnessNormalization,
                            )
                        },
                        onClick = { AppSettings.setLoudnessNormalization(!loudnessNormalization) },
                    )
                }
            }
            val loudnessSpeakerTitle = stringResource(R.string.loudness_off_on_speaker)
            row(loudnessSpeakerTitle, "loudness", "speaker", "normalize") {
                BypassedByBitPerfect(bitPerfectReady) {
                    SettingsSubRow(
                        title = loudnessSpeakerTitle,
                        checked = loudnessOffOnSpeaker,
                        onCheckedChange = AppSettings::setLoudnessOffOnSpeaker,
                    )
                }
            }
            // Automix decides its own length from each pair of tracks —
            // tempo, key, structure — so it replaces the manual slider rather
            // than needing it set to anything first.
            if (!smartFade) {
                val crossfadeTitle = stringResource(R.string.crossfade)
                row(crossfadeTitle, "fade", "gapless") {
                    BypassedByBitPerfect(bitPerfectReady) {
                        SliderRow(
                            icon = SfIcons.Waves,
                            title = crossfadeTitle,
                            subtitle = stringResource(R.string.crossfade_subtitle),
                            value = if (crossfade == 0) stringResource(R.string.off) else "${crossfade}s",
                            sliderValue = crossfade.toFloat(),
                            onSliderValue = { AppSettings.setCrossfadeSeconds(it.roundToInt()) },
                            valueRange = 0f..12f,
                            steps = 11,
                        )
                    }
                }
            }
            val automixTitle = stringResource(R.string.automix)
            val artTransitionTitle = stringResource(R.string.automix_art_transition)
            val miniArtTransitionTitle = stringResource(R.string.automix_mini_art_transition)
            val automixSameAlbumTitle = stringResource(R.string.automix_same_album)
            row(
                automixTitle, "crossfade", "smart fade", "mix", "beta",
                automixSameAlbumTitle.takeIf { smartFade }, "album".takeIf { smartFade }, "gapless".takeIf { smartFade },
                artTransitionTitle.takeIf { smartFade }, miniArtTransitionTitle.takeIf { smartFade },
            ) {
                BypassedByBitPerfect(bitPerfectReady) {
                    SettingsRow(
                        icon = SfIcons.AutoAwesome,
                        title = automixTitle,
                        badge = stringResource(R.string.beta),
                        subtitle = stringResource(
                            if (smartFade) R.string.automix_enabled_subtitle else R.string.automix_disabled_subtitle,
                        ),
                        trailing = {
                            IosSwitch(
                                checked = smartFade,
                                onCheckedChange = AppSettings::setSmartFadeEnabled,
                            )
                        },
                        onClick = { AppSettings.setSmartFadeEnabled(!smartFade) },
                    )
                    if (smartFade) {
                        val artwork by AppSettings.autoMixArtwork.collectAsStateWithLifecycle()
                        SettingsSubRow(
                            title = automixSameAlbumTitle,
                            subtitle = stringResource(R.string.automix_same_album_subtitle),
                            checked = automixSameAlbum,
                            onCheckedChange = AppSettings::setAutomixSameAlbum,
                            enabled = !bitPerfectReady,
                            subtitleEndPadding = 12.dp,
                        )
                        SettingsSubRow(
                            title = artTransitionTitle,
                            subtitle = stringResource(R.string.automix_art_transition_subtitle),
                            checked = artwork.artTransition,
                            onCheckedChange = AppSettings::setAutoMixArtTransition,
                            enabled = !bitPerfectReady,
                            subtitleEndPadding = 12.dp,
                        )
                        SettingsSubRow(
                            title = miniArtTransitionTitle,
                            subtitle = stringResource(R.string.automix_mini_art_transition_subtitle),
                            checked = artwork.miniPlayerTransition,
                            onCheckedChange = AppSettings::setAutoMixMiniPlayerTransition,
                            enabled = !bitPerfectReady,
                            titleMaxLines = 2,
                            subtitleEndPadding = 12.dp,
                        )
                    }
                }
            }
            // Karaoke is opt-in while in beta: it works every song out on the phone as it
            // plays, which only a fast one keeps up with for all four stems (a slower one
            // finds the vocals alone), and it runs hot doing it. Turning it on says so
            // first; turning it off needs no warning.
            val karaokeTitle = stringResource(R.string.karaoke_setting)
            row(karaokeTitle, "보컬 소리 줄이기", "karaoke", "sing", "stems", "vocals", "beta") {
                val karaokeFeature by AppSettings.karaokeFeature.collectAsStateWithLifecycle()
                val karaokeUnsupported by com.music.bitchord.playback.karaoke.KaraokeDevice.unsupported
                    .collectAsStateWithLifecycle()
                val karaokeVocalsOnly by com.music.bitchord.playback.karaoke.KaraokeDevice.vocalsOnly
                    .collectAsStateWithLifecycle()
                val karaokeShortfalls by com.music.bitchord.playback.karaoke.KaraokeDevice.shortfalls
                    .collectAsStateWithLifecycle()
                val setKaraoke = { on: Boolean ->
                    if (on) KaraokeAlert.asking = true else AppSettings.setKaraokeFeature(false)
                }
                SettingsRow(
                    icon = SfIcons.MusicMicrophone,
                    title = karaokeTitle,
                    badge = stringResource(R.string.beta),
                    subtitle = stringResource(
                        when {
                            karaokeUnsupported -> R.string.karaoke_setting_unsupported
                            karaokeVocalsOnly -> R.string.karaoke_setting_vocals_only
                            else -> R.string.karaoke_setting_subtitle
                        },
                    ),
                    // On the vocals alone, every check the phone failed for the stems, with
                    // what it measured, under the line that says so.
                    subtitleContent = if (!karaokeUnsupported && karaokeVocalsOnly && karaokeShortfalls.isNotEmpty()) {
                        {
                            Column {
                                Text(
                                    text = stringResource(R.string.karaoke_setting_vocals_only),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                for (shortfall in karaokeShortfalls) {
                                    Text(
                                        text = "• " + karaokeShortfallText(shortfall),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        null
                    },
                    trailing = { IosSwitch(checked = karaokeFeature, onCheckedChange = setKaraoke) },
                    onClick = { setKaraoke(!karaokeFeature) },
                )
            }
            // The weights Automix and Karaoke run live outside the APK (see
            // AutomixModels): switching either on fetches its own, and this row
            // lets them be fetched ahead of time, retried after a failure, or
            // removed to free the space.
            val automixModelTitle = stringResource(R.string.automix_model)
            row(automixModelTitle, "automix", "karaoke", "model", "download", "storage", "free space") {
                val modelMb = (AutomixModels.totalBytes / 1_000_000).toInt()
                when (val model = automixModels) {
                    is AutomixModels.State.Downloading -> SettingsRow(
                        icon = SfIcons.Download,
                        title = automixModelTitle,
                        subtitle = stringResource(
                            R.string.automix_models_downloading,
                            modelMb,
                            (model.fraction * 100).toInt(),
                        ),
                    )
                    // The action sits under the description rather than on the
                    // right, where it squeezed the title and the text.
                    AutomixModels.State.Failed -> SettingsRow(
                        icon = SfIcons.Download,
                        title = automixModelTitle,
                        subtitleContent = {
                            SubtitleWithAction(
                                stringResource(R.string.automix_models_failed),
                                stringResource(R.string.retry),
                            )
                        },
                        onClick = AutomixModels::download,
                        trailing = {},
                    )
                    AutomixModels.State.Ready -> SettingsRow(
                        icon = SfIcons.Downloaded,
                        title = automixModelTitle,
                        subtitleContent = {
                            SubtitleWithAction(
                                stringResource(R.string.automix_model_ready, (AutomixModels.presentBytes / 1_000_000).toInt()),
                                stringResource(R.string.delete),
                                actionColor = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = { confirmDeleteAutomixModel = true },
                        trailing = {},
                    )
                    AutomixModels.State.Missing -> SettingsRow(
                        icon = SfIcons.Download,
                        title = automixModelTitle,
                        subtitleContent = {
                            SubtitleWithAction(
                                stringResource(R.string.automix_model_missing),
                                stringResource(R.string.automix_model_download, (AutomixModels.missingBytes / 1_000_000).toInt()),
                            )
                        },
                        onClick = AutomixModels::download,
                        trailing = {},
                    )
                }
            }
            val automixPerformanceTitle = stringResource(R.string.automix_performance)
            row(automixPerformanceTitle, "cpu", "battery") {
                BypassedByBitPerfect(bitPerfectReady) {
                    SettingsRow(
                        icon = SfIcons.Tune,
                        title = automixPerformanceTitle,
                        subtitle = stringResource(R.string.automix_performance_subtitle),
                        value = automixPerformance.localizedLabel(),
                        onClick = { onOpenChoice(SettingsChoiceKind.AUTOMIX_PERFORMANCE) },
                    )
                }
            }
            val skipSilenceTitle = stringResource(R.string.skip_silence)
            row(skipSilenceTitle, "silence") {
                BypassedByBitPerfect(bitPerfectReady) {
                    SettingsRow(
                        icon = SfIcons.VolumeOff,
                        title = skipSilenceTitle,
                        // Silence skipping is Media3's own processor, and
                        // `DefaultAudioSink.configure` appends that processor list
                        // only on its 16-bit branch — the float branch gets the
                        // format converter and nothing else. So on a float track
                        // this switch really does nothing, and the row says so
                        // rather than letting someone toggle it and wonder. The
                        // equaliser is unaffected: it runs upstream of that sink.
                        subtitle = if (outputStatus.actualEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            stringResource(R.string.skip_silence_float_subtitle)
                        } else {
                            stringResource(R.string.skip_silence_subtitle)
                        },
                        trailing = {
                            IosSwitch(
                                checked = skipSilence,
                                onCheckedChange = AppSettings::setSkipSilence,
                            )
                        },
                        onClick = { AppSettings.setSkipSilence(!skipSilence) },
                    )
                }
            }
            val smartTrackBufferingTitle = stringResource(R.string.smart_track_buffering)
            row(smartTrackBufferingTitle, "buffer", "buffering", "offline", "download", "network", "storage") {
                SettingsRow(
                    icon = SfIcons.Download,
                    title = smartTrackBufferingTitle,
                    subtitle = stringResource(R.string.smart_track_buffering_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = smartTrackBuffering,
                            onCheckedChange = AppSettings::setSmartTrackBuffering,
                        )
                    },
                    onClick = { AppSettings.setSmartTrackBuffering(!smartTrackBuffering) },
                )
            }
            val hapticFeedbackTitle = stringResource(R.string.haptic_feedback)
            row(hapticFeedbackTitle, "haptic", "vibration", "feedback", "touch", "watch") {
                SettingsRow(
                    icon = SfIcons.SmartButton,
                    title = hapticFeedbackTitle,
                    subtitle = stringResource(R.string.haptic_feedback_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = hapticFeedback,
                            onCheckedChange = AppSettings::setHapticFeedbackEnabled,
                        )
                    },
                    onClick = { AppSettings.setHapticFeedbackEnabled(!hapticFeedback) },
                )
            }
            val sleepTimerFadeOutTitle = stringResource(R.string.sleep_timer_fade_out)
            row(sleepTimerFadeOutTitle, "취침 타이머", "sleep", "timer", "fade") {
                SettingsRow(
                    icon = SfIcons.SleepTimer,
                    title = sleepTimerFadeOutTitle,
                    subtitle = stringResource(R.string.sleep_timer_fade_out_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = sleepTimerFadeOut,
                            onCheckedChange = AppSettings::setSleepTimerFadeOut,
                        )
                    },
                    onClick = { AppSettings.setSleepTimerFadeOut(!sleepTimerFadeOut) },
                )
            }
            // KO: hidden — Griffin's resumeOnHeadphones (이어폰 연결 시 이어서 재생) is a strict superset
            // (Bluetooth + wired + 1.2s settle + call guard + 30-min window). AppSettings & PlaybackService stay intact.
            val spatialAudioTitle = stringResource(R.string.spatial_audio)
            row(spatialAudioTitle, "surround", "3d") {
                BypassedByBitPerfect(bitPerfectReady) {
                    SettingsRow(
                        icon = SfIcons.SurroundSound,
                        title = spatialAudioTitle,
                        // Widening a JOC stream would fight the object-based mix
                        // Dolby has already spatialized, so the service holds this
                        // off for the duration of an Atmos track — see
                        // `PlaybackService.applySpatialAudioEnabled`. Said on the
                        // row because the switch stays where the listener left it,
                        // and a switch reading "on" over an effect that is not
                        // running is the same silent lie the equaliser screen used
                        // to tell.
                        subtitle = if (playingDolbyAtmos) {
                            stringResource(R.string.spatial_audio_atmos_subtitle)
                        } else {
                            stringResource(R.string.spatial_audio_subtitle)
                        },
                        trailing = {
                            IosSwitch(
                                checked = spatialAudio,
                                onCheckedChange = AppSettings::setSpatialAudio,
                            )
                        },
                        onClick = { AppSettings.setSpatialAudio(!spatialAudio) },
                    )
                }
            }
            // The system panel is not listed here as well. A device with a
            // Dolby or Dirac panel has something BitChord cannot reproduce and
            // keeps its row — but one level in, at the foot of the equaliser
            // screen, rather than as a second equaliser entry alongside ours.
            val equalizerTitle = stringResource(R.string.equalizer)
            row(equalizerTitle, "eq", "bass", "treble") {
                BypassedByBitPerfect(bitPerfectReady) {
                    SettingsRow(
                        icon = SfIcons.Tune,
                        title = equalizerTitle,
                        subtitle = stringResource(R.string.equalizer_subtitle),
                        onClick = onEqualizer,
                    )
                }
            }
        }

        // KO: 무손실 재생 — Tidal/Qobuz auto verify, read-ahead and wait-for-lossless.
        if (shows(SettingsCategory.PLAYBACK)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_lossless_playback),
            footer = stringResource(R.string.lossless_switch_notice_playback),
            headerInPage = true,
        ) {
            griffin { losslessPlaybackRows(askNotifications) }
        }

        if (shows(SettingsCategory.PLAYBACK)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_playback_behavior),
            headerInPage = true,
        ) {
            griffin {

                val resumeOnHeadphonesTitle = stringResource(R.string.resume_on_headphones)
                row(resumeOnHeadphonesTitle, "headphones", "earbuds", "bluetooth", "resume", "이어폰") {
                    SettingsRow(
                        icon = SfIcons.Bluetooth,
                        title = resumeOnHeadphonesTitle,
                        subtitle = stringResource(R.string.resume_on_headphones_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = resumeOnHeadphones,
                                onCheckedChange = AppSettings::setResumeOnHeadphones,
                            )
                        },
                        onClick = { AppSettings.setResumeOnHeadphones(!resumeOnHeadphones) },
                    )
                }
            }
            griffin {
                // KO: the volume bar sets the app's own level.
                val independentVolumeTitle = stringResource(R.string.ko_independent_volume)
                row(independentVolumeTitle, "volume", "media volume", "볼륨", "음량", "소리") {
                    val independentVolume by AppSettings.independentVolume.collectAsStateWithLifecycle()
                    SettingsRow(
                        icon = SfIcons.VolumeUp,
                        title = independentVolumeTitle,
                        subtitle = stringResource(R.string.ko_independent_volume_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = independentVolume,
                                onCheckedChange = AppSettings::setIndependentVolume,
                            )
                        },
                        onClick = { AppSettings.setIndependentVolume(!independentVolume) },
                    )
                }
            }
            val stopMusicOnCloseTitle = stringResource(R.string.stop_music_on_close)
            row(stopMusicOnCloseTitle, "notification", "background") {
                SettingsRow(
                    icon = SfIcons.MusicOff,
                    title = stopMusicOnCloseTitle,
                    subtitle = stringResource(R.string.stop_music_on_close_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = stopOnTaskRemoved,
                            onCheckedChange = AppSettings::setStopOnTaskRemoved,
                        )
                    },
                    onClick = { AppSettings.setStopOnTaskRemoved(!stopOnTaskRemoved) },
                )
            }
            val playNextOnSwipeTitle = stringResource(R.string.play_next_on_swipe)
            row(playNextOnSwipeTitle, "swipe", "queue", "다음 곡 목록") {
                SettingsRow(
                    icon = SfIcons.PlaylistPlay,
                    title = playNextOnSwipeTitle,
                    subtitle = if (swipeToPlayNext) {
                        stringResource(R.string.swipe_plays_next)
                    } else {
                        stringResource(R.string.swipe_adds_to_queue)
                    },
                    trailing = {
                        IosSwitch(
                            checked = swipeToPlayNext,
                            onCheckedChange = AppSettings::setSwipeToPlayNext,
                        )
                    },
                    onClick = { AppSettings.setSwipeToPlayNext(!swipeToPlayNext) },
                )
            }
            val dontRepeatSongsTitle = stringResource(R.string.dont_repeat_songs)
            row(dontRepeatSongsTitle, "radio", "suggestions") {
                SettingsRow(
                    icon = SfIcons.History,
                    title = dontRepeatSongsTitle,
                    subtitle = stringResource(R.string.dont_repeat_songs_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = dontRepeatSuggestions,
                            onCheckedChange = AppSettings::setDontRepeatSuggestions,
                        )
                    },
                    onClick = { AppSettings.setDontRepeatSuggestions(!dontRepeatSuggestions) },
                )
            }
            val smartAlignmentTitle = stringResource(R.string.smart_version_alignment)
            row(smartAlignmentTitle, "alignment", "sync", "waveform", "video", "audio", "skit", "intro") {
                SettingsRow(
                    icon = SfIcons.GraphicEq,
                    title = smartAlignmentTitle,
                    subtitle = stringResource(R.string.smart_version_alignment_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = smartVersionAlignment,
                            onCheckedChange = AppSettings::setSmartVersionAlignment,
                        )
                    },
                    onClick = { AppSettings.setSmartVersionAlignment(!smartVersionAlignment) },
                )
            }
            val bestPartTitle = stringResource(R.string.show_best_part)
            row(bestPartTitle, "best part", "chorus", "skip", "replayed", "highlight") {
                SettingsRow(
                    icon = SfIcons.MusicNote,
                    title = bestPartTitle,
                    subtitle = stringResource(R.string.show_best_part_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = bestPart,
                            onCheckedChange = AppSettings::setShowBestPart,
                        )
                    },
                    onClick = { AppSettings.setShowBestPart(!bestPart) },
                )
            }
        }

        if (shows(SettingsCategory.PLAYBACK)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_queue),
            headerInPage = true,
            groupFocus = SettingsFocus.QUEUE_GROUP,
        ) {
            griffin {

                val radioFreshTitle = stringResource(R.string.radio_fresh)
                row(radioFreshTitle, "radio", "autoplay", "new", "heard", "라디오", "자동 재생", "새 곡", "들은 곡", focus = SettingsFocus.RADIO_FRESH) {
                    com.music.bitchord.ui.components.RadioFreshRows(radioFreshTitle)
                }
                // Both ask whichever AI is chosen, so its key is the one that counts.
                if (activeApiKey.isNotBlank()) {
                    val spotifyMatchTitle = stringResource(R.string.spotify_claude_match)
                    row(spotifyMatchTitle, "claude", "gemini", "spotify", "match", "스포티파이", "찾기", "매칭") {
                        com.music.bitchord.ui.components.SpotifyClaudeMatchRow(spotifyMatchTitle)
                    }
                    val queueTidyTitle = stringResource(R.string.queue_tidy_auto)
                    row(queueTidyTitle, "claude", "gemini", "queue", "radio", "duplicate", "다음 곡 목록", "라디오", "중복", "겹친", "정리", focus = SettingsFocus.QUEUE_TIDY_AUTO) {
                        com.music.bitchord.ui.components.QueueTidyAutoRow(queueTidyTitle)
                    }
                }
            }
        }

        if (shows(SettingsCategory.LYRICS)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_lyrics_display),
            headerInPage = true,
            groupFocus = SettingsFocus.LYRICS_DISPLAY_GROUP,
        ) {
            // This row replaced the old "Synced lyrics" switch, which is still
            // the setting that turns the lookup itself off. Someone who switched
            // that off before the change would be left without lyrics and no
            // row to bring them back, so the line counts as hidden while
            // either is set, and showing it turns lyrics back on too.
            val lyricsHidden = hideLyricsPreview || !syncedLyrics
            val setLyricsHidden: (Boolean) -> Unit = { hide ->
                AppSettings.setHideLyricsPreview(hide)
                if (!hide && !syncedLyrics) AppSettings.setSyncedLyrics(true)
            }
            val hideLyricsTitle = stringResource(R.string.hide_lyrics_preview)
            row(hideLyricsTitle, "lyrics", "hide", "preview", "synced", "translation", "lrclib") {
                SettingsRow(
                    icon = SfIcons.VisibilityOff,
                    title = hideLyricsTitle,
                    subtitle = stringResource(R.string.hide_lyrics_preview_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = lyricsHidden,
                            onCheckedChange = setLyricsHidden,
                        )
                    },
                    onClick = { setLyricsHidden(!lyricsHidden) },
                )
            }
            // Nothing to choose between while the feature is off, and the
            // sources are third-party services being reached on the user's
            // connection — which is the part worth being able to narrow.
            if (syncedLyrics) {
                val lyricsBlurTitle = stringResource(R.string.blur_unfocused_lyrics)
                row(lyricsBlurTitle, "lyrics", "blur") {
                    SettingsRow(
                        icon = SfIcons.BlurOn,
                        title = lyricsBlurTitle,
                        subtitle = stringResource(R.string.blur_unfocused_lyrics_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lyricsBlur,
                                onCheckedChange = AppSettings::setLyricsBlur,
                            )
                        },
                        onClick = { AppSettings.setLyricsBlur(!lyricsBlur) },
                    )
                }
                val lyricsSubSizeTitle = stringResource(R.string.lyrics_sub_size)
                griffin {
                    row(lyricsSubSizeTitle, "lyrics", "translation", "pronunciation", "size", "번역", "발음", "글자", "크기") {
                        com.music.bitchord.ui.components.LyricsSubSizeRow(lyricsSubSizeTitle)
                    }
                }
                val lyricsSourcesTitle = stringResource(R.string.lyrics_sources)
                row(lyricsSourcesTitle, "가사와 AI 번역", "글자마다", "lyrics", "lrclib", focus = SettingsFocus.LYRICS_SOURCES) {
                    SettingsRow(
                        icon = SfIcons.Language,
                        title = lyricsSourcesTitle,
                        subtitle = lyricsSources
                            .sortedBy { it.ordinal }
                            .joinToString(", ") { it.label }
                            .ifEmpty { stringResource(R.string.no_lyrics_sources_enabled) },
                        trailing = { Chevron() },
                        onClick = onLyricsSources,
                    )
                }
                val translationLanguageTitle = stringResource(R.string.translation_language)
                row(translationLanguageTitle, "lyrics", "translate") {
                    SettingsRow(
                        icon = SfIcons.Translate,
                        title = translationLanguageTitle,
                        subtitle = if (translationLanguage.isBlank()) {
                            stringResource(R.string.translation_language_subtitle)
                        } else {
                            translationLanguageName(
                                translationLanguage,
                                AppCompatDelegate.getApplicationLocales().get(0) ?: Locale.getDefault(),
                            )
                        },
                        trailing = { Chevron() },
                        onClick = onTranslationLanguage,
                    )
                }
            }
        }

        if (shows(SettingsCategory.LYRICS)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_lyrics_anywhere),
            headerInPage = true,
        ) {
            griffin {
                val floatingLyricsTitle = stringResource(R.string.floating_lyrics)
                row(floatingLyricsTitle, "lyrics", "floating", "overlay", "플로팅", "가사", focus = SettingsFocus.FLOATING_LYRICS) {
                    SettingsRow(
                        icon = SfIcons.Translate,
                        title = floatingLyricsTitle,
                        subtitle = stringResource(
                            if (floatingLyrics && !canDrawOverlays) {
                                R.string.lock_screen_lyrics_needs_permission
                            } else {
                                R.string.floating_lyrics_subtitle
                            },
                        ),
                        trailing = {
                            IosSwitch(
                                checked = floatingLyrics && canDrawOverlays,
                                onCheckedChange = { on ->
                                    // Pressed again under the notice below: straight to where it is allowed.
                                    if (on && floatingLyrics && !canDrawOverlays) openOverlayPermission()
                                    AppSettings.setFloatingLyrics(on)
                                },
                            )
                        },
                        onClick = {
                            if (floatingLyrics && !canDrawOverlays) {
                                openOverlayPermission()
                            } else {
                                AppSettings.setFloatingLyrics(!floatingLyrics)
                            }
                        },
                    )
                    // The bar shows nothing until the system allows it, so this stays until then.
                    if (floatingLyrics && !canDrawOverlays) {
                        com.music.bitchord.ui.components.GuideTipCard(
                            title = stringResource(R.string.tip_floating_title),
                            body = stringResource(R.string.tip_floating_text),
                            button = stringResource(R.string.tip_floating_open),
                            onButton = openOverlayPermission,
                        )
                    }
                }
                if (floatingLyrics) {
                    val floatingLyricsLockedTitle = stringResource(R.string.floating_lyrics_locked)
                    row(floatingLyricsLockedTitle, "lyrics", "floating", "lock", "플로팅", "고정") {
                        SettingsRow(
                            icon = SfIcons.Lock,
                            title = floatingLyricsLockedTitle,
                            subtitle = stringResource(R.string.floating_lyrics_locked_subtitle),
                            trailing = {
                                IosSwitch(
                                    checked = floatingLyricsLocked,
                                    onCheckedChange = AppSettings::setFloatingLyricsLocked,
                                )
                            },
                            onClick = { AppSettings.setFloatingLyricsLocked(!floatingLyricsLocked) },
                        )
                    }
                    val floatingSettingsTitle = stringResource(R.string.floating_settings)
                    row(
                        floatingSettingsTitle, "lyrics", "floating", "size", "font", "opacity", "background", "translation",
                        "outline", "shadow", "color", "sync", "offset", "position", "next line",
                        "플로팅", "가사 시간 맞추기", "글자", "크기", "투명", "배경", "번역", "테두리", "그림자", "색", "싱크", "위치", "다음 줄",
                    ) {
                        SettingsRow(
                            icon = SfIcons.Translate,
                            title = floatingSettingsTitle,
                            subtitleContent = { com.music.bitchord.ui.components.FloatingSettingsSubtitle() },
                            trailing = { Chevron() },
                            onClick = { com.music.bitchord.ui.components.KoAlerts.floatingSettings.value = true },
                        )
                    }
                }
            }
            griffin {
                val lockScreenLyricsTitle = stringResource(R.string.lock_screen_lyrics)
                row(lockScreenLyricsTitle, "lyrics", "lock screen", "lockscreen", "잠금", "가사") {
                    SettingsRow(
                        icon = SfIcons.Lock,
                        title = lockScreenLyricsTitle,
                        subtitle = stringResource(
                            if (lockScreenLyrics && !canDrawOverlays) {
                                R.string.lock_screen_lyrics_needs_permission
                            } else {
                                R.string.lock_screen_lyrics_subtitle
                            },
                        ) + if (lockScreenPlayer) "\n" + stringResource(R.string.lock_screen_lyrics_replaces_player) else "",
                        trailing = {
                            IosSwitch(
                                checked = lockScreenLyrics && canDrawOverlays,
                                onCheckedChange = { on ->
                                    AppSettings.setLockScreenLyrics(on)
                                    if (on && !canDrawOverlays) openOverlayPermission()
                                },
                            )
                        },
                        onClick = {
                            if (lockScreenLyrics && !canDrawOverlays) {
                                openOverlayPermission()
                            } else {
                                val on = !lockScreenLyrics
                                AppSettings.setLockScreenLyrics(on)
                                if (on && !canDrawOverlays) openOverlayPermission()
                            }
                        },
                    )
                }
            }
            griffin {
                val bluetoothLyricsTitle = stringResource(R.string.bluetooth_lyrics)
                row(bluetoothLyricsTitle, "lyrics", "bluetooth", "car", "블루투스", "차량", "자동차", "가사", focus = SettingsFocus.BLUETOOTH_LYRICS) {
                    com.music.bitchord.ui.components.BluetoothLyricsRows(bluetoothLyricsTitle)
                }
                autoTranslationRow()
            }
        }

        // The AI lyrics page: single-choice provider (Claude or Gemini), keeping both API keys independently.
        val isGeminiProvider = aiProvider == com.music.bitchord.data.lyrics.AiProviderId.GEMINI
        if (shows(SettingsCategory.KO_FEATURES)) SearchableSettingsGroup(
            search,
            header = stringResource(if (isGeminiProvider) R.string.ko_features_gemini else R.string.ko_features_claude),
            footer = stringResource(if (isGeminiProvider) R.string.ko_features_gemini_footer else R.string.ko_features_claude_footer),
            headerInPage = true,
        ) {
            griffin {
                val aiProviderTitle = stringResource(R.string.ai_provider)
                row(aiProviderTitle, "노래 해석", "API 키", "ai", "provider", "claude", "gemini", "제공자", "번역") {
                    com.music.bitchord.ui.components.AiProviderSelectorRow(aiProviderTitle)
                }

                if (isGeminiProvider) {
                    val geminiTranslationTitle = stringResource(R.string.gemini_translation)
                    row(geminiTranslationTitle, "lyrics", "translate", "gemini", "google", "ai", focus = SettingsFocus.CLAUDE_TRANSLATION) {
                        SettingsRow(
                            icon = SfIcons.AutoAwesome,
                            title = geminiTranslationTitle,
                            subtitle = stringResource(
                                when {
                                    geminiApiKey.isBlank() -> R.string.gemini_translation_subtitle_missing
                                    geminiKeyRejected -> R.string.gemini_translation_subtitle_rejected
                                    else -> R.string.gemini_translation_subtitle_ready
                                },
                            ) + if (geminiApiKey.length >= 8) " (••••${geminiApiKey.takeLast(4)})" else "",
                            trailing = {
                                IosSwitch(
                                    checked = claudeTranslation && geminiApiKey.isNotBlank(),
                                    onCheckedChange = { on ->
                                        if (on && geminiApiKey.isBlank()) com.music.bitchord.ui.components.KoAlerts.geminiKey.value = true
                                        else AppSettings.setClaudeTranslation(on)
                                    },
                                )
                            },
                            onClick = { com.music.bitchord.ui.components.KoAlerts.geminiKey.value = true },
                        )
                    }
                    if (geminiKeyRejected && geminiApiKey.isNotBlank()) {
                        val recheckTitle = stringResource(R.string.gemini_key_recheck)
                        row(recheckTitle, "gemini", "key", "다시", "확인") {
                            com.music.bitchord.ui.components.GeminiKeyRecheckRow(recheckTitle)
                        }
                    }
                    if (geminiApiKey.isNotBlank()) {
                        val geminiModelTitle = stringResource(R.string.gemini_model)
                        row(geminiModelTitle, "gemini", "model", "flash", "lite", "helium", "neon", "ai") {
                            SettingsRow(
                                icon = SfIcons.AutoAwesome,
                                title = geminiModelTitle,
                                subtitle = stringResource(geminiModelLabelRes(geminiModel)),
                                trailing = { Chevron() },
                                onClick = { com.music.bitchord.ui.components.KoAlerts.geminiModel.value = true },
                            )
                        }
                        val geminiFreeTierTitle = stringResource(R.string.gemini_free_tier)
                        row(geminiFreeTierTitle, "gemini", "free", "tier", "무료", "요청", "한도") {
                            com.music.bitchord.ui.components.GeminiFreeTierRow(geminiFreeTierTitle)
                        }
                    }
                } else {
                    val claudeTranslationTitle = stringResource(R.string.claude_translation)
                    row(claudeTranslationTitle, "lyrics", "translate", "claude", "anthropic", "ai", focus = SettingsFocus.CLAUDE_TRANSLATION) {
                        SettingsRow(
                            icon = SfIcons.AutoAwesome,
                            title = claudeTranslationTitle,
                            subtitle = stringResource(
                                when {
                                    claudeApiKey.isBlank() -> R.string.claude_translation_subtitle_missing
                                    claudeKeyRejected -> R.string.claude_translation_subtitle_rejected
                                    else -> R.string.claude_translation_subtitle_ready
                                },
                            ) + if (claudeApiKey.length >= 8) " (••••${claudeApiKey.takeLast(4)})" else "",
                            trailing = {
                                IosSwitch(
                                    checked = claudeTranslation && claudeApiKey.isNotBlank(),
                                    onCheckedChange = { on ->
                                        if (on && claudeApiKey.isBlank()) onClaudeKey()
                                        else AppSettings.setClaudeTranslation(on)
                                    },
                                )
                            },
                            onClick = onClaudeKey,
                        )
                    }
                    if (claudeKeyRejected && claudeApiKey.isNotBlank()) {
                        val recheckTitle = stringResource(R.string.claude_key_recheck)
                        row(recheckTitle, "claude", "key", "credit", "다시", "확인", "크레딧", "충전") {
                            com.music.bitchord.ui.components.ClaudeKeyRecheckRow(recheckTitle)
                        }
                    }
                    if (claudeApiKey.isNotBlank()) {
                        val claudeModelTitle = stringResource(R.string.claude_model)
                        row(claudeModelTitle, "claude", "model", "haiku", "sonnet", "ai") {
                            SettingsRow(
                                icon = SfIcons.AutoAwesome,
                                title = claudeModelTitle,
                                subtitle = stringResource(claudeModelLabelRes(claudeModel)),
                                trailing = { Chevron() },
                                onClick = onClaudeModel,
                            )
                        }
                    }
                }
                if (activeApiKey.isNotBlank()) {
                    val claudeSpeechTitle = stringResource(R.string.claude_speech)
                    row(claudeSpeechTitle, "claude", "gemini", "translate", "style", "반말", "존댓말", "말투") {
                        SettingsRow(
                            icon = SfIcons.Translate,
                            title = claudeSpeechTitle,
                            subtitle = stringResource(claudeSpeechLabelRes(claudeSpeech)),
                            trailing = { Chevron() },
                            onClick = onClaudeSpeech,
                        )
                    }
                    val claudeModeTitle = stringResource(R.string.claude_mode)
                    row(claudeModeTitle, "claude", "gemini", "translate", "style", "literal", "직역", "의역") {
                        SettingsRow(
                            icon = SfIcons.Pencil,
                            title = claudeModeTitle,
                            subtitle = stringResource(claudeModeLabelRes(claudeMode)),
                            trailing = { Chevron() },
                            onClick = onClaudeMode,
                        )
                    }
                    val lyricsAdvancedTitle = stringResource(R.string.lyrics_advanced)
                    row(
                        lyricsAdvancedTitle, "claude", "gemini", "pronunciation", "romanize", "reading", "instructions", "prompt",
                        "발음", "독음", "로마자", "지시문", "프롬프트", "번역 규칙",
                    ) {
                        SettingsRow(
                            icon = SfIcons.Notes,
                            title = lyricsAdvancedTitle,
                            subtitleContent = { com.music.bitchord.ui.components.LyricsAdvancedSubtitle() },
                            trailing = { Chevron() },
                            onClick = { com.music.bitchord.ui.components.KoAlerts.lyricsAdvanced.value = true },
                        )
                    }
                    if (!isGeminiProvider) {
                        val claudeSonnetStandInTitle = stringResource(R.string.claude_sonnet_stand_in)
                        row(claudeSonnetStandInTitle, "claude", "sonnet", "haiku", "refusal", "거절", "다시 시도") {
                            SettingsRow(
                                icon = SfIcons.AutoAwesome,
                                title = claudeSonnetStandInTitle,
                                subtitle = stringResource(R.string.claude_sonnet_stand_in_subtitle),
                                trailing = {
                                    IosSwitch(
                                        checked = claudeSonnetStandIn,
                                        onCheckedChange = AppSettings::setClaudeSonnetStandIn,
                                    )
                                },
                                onClick = { AppSettings.setClaudeSonnetStandIn(!claudeSonnetStandIn) },
                            )
                        }
                    }
                }
            }
        }

        if (shows(SettingsCategory.KO_FEATURES) && activeApiKey.isNotBlank()) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_background),
            headerInPage = true,
        ) {
            griffin {

                val songBackgroundTitle = stringResource(R.string.song_background)
                row(songBackgroundTitle, "claude", "gemini", "background", "web", "search", "배경", "검색", "나무위키") {
                    com.music.bitchord.ui.components.SongBackgroundRows(songBackgroundTitle)
                }
            }
        }

        if (shows(SettingsCategory.KO_FEATURES) && !isGeminiProvider && claudeApiKey.isNotBlank()) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_ahead),
            headerInPage = true,
        ) {
            griffin {

                val aheadLogTitle = stringResource(R.string.translate_ahead_log)
                row(aheadLogTitle, "claude", "batch", "translate", "ahead", "playlist", "log", "미리", "번역", "기록", "재생목록") {
                    SettingsRow(
                        icon = SfIcons.History,
                        title = aheadLogTitle,
                        subtitle = if (aheadJobs.isEmpty()) {
                            stringResource(R.string.translate_ahead_log_empty)
                        } else {
                            stringResource(
                                R.string.translate_ahead_log_subtitle,
                                aheadJobs.size,
                                aheadJobs.count { it.active },
                            )
                        },
                        trailing = { Chevron() },
                        onClick = { com.music.bitchord.ui.components.KoAlerts.aheadLog.value = true },
                    )
                }
            }
            griffin {
                val watchIntervalTitle = stringResource(R.string.translate_ahead_watch_interval)
                row(watchIntervalTitle, "claude", "batch", "playlist", "new", "watch", "미리", "새 곡", "확인", "주기") {
                    SettingsRow(
                        icon = SfIcons.Clock,
                        title = watchIntervalTitle,
                        subtitle = stringResource(
                            R.string.translate_ahead_watch_interval_subtitle,
                            aheadWatchHours,
                            aheadWatches.size,
                        ),
                        trailing = { Chevron() },
                        onClick = { com.music.bitchord.ui.components.KoAlerts.watchInterval.value = true },
                    )
                }
            }
            griffin {
                val aheadIntroTitle = stringResource(R.string.translate_ahead_intro_setting)
                row(aheadIntroTitle, "claude", "batch", "translate", "ahead", "ask", "미리", "번역", "안내") {
                    SettingsRow(
                        icon = SfIcons.Info,
                        title = aheadIntroTitle,
                        subtitle = stringResource(R.string.translate_ahead_intro_setting_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = aheadIntro,
                                onCheckedChange = AppSettings::setTranslateAheadIntro,
                            )
                        },
                        onClick = { AppSettings.setTranslateAheadIntro(!aheadIntro) },
                    )
                }
            }
            griffin {
                val chunkTitle = stringResource(R.string.translate_ahead_chunk)
                row(chunkTitle, "claude", "batch", "translate", "ahead", "size", "chunk", "미리", "번역", "묶음", "크기") {
                    SettingsRow(
                        icon = SfIcons.Reorder,
                        title = chunkTitle,
                        subtitleContent = { com.music.bitchord.ui.components.ChunkSizeSubtitle() },
                        trailing = { Chevron() },
                        onClick = { com.music.bitchord.ui.components.KoAlerts.chunkSize.value = true },
                    )
                }
                if (android.os.Build.VERSION.SDK_INT >= 36) {
                    val liveTitle = stringResource(R.string.ahead_live_updates)
                    row(liveTitle, "live update", "notification", "status bar", "미리", "번역", "실시간", "알림", "상태바") {
                        com.music.bitchord.ui.components.AheadLiveUpdatesRow(liveTitle)
                    }
                }
            }
        }

        if (shows(SettingsCategory.KO_FEATURES) && activeApiKey.isNotBlank()) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_cost),
            headerInPage = true,
        ) {
            griffin {
                if (isGeminiProvider) {
                    val geminiUsageTitle = stringResource(R.string.gemini_usage)
                    row(geminiUsageTitle, "gemini", "usage", "tokens", "cost", "사용량", "비용", "무료") {
                        com.music.bitchord.ui.components.GeminiUsageSettingsRow(
                            title = geminiUsageTitle,
                            onClick = { com.music.bitchord.ui.components.KoAlerts.geminiUsage.value = true },
                        )
                    }
                } else {
                    val claudeUsageTitle = stringResource(R.string.claude_usage)
                    row(claudeUsageTitle, "claude", "usage", "tokens", "cost", "사용량", "비용") {
                        SettingsRow(
                            icon = SfIcons.BarChart,
                            title = claudeUsageTitle,
                            subtitle = if (claudeUsage.isEmpty) {
                                stringResource(R.string.claude_usage_none)
                            } else {
                                stringResource(
                                    R.string.claude_usage_subtitle,
                                    compactTokens(claudeUsage.inputTokens),
                                    compactTokens(claudeUsage.outputTokens),
                                    com.music.bitchord.ui.components.koFormat().money(claudeUsage.estimatedUsd()),
                                )
                            },
                            trailing = { Chevron() },
                            onClick = onClaudeUsage,
                        )
                    }
                }
            }
            if (!isGeminiProvider || !geminiFreeTier) {
                griffin {
                    val claudeMonthlyCapTitle = stringResource(R.string.claude_monthly_cap)
                    row(claudeMonthlyCapTitle, "월 한도", "claude", "gemini", "limit", "budget", "cost", "한도", "요금", "비용") {
                        SettingsRow(
                            icon = SfIcons.Warning,
                            title = claudeMonthlyCapTitle,
                            subtitleContent = { com.music.bitchord.ui.components.MonthlyCapSubtitle(claudeMonthlyCap, claudeUsage) },
                            trailing = { Chevron() },
                            onClick = { com.music.bitchord.ui.components.KoAlerts.monthlyCap.value = true },
                        )
                    }
                }
                griffin {
                    val costSettingsTitle = stringResource(R.string.claude_cost_settings)
                    row(costSettingsTitle, "claude", "gemini", "won", "krw", "exchange", "limit", "daily", "warning", "원화", "환율", "한도", "하루", "경고", "금액") {
                        SettingsRow(
                            icon = SfIcons.Tune,
                            title = costSettingsTitle,
                            subtitleContent = { com.music.bitchord.ui.components.CostSettingsSubtitle() },
                            trailing = { Chevron() },
                            onClick = { com.music.bitchord.ui.components.KoAlerts.costSettings.value = true },
                        )
                    }
                }
            }
            griffin {
                val claudeLogTitle = stringResource(R.string.claude_log)
                row(claudeLogTitle, "claude", "gemini", "log", "debug", "diagnostics", "error", "로그", "진단", "오류") {
                    SettingsRow(
                        icon = SfIcons.Bug,
                        title = claudeLogTitle,
                        subtitle = if (claudeLog.isEmpty()) {
                            stringResource(R.string.claude_log_empty)
                        } else {
                            stringResource(
                                R.string.claude_log_subtitle,
                                claudeLog.size,
                                claudeLog.count { it.failed },
                            )
                        },
                        trailing = { Chevron() },
                        onClick = onClaudeLog,
                    )
                }
            }
        }

        if (shows(SettingsCategory.KO_FEATURES) && activeApiKey.isNotBlank()) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_storage),
            headerInPage = true,
        ) {
            griffin {

                val keepClaudeTitle = stringResource(R.string.keep_claude_translations)
                row(keepClaudeTitle, "claude", "keep", "cache", "saved", "보관", "캐시", "번역") {
                    SettingsRow(
                        icon = SfIcons.Lock,
                        title = keepClaudeTitle,
                        subtitle = stringResource(R.string.keep_claude_translations_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = keepClaudeTranslations,
                                onCheckedChange = AppSettings::setKeepClaudeTranslations,
                            )
                        },
                        onClick = { AppSettings.setKeepClaudeTranslations(!keepClaudeTranslations) },
                    )
                }
            }
            griffin {
                val storageTitle = stringResource(R.string.translation_storage)
                row(storageTitle, "claude", "translation", "cache", "storage", "saved", "번역", "캐시", "저장소", "보관") {
                    SettingsRow(
                        icon = SfIcons.Storage,
                        title = storageTitle,
                        subtitle = storageUse?.let { use ->
                            stringResource(
                                R.string.translation_storage_use,
                                megabytes(use.keptBytes),
                                keptLimitMb,
                                megabytes(use.cacheBytes),
                                com.music.bitchord.data.lyrics.LyricsTranslation.CACHE_LIMIT_BYTES / (1024 * 1024),
                            )
                        } ?: stringResource(R.string.translation_storage_subtitle),
                        trailing = { Chevron() },
                        onClick = { com.music.bitchord.ui.components.KoAlerts.storage.value = true },
                    )
                }
            }
        }

        if (shows(SettingsCategory.KO_FEATURES)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_features_downloads),
            headerInPage = true,
        ) {
            griffin {

                val keepDownloadTranslationsTitle = stringResource(R.string.keep_download_translations)
                row(keepDownloadTranslationsTitle, "download", "offline", "translate", "lyrics", "다운로드", "번역", "보관") {
                    SettingsRow(
                        icon = SfIcons.Download,
                        title = keepDownloadTranslationsTitle,
                        subtitle = stringResource(R.string.keep_download_translations_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = keepDownloadTranslations,
                                onCheckedChange = AppSettings::setKeepDownloadTranslations,
                            )
                        },
                        onClick = { AppSettings.setKeepDownloadTranslations(!keepDownloadTranslations) },
                    )
                }
            }
            griffin {
                val batchDownloadsTitle = stringResource(R.string.download_translations_batch)
                row(batchDownloadsTitle, "download", "batch", "translate", "claude", "gemini", "다운로드", "번역", "반값") {
                    SettingsRow(
                        icon = SfIcons.Download,
                        title = batchDownloadsTitle,
                        subtitle = stringResource(
                            if (isGeminiProvider) R.string.download_translations_batch_gemini_subtitle
                            else R.string.download_translations_batch_subtitle,
                        ),
                        enabled = !isGeminiProvider,
                        trailing = {
                            IosSwitch(
                                checked = downloadTranslationsBatch && !isGeminiProvider,
                                onCheckedChange = if (!isGeminiProvider) {
                                    { on ->
                                        AppSettings.setDownloadTranslationsBatch(on)
                                        if (on) askNotifications()
                                    }
                                } else {
                                    null
                                },
                            )
                        },
                        onClick = if (!isGeminiProvider) {
                            {
                                val on = !downloadTranslationsBatch
                                AppSettings.setDownloadTranslationsBatch(on)
                                if (on) askNotifications()
                            }
                        } else {
                            null
                        },
                    )
                }
            }
            griffin {
                val backUpTranslationsTitle = stringResource(R.string.translations_back_up)
                row(backUpTranslationsTitle, "backup", "export", "translate", "claude", "백업", "내보내기", "번역") {
                    SettingsRow(
                        icon = SfIcons.Upload,
                        title = backUpTranslationsTitle,
                        subtitle = stringResource(R.string.translations_back_up_subtitle),
                        trailing = { Chevron() },
                        onClick = { translationsBackUpPicker.launch("bitchord-ko-translations.zip") },
                    )
                }
            }
            griffin {
                val restoreTranslationsTitle = stringResource(R.string.translations_restore)
                row(restoreTranslationsTitle, "backup", "import", "restore", "translate", "claude", "복원", "불러오기", "번역") {
                    SettingsRow(
                        icon = SfIcons.Download,
                        title = restoreTranslationsTitle,
                        subtitle = stringResource(R.string.translations_restore_subtitle),
                        trailing = { Chevron() },
                        onClick = {
                            translationsRestorePicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                        },
                    )
                }
            }
        }

        if (shows(SettingsCategory.PLAYER)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_player_screen),
            headerInPage = true,
        ) {
            // Left out where the player won't honour it: a window too wide for
            // the player to fill and too narrow to stand a page beside it keeps
            // the sleeve either way. A docked pane is a phone's width, so it does
            // honour it — see [fullBleedArtworkAvailable].
            if (fullBleedArtworkAvailable(windowWidth)) {
                val fullScreenCoverArtTitle = stringResource(R.string.full_screen_cover_art)
                row(fullScreenCoverArtTitle, "artwork", "player") {
                    SettingsRow(
                        icon = SfIcons.Fullscreen,
                        title = fullScreenCoverArtTitle,
                        subtitle = stringResource(R.string.full_screen_cover_art_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = fullBleedArtwork,
                                onCheckedChange = AppSettings::setFullBleedArtwork,
                            )
                        },
                        onClick = { AppSettings.setFullBleedArtwork(!fullBleedArtwork) },
                    )
                }
                // Qualifies the full-screen cover rather than standing on its
                // own, so one line under it and only while it is on: a card
                // sleeve has no banner to reshape.
                if (fullBleedArtwork) {
                    val portraitCoverArtTitle = stringResource(R.string.portrait_cover_art)
                    row(portraitCoverArtTitle, "4:3", "3:4", "portrait", "artwork", "cover", divided = false) {
                        SettingsSubRow(
                            title = portraitCoverArtTitle,
                            checked = portraitCoverArt,
                            onCheckedChange = AppSettings::setPortraitCoverArt,
                        )
                    }
                }
            }
            // Listed at every width: the page itself keeps the framed sleeve
            // wherever a square the window's width wouldn't fit — see
            // [ReleaseHeader].
            val fullScreenDetailCoverTitle = stringResource(R.string.full_screen_detail_cover)
            row(fullScreenDetailCoverTitle, "artwork", "album", "playlist", "cover") {
                SettingsRow(
                    icon = SfIcons.Fullscreen,
                    title = fullScreenDetailCoverTitle,
                    subtitle = stringResource(R.string.full_screen_detail_cover_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = fullBleedDetailArtwork,
                            onCheckedChange = AppSettings::setFullBleedDetailArtwork,
                        )
                    },
                    onClick = { AppSettings.setFullBleedDetailArtwork(!fullBleedDetailArtwork) },
                )
            }
            val playerThemeTitle = stringResource(R.string.player_theme)
            row(playerThemeTitle, "background", "player", "mesh", "gradient", "legacy", "simple", "blur") {
                SettingsRow(
                    icon = SfIcons.Gradient,
                    title = playerThemeTitle,
                    subtitle = playerTheme.description(),
                )
                SegmentedControl(
                    options = PlayerTheme.entries.map { it.localizedLabel() },
                    selectedIndex = PlayerTheme.entries.indexOf(playerTheme),
                    onSelect = { AppSettings.setPlayerTheme(PlayerTheme.entries[it]) },
                    modifier = Modifier.padding(start = ROW_INSET, end = ROW_INSET, bottom = 14.dp),
                )
            }
            val animatedCoverArtTitle = stringResource(R.string.animated_cover_art)
            // Carries the keywords of the rows that only appear once it is on,
            // so searching "spotify" with animated covers switched off turns up
            // the switch that brings the Spotify row back rather than nothing.
            row(animatedCoverArtTitle, "canvas", "video", "spotify") {
                SettingsRow(
                    icon = SfIcons.Animation,
                    title = animatedCoverArtTitle,
                    subtitle = stringResource(R.string.animated_cover_art_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = animatedCanvas,
                            onCheckedChange = AppSettings::setAnimatedCanvas,
                        )
                    },
                    onClick = { AppSettings.setAnimatedCanvas(!animatedCanvas) },
                )
            }
            val disableArtistVideoTitle = stringResource(R.string.disable_artist_video)
            row(disableArtistVideoTitle, "아티스트 사진", "artist", "video", "motion") {
                SettingsRow(
                    icon = SfIcons.Video,
                    title = disableArtistVideoTitle,
                    subtitle = stringResource(R.string.disable_artist_video_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = disableArtistVideo,
                            onCheckedChange = AppSettings::setDisableArtistVideo,
                        )
                    },
                    onClick = { AppSettings.setDisableArtistVideo(!disableArtistVideo) },
                )
            }
            // Reads as part of the Animated cover art option above it, not
            // as a separate setting. Nothing to narrow while the clip itself
            // is off. Defaults to off: a clip loops for as long as its track
            // plays, so on cellular this is not a one-time video cost but
            // that cost repeated on every loop — see AppSettings.canvasOverCellular.
            if (animatedCanvas) {
                val coverCellularTitle = stringResource(R.string.animated_cover_cellular)
                row(coverCellularTitle, "canvas", "cellular", divided = false) {
                    SettingsSubRow(
                        title = coverCellularTitle,
                        checked = canvasOverCellular,
                        onCheckedChange = AppSettings::setCanvasOverCellular,
                    )
                }
            }
            if (animatedCanvas) {
                val spotifyCanvasTitle = stringResource(R.string.integrate_spotify_canvas)
                row(spotifyCanvasTitle, "spotify", "canvas", divided = false) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onSpotifyCanvasAuth)
                            .padding(start = ROW_INSET, end = ROW_INSET, top = 4.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = spotifyCanvasTitle,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Chevron()
                    }
                }
            }
            val artistSignaturesTitle = stringResource(R.string.artist_signatures)
            row(artistSignaturesTitle, "signature", "artist", "logo") {
                SettingsRow(
                    icon = SfIcons.Draw,
                    title = artistSignaturesTitle,
                    subtitle = stringResource(R.string.artist_signatures_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = signatureApiEnabled,
                            onCheckedChange = AppSettings::setSignatureApiEnabled,
                        )
                    },
                    onClick = { AppSettings.setSignatureApiEnabled(!signatureApiEnabled) },
                )
            }
            if (signatureApiEnabled) {
                val signatureUrlTitle = stringResource(R.string.artist_signatures_url)
                row(signatureUrlTitle, "signature", "api", "url", divided = false) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onEditSignatureApi)
                            .padding(start = ROW_INSET, end = ROW_INSET, top = 4.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = signatureApiUrl.ifBlank {
                                stringResource(R.string.artist_signatures_unconfigured)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Chevron()
                    }
                }
            }
            griffin {
                val waveformTitle = stringResource(R.string.waveform_seek_bar)
                row(waveformTitle, "waveform", "seek bar", "progress", "음파", "재생 막대", "파형") {
                    com.music.bitchord.ui.components.WaveformSeekBarRow(waveformTitle)
                }
            }
            griffin {
                val waveformPlayedTitle = stringResource(R.string.waveform_played)
                row(waveformPlayedTitle, "waveform", "played", "cache", "음파", "들은 곡", "캐시") {
                    com.music.bitchord.ui.components.WaveformPlayedRow(waveformPlayedTitle)
                }
            }
            val showTotalDurationTitle = stringResource(R.string.show_total_duration)
            row(showTotalDurationTitle, "seek bar", "remaining time", "duration", "song length") {
                SettingsRow(
                    icon = SfIcons.Clock,
                    title = showTotalDurationTitle,
                    subtitle = stringResource(R.string.show_total_duration_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = showTotalDuration,
                            onCheckedChange = AppSettings::setShowTotalDuration,
                        )
                    },
                    onClick = { AppSettings.setShowTotalDuration(!showTotalDuration) },
                )
            }
            val squareVideoThumbnailsTitle = stringResource(R.string.square_video_thumbnails)
            row(squareVideoThumbnailsTitle, "화질", "뮤직비디오", "video", "thumbnail", "cover", "artwork", "player") {
                SettingsRow(
                    icon = SfIcons.Apps,
                    title = squareVideoThumbnailsTitle,
                    subtitle = stringResource(R.string.square_video_thumbnails_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = squareVideoThumbnails,
                            onCheckedChange = AppSettings::setSquareVideoThumbnails,
                        )
                    },
                    onClick = { AppSettings.setSquareVideoThumbnails(!squareVideoThumbnails) },
                )
            }
        }

        if (shows(SettingsCategory.PLAYER)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.ko_group_player_controls),
            headerInPage = true,
        ) {
            val hideVolumeBarTitle = stringResource(R.string.hide_volume_bar)
            row(hideVolumeBarTitle, "volume", "player") {
                SettingsRow(
                    icon = SfIcons.VolumeOff,
                    title = hideVolumeBarTitle,
                    subtitle = stringResource(R.string.hide_volume_bar_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = hideVolumeBar,
                            onCheckedChange = AppSettings::setHideVolumeBar,
                        )
                    },
                    onClick = { AppSettings.setHideVolumeBar(!hideVolumeBar) },
                )
            }
            val hidePlayerHandleTitle = stringResource(R.string.hide_player_handle)
            row(hidePlayerHandleTitle, "handle", "dash", "pill", "grabber", "player") {
                SettingsRow(
                    icon = SfIcons.DragHandle,
                    title = hidePlayerHandleTitle,
                    subtitle = stringResource(R.string.hide_player_handle_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = hidePlayerHandle,
                            onCheckedChange = AppSettings::setHidePlayerHandle,
                        )
                    },
                    onClick = { AppSettings.setHidePlayerHandle(!hidePlayerHandle) },
                )
            }
            val listenTogetherButtonTitle = stringResource(R.string.show_listen_together_button)
            row(listenTogetherButtonTitle, "party", "jam", "output", "headphones", "player") {
                SettingsRow(
                    icon = SfIcons.Groups,
                    title = listenTogetherButtonTitle,
                    subtitle = stringResource(R.string.show_listen_together_button_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = listenTogetherButton,
                            onCheckedChange = AppSettings::setShowListenTogetherButton,
                        )
                    },
                    onClick = { AppSettings.setShowListenTogetherButton(!listenTogetherButton) },
                )
            }
            val keepScreenOnTitle = stringResource(R.string.keep_screen_on)
            row(keepScreenOnTitle, "screen", "awake", "display", "timeout", "player") {
                SettingsRow(
                    icon = SfIcons.Brightness,
                    title = keepScreenOnTitle,
                    subtitle = stringResource(R.string.keep_screen_on_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = keepScreenOn,
                            onCheckedChange = AppSettings::setKeepScreenOn,
                        )
                    },
                    onClick = { AppSettings.setKeepScreenOn(!keepScreenOn) },
                )
            }
            val hideStatusBarTitle = stringResource(R.string.hide_status_bar_in_player)
            row(hideStatusBarTitle, "status bar", "immersive", "fullscreen", "player") {
                SettingsRow(
                    icon = SfIcons.WebAssetOff,
                    title = hideStatusBarTitle,
                    subtitle = stringResource(R.string.hide_status_bar_in_player_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = hideStatusBarInPlayer,
                            onCheckedChange = AppSettings::setHideStatusBarInPlayer,
                        )
                    },
                    onClick = { AppSettings.setHideStatusBarInPlayer(!hideStatusBarInPlayer) },
                )
            }
            val showQueueHistoryTitle = stringResource(R.string.show_queue_history)
            row(showQueueHistoryTitle, "player", "queue", "history", "previously played") {
                SettingsRow(
                    icon = SfIcons.History,
                    title = showQueueHistoryTitle,
                    subtitle = stringResource(R.string.show_queue_history_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = showQueueHistory,
                            onCheckedChange = AppSettings::setShowQueueHistory,
                        )
                    },
                    onClick = { AppSettings.setShowQueueHistory(!showQueueHistory) },
                )
            }
            val hideSongStatusTitle = stringResource(R.string.hide_song_status)
            row(hideSongStatusTitle, "player", "playing from", "played by") {
                SettingsRow(
                    icon = SfIcons.VisibilityOff,
                    title = hideSongStatusTitle,
                    subtitle = stringResource(R.string.hide_song_status_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = hideSongStatus,
                            onCheckedChange = AppSettings::setHideSongStatus,
                        )
                    },
                    onClick = { AppSettings.setHideSongStatus(!hideSongStatus) },
                )
            }
            val showNerdStatsTitle = stringResource(R.string.show_nerd_stats)
            row(showNerdStatsTitle, "debug", "bitrate", "codec") {
                SettingsRow(
                    icon = SfIcons.BarChart,
                    title = showNerdStatsTitle,
                    subtitle = stringResource(R.string.show_nerd_stats_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = nerdStats,
                            onCheckedChange = AppSettings::setShowNerdStats,
                        )
                    },
                    onClick = { AppSettings.setShowNerdStats(!nerdStats) },
                )
            }
            griffin {
                // KO: the lyrics' line that is under the stats above, on the player.
                val lyricsSyncStatsTitle = stringResource(R.string.ko_lyrics_sync_stats)
                row(lyricsSyncStatsTitle, "lyrics", "sync", "stats", "debug", "가사", "싱크", "통계") {
                    val lyricsSyncStats by AppSettings.showLyricsSyncStats.collectAsStateWithLifecycle()
                    SettingsRow(
                        icon = com.music.bitchord.ui.icons.BitChordIcons.Lyrics,
                        title = lyricsSyncStatsTitle,
                        subtitle = stringResource(R.string.ko_lyrics_sync_stats_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lyricsSyncStats,
                                onCheckedChange = AppSettings::setShowLyricsSyncStats,
                            )
                        },
                        onClick = { AppSettings.setShowLyricsSyncStats(!lyricsSyncStats) },
                    )
                }
            }
        }


        if (shows(SettingsCategory.CONTENT_PREFERENCES)) SearchableSettingsGroup(search, header = stringResource(R.string.ko_cat_home)) {
            griffin {
                // KO: Home's sections, shown, hidden, reordered, and pinned playlists.
                val homeSectionsTitle = stringResource(R.string.ko_home_sections)
                row(homeSectionsTitle, "home", "sections", "layout", "playlist", "홈", "섹션", "순서", "재생목록", "고정") {
                    com.music.bitchord.ui.components.HomeSectionsRow(homeSectionsTitle)
                }
            }
            val hideRecentsTitle = stringResource(R.string.hide_recents)
            row(hideRecentsTitle, "재생 기록", "recents", "recent", "history", "feed", "home") {
                SettingsRow(
                    icon = SfIcons.VisibilityOff,
                    title = hideRecentsTitle,
                    trailing = {
                        IosSwitch(
                            checked = hideRecents,
                            onCheckedChange = AppSettings::setHideRecents,
                        )
                    },
                    onClick = { AppSettings.setHideRecents(!hideRecents) },
                )
            }
            val hideTopPicksTitle = stringResource(R.string.hide_top_picks)
            row(hideTopPicksTitle, "top picks", "recommendations", "feed", "home") {
                SettingsRow(
                    icon = SfIcons.AutoAwesome,
                    title = hideTopPicksTitle,
                    trailing = {
                        IosSwitch(
                            checked = hideTopPicks,
                            onCheckedChange = AppSettings::setHideTopPicks,
                        )
                    },
                    onClick = { AppSettings.setHideTopPicks(!hideTopPicks) },
                )
            }
            // KO: hidden — Griffin's ko_home_sections (홈 화면 섹션) above handles section order, visibility,
            // and pinned playlists. Keep onCustomizeHome / HomeLayoutDialog / AppSettings intact for upstream merges.
            val speedDialTitle = stringResource(R.string.speed_dial)
            row(speedDialTitle, "speed dial", "listen again", "most played", "grid", "home", "feed") {
                SettingsRow(
                    icon = SfIcons.Apps,
                    title = speedDialTitle,
                    subtitle = stringResource(R.string.speed_dial_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = homeSpeedDial,
                            onCheckedChange = AppSettings::setHomeSpeedDial,
                        )
                    },
                    onClick = { AppSettings.setHomeSpeedDial(!homeSpeedDial) },
                )
            }
            val hideHomeChipsTitle = stringResource(R.string.hide_home_chips)
            row(hideHomeChipsTitle, "chips", "categories", "tabs", "podcasts", "relax", "feed", "home") {
                SettingsRow(
                    icon = SfIcons.VisibilityOff,
                    title = hideHomeChipsTitle,
                    trailing = {
                        IosSwitch(
                            checked = hideHomeChips,
                            onCheckedChange = AppSettings::setHideHomeChips,
                        )
                    },
                    onClick = { AppSettings.setHideHomeChips(!hideHomeChips) },
                )
            }
            val hideHomeMoodsTitle = stringResource(R.string.hide_home_moods)
            row(hideHomeMoodsTitle, "mood", "moods", "find your mood", "feed", "home") {
                SettingsRow(
                    icon = SfIcons.Star,
                    title = hideHomeMoodsTitle,
                    trailing = {
                        IosSwitch(
                            checked = hideHomeMoods,
                            onCheckedChange = AppSettings::setHideHomeMoods,
                        )
                    },
                    onClick = { AppSettings.setHideHomeMoods(!hideHomeMoods) },
                )
            }
            val hideHomeVideosTitle = stringResource(R.string.hide_home_videos)
            row(hideHomeVideosTitle, "video", "music video", "feed", "home") {
                SettingsRow(
                    icon = SfIcons.VisibilityOff,
                    title = hideHomeVideosTitle,
                    subtitle = stringResource(R.string.hide_home_videos_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = hideHomeVideos,
                            onCheckedChange = AppSettings::setHideHomeVideos,
                        )
                    },
                    onClick = { AppSettings.setHideHomeVideos(!hideHomeVideos) },
                )
            }

            val preferMusicOnlyTitle = stringResource(R.string.prefer_music_only)
            row(preferMusicOnlyTitle, "동영상으로 전환", "곡", "video", "audio", "music video", "convert", "song") {
                SettingsRow(
                    icon = SfIcons.Video,
                    title = preferMusicOnlyTitle,
                    subtitle = stringResource(R.string.prefer_music_only_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = preferMusicOnly,
                            onCheckedChange = AppSettings::setPreferMusicOnly,
                        )
                    },
                    onClick = { AppSettings.setPreferMusicOnly(!preferMusicOnly) },
                )
            }
        }


        if (shows(SettingsCategory.APPEARANCE)) SearchableSettingsGroup(search, header = stringResource(R.string.appearance)) {

            val themeTitle = stringResource(R.string.theme)
            row(themeTitle, "dark mode", "light mode", "화면과 모양", "어두운 모드", "밝은 모드") {
                SettingsRow(icon = Icons.Rounded.Brightness4, title = themeTitle)
                SegmentedControl(
                    options = ThemeMode.entries.map { it.localizedLabel() },
                    selectedIndex = ThemeMode.entries.indexOf(theme),
                    onSelect = { AppSettings.setThemeMode(ThemeMode.entries[it]) },
                    modifier = Modifier.padding(start = ROW_INSET, end = ROW_INSET, bottom = 14.dp),
                )
            }
            val fontTitle = stringResource(R.string.font)
            row(fontTitle, "typeface", "sf pro", "legacy") {
                SettingsRow(
                    icon = SfIcons.Font,
                    title = fontTitle,
                    subtitle = appFont.description(),
                    value = appFont.localizedLabel(),
                    onClick = { onOpenChoice(SettingsChoiceKind.FONT) },
                )
            }
            val appIconTitle = stringResource(R.string.app_icon)
            row(appIconTitle, "icon", "launcher", "logo") {
                // Asked of PackageManager off the main thread; until it answers nothing is
                // marked, and a tap marks its icon at once without waiting for the next read.
                val currentIcon by produceState<AppIcon?>(null, context) {
                    value = withContext(Dispatchers.IO) { AppIcon.current(context) }
                }
                var pickedIcon by remember { mutableStateOf<AppIcon?>(null) }
                val selectedIcon = pickedIcon ?: currentIcon
                SettingsRow(icon = SfIcons.Apps, title = appIconTitle)
                val iconScroll = rememberScrollState()
                val fadeColor = MaterialTheme.colorScheme.surfaceVariant
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        // A fade on the end edge says more icons lie past it: the right edge in
                        // LTR, the left in RTL. The brush is built once per size and direction,
                        // not on every draw.
                        .drawWithCache {
                            val fade = 32.dp.toPx()
                            val rtl = layoutDirection == LayoutDirection.Rtl
                            val brush = Brush.horizontalGradient(
                                listOf(Color.Transparent, fadeColor),
                                startX = if (rtl) fade else size.width - fade,
                                endX = if (rtl) 0f else size.width,
                            )
                            val topLeft = Offset(if (rtl) 0f else size.width - fade, 0f)
                            val fadeSize = Size(fade, size.height)
                            onDrawWithContent {
                                drawContent()
                                if (iconScroll.canScrollForward) {
                                    drawRect(brush = brush, topLeft = topLeft, size = fadeSize)
                                }
                            }
                        }
                        .horizontalScroll(iconScroll)
                        .padding(start = ROW_INSET, end = ROW_INSET, bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AppIcon.entries.forEach { option ->
                        val selected = option == selectedIcon
                        Column(
                            modifier = Modifier
                                .width(84.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    pickedIcon = option
                                    AppIcon.apply(context, option)
                                }
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            // A glass foreground holds the finished icon in its own shape on the
                            // central 72 of 108 dp: scaled 1.5× it fills the tile as designed.
                            // Only the default goes through an adaptive mask.
                            val preview = option.previewRes
                            if (preview == null) {
                                AndroidView(
                                    factory = { ctx ->
                                        android.widget.ImageView(ctx).apply { setImageResource(option.iconRes) }
                                    },
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(RoundedCornerShape(22.dp)),
                                )
                            } else {
                                Image(
                                    painter = painterResource(preview),
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .size(68.dp)
                                        .scale(1.5f),
                                )
                            }
                            Text(
                                text = stringResource(option.labelRes),
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
            }
            val reduceAnimationTitle = stringResource(R.string.reduce_animation)
            row(reduceAnimationTitle, "motion") {
                SettingsRow(
                    icon = SfIcons.MotionPhotosOff,
                    title = reduceAnimationTitle,
                    subtitle = stringResource(R.string.reduce_animation_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = reduceAnimation,
                            onCheckedChange = AppSettings::setReduceAnimation,
                        )
                    },
                    onClick = { AppSettings.setReduceAnimation(!reduceAnimation) },
                )
            }
            val reduceDynamicBlurTitle = stringResource(R.string.reduce_dynamic_blur)
            row(reduceDynamicBlurTitle, "blur", "performance") {
                SettingsRow(
                    icon = SfIcons.BlurOff,
                    title = reduceDynamicBlurTitle,
                    subtitle = stringResource(R.string.reduce_dynamic_blur_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = reduceDynamicBlur,
                            onCheckedChange = AppSettings::setReduceDynamicBlur,
                        )
                    },
                    onClick = { AppSettings.setReduceDynamicBlur(!reduceDynamicBlur) },
                )
            }
            val disableBlendEffectsTitle = stringResource(R.string.disable_blend_effects)
            row(disableBlendEffectsTitle, "blend", "blending", "colour", "color", "tint", "player", "menu") {
                SettingsRow(
                    icon = SfIcons.Gradient,
                    title = disableBlendEffectsTitle,
                    subtitle = stringResource(R.string.disable_blend_effects_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = disableBlendEffects,
                            onCheckedChange = AppSettings::setDisableBlendEffects,
                        )
                    },
                    onClick = { AppSettings.setDisableBlendEffects(!disableBlendEffects) },
                )
            }
            val liquidGlassTitle = stringResource(R.string.liquid_glass)
            row(liquidGlassTitle, "glass", "blur") {
                SettingsRow(
                    icon = SfIcons.AutoAwesome,
                    title = liquidGlassTitle,
                    subtitle = stringResource(
                        if (liquidGlassSupported) {
                            R.string.liquid_glass_subtitle
                        } else {
                            R.string.liquid_glass_unavailable
                        },
                    ),
                    enabled = liquidGlassSupported,
                    trailing = {
                        IosSwitch(
                            checked = liquidGlass,
                            onCheckedChange = AppSettings::setLiquidGlass,
                            enabled = liquidGlassSupported,
                        )
                    },
                    onClick = { AppSettings.setLiquidGlass(!liquidGlass) },
                )
            }
            // One line each, like Direct Source Stream under Sources, and only
            // while Liquid Glass is on: they qualify the glass rather than standing
            // on their own. Progressive Blur has its own switch because it costs
            // frames of its own. Reduce dynamic blur turns it off.
            if (liquidGlass && liquidGlassSupported) {
                val glassPerformanceTitle = stringResource(R.string.glass_performance)
                row(glassPerformanceTitle, "glass", "performance", "refraction", "frosted", "lag", divided = false) {
                    SettingsSubRow(
                        title = glassPerformanceTitle,
                        checked = glassPerformance,
                        onCheckedChange = AppSettings::setGlassPerformance,
                    )
                }
                val progressiveBlurTitle = stringResource(R.string.progressive_blur)
                row(progressiveBlurTitle, "blur", "status bar", "top", divided = false) {
                    SettingsSubRow(
                        title = progressiveBlurTitle,
                        checked = progressiveBlur,
                        onCheckedChange = AppSettings::setProgressiveBlur,
                    )
                }
            }
        }


        // Its own group rather than rows bolted onto the two above, because a
        // download is not a third kind of connection. The ceilings answer "what
        // does this minute cost"; these answer "what am I keeping, and when may
        // it be fetched" — and those two questions only make sense read
        // together, which is what puts them side by side here.
        if (shows(SettingsCategory.DOWNLOADS)) SearchableSettingsGroup(search, header = stringResource(R.string.downloads)) {

            val downloadQualityTitle = stringResource(R.string.download_quality)
            row(downloadQualityTitle, "offline", "lossless") {
                SettingsRow(
                    icon = SfIcons.Download,
                    title = downloadQualityTitle,
                    subtitle = stringResource(R.string.download_quality_subtitle, downloadQuality.perTrack),
                    value = downloadQuality.localizedLabel(),
                    onClick = { onOpenChoice(SettingsChoiceKind.DOWNLOAD_QUALITY) },
                )
            }
            // Reads as part of Download quality above it, not as a setting
            // of its own — same treatment as Play animated cover over
            // cellular gets under Animated cover art.
            val downloadWifiOnlyTitle = stringResource(R.string.download_wifi_only)
            row(downloadWifiOnlyTitle, "wi-fi", "cellular", divided = false) {
                SettingsSubRow(
                    title = downloadWifiOnlyTitle,
                    checked = wifiOnlyDownloads,
                    onCheckedChange = AppSettings::setWifiOnlyDownloads,
                    badge = stringResource(R.string.blocking).takeIf { wifiOnlyDownloads && metered == true },
                )
            }
            val exportDownloadsTitle = stringResource(R.string.export_compatible_downloads)
            row(exportDownloadsTitle, "music folder") {
                SettingsSubRow(
                    title = exportDownloadsTitle,
                    checked = exportDownloads,
                    onCheckedChange = AppSettings::setExportDownloads,
                    subtitle = "Music/${com.music.bitchord.download.DownloadStore.FOLDER}".takeIf { exportDownloads },
                )
            }
            val syncPlaylistsTitle = stringResource(R.string.sync_downloaded_playlists)
            row(syncPlaylistsTitle, "playlist", "new songs", "background", "automatic") {
                SettingsSubRow(
                    title = syncPlaylistsTitle,
                    checked = syncDownloadedPlaylists,
                    onCheckedChange = AppSettings::setSyncDownloadedPlaylists,
                    subtitle = stringResource(R.string.sync_downloaded_playlists_subtitle),
                )
            }
            val downloadLikedTitle = stringResource(R.string.download_liked_songs)
            row(downloadLikedTitle, "liked", "favorites", "offline", "automatic") {
                SettingsSubRow(
                    title = downloadLikedTitle,
                    checked = downloadLikedSongs,
                    onCheckedChange = AppSettings::setDownloadLikedSongs,
                    subtitle = stringResource(R.string.download_liked_songs_subtitle),
                )
            }
        }


        if (shows(SettingsCategory.LOCK_SCREEN)) SearchableSettingsGroup(
            search,
            header = stringResource(R.string.lock_screen),
            footer = stringResource(R.string.lock_screen_footer),
        ) {
            val lockScreenPlayerTitle = stringResource(R.string.lock_screen_player)
            row(lockScreenPlayerTitle, "lock screen", "lockscreen", "keyguard", "player") {
                val context = LocalContext.current
                // Read again on every return to the app: the switch it needs is
                // turned on in the system's settings, not here.
                var lockAccess by remember { mutableStateOf(LockScreenAccess.granted(context)) }
                // Turning it on without the access sends the user to the system's page for
                // it, and the switch only goes on once they come back with it granted: back
                // without it (or by accident) leaves it off. Saveable, since that page can
                // outlive this activity's configuration.
                var enableOnReturn by rememberSaveable { mutableStateOf(false) }
                androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    lockAccess = LockScreenAccess.granted(context)
                    if (enableOnReturn) {
                        enableOnReturn = false
                        if (lockAccess) AppSettings.setLockScreenPlayer(true)
                    }
                }
                val setLockScreenPlayer: (Boolean) -> Unit = { on ->
                    when {
                        !on -> AppSettings.setLockScreenPlayer(false)
                        lockAccess -> AppSettings.setLockScreenPlayer(true)
                        else -> {
                            // One switch at a time (MIUI has two after the overlay): each
                            // tap opens the next one still off.
                            enableOnReturn = true
                            LockScreenAccess.openNextMissing(context)
                        }
                    }
                }
                SettingsRow(
                    icon = SfIcons.Lock,
                    title = lockScreenPlayerTitle,
                    // KO: only one of the two stands over the lock screen; see LockScreenChoice.
                    subtitle = stringResource(R.string.lock_screen_player_subtitle) +
                        if (lockScreenLyrics) "\n" + stringResource(R.string.lock_screen_player_replaces_lyrics) else "",
                    trailing = {
                        IosSwitch(
                            checked = lockScreenPlayer,
                            onCheckedChange = setLockScreenPlayer,
                        )
                    },
                    onClick = { setLockScreenPlayer(!lockScreenPlayer) },
                )
                if (lockScreenPlayer && !lockAccess) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { LockScreenAccess.openNextMissing(context) }
                            .padding(start = ROW_INSET, end = ROW_INSET, top = 4.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.lock_screen_player_permission),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(R.string.lock_screen_player_permission_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Chevron()
                    }
                }
            }
            val lockScreenWhenPausedTitle = stringResource(R.string.lock_screen_when_paused)
            row(lockScreenWhenPausedTitle, "paused", "lock screen") {
                SettingsRow(
                    icon = SfIcons.PlayCircle,
                    title = lockScreenWhenPausedTitle,
                    subtitle = stringResource(R.string.lock_screen_when_paused_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = lockScreenWhenPaused,
                            onCheckedChange = AppSettings::setLockScreenWhenPaused,
                            enabled = lockScreenPlayer,
                        )
                    },
                    onClick = { if (lockScreenPlayer) AppSettings.setLockScreenWhenPaused(!lockScreenWhenPaused) },
                )
            }
            val lockScreenClockTitle = stringResource(R.string.lock_screen_clock)
            row(lockScreenClockTitle, "clock", "time", "lock screen") {
                SettingsRow(
                    icon = SfIcons.Clock,
                    title = lockScreenClockTitle,
                    subtitle = stringResource(R.string.lock_screen_clock_subtitle),
                )
                SegmentedControl(
                    options = listOf(
                        stringResource(R.string.lock_screen_clock_large),
                        stringResource(R.string.lock_screen_clock_compact),
                    ),
                    selectedIndex = if (lockScreenLargeClock) 0 else 1,
                    onSelect = { AppSettings.setLockScreenLargeClock(it == 0) },
                    enabled = lockScreenPlayer,
                    modifier = Modifier.padding(start = ROW_INSET, end = ROW_INSET, bottom = 14.dp),
                )
            }
            val lockScreenAnimatedArtworkTitle = stringResource(R.string.lock_screen_animated_artwork)
            row(lockScreenAnimatedArtworkTitle, "canvas", "animated", "video", "lock screen") {
                SettingsRow(
                    icon = SfIcons.Animation,
                    title = lockScreenAnimatedArtworkTitle,
                    subtitle = stringResource(R.string.lock_screen_animated_artwork_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = lockScreenAnimatedArtwork,
                            onCheckedChange = AppSettings::setLockScreenAnimatedArtwork,
                            enabled = lockScreenPlayer,
                        )
                    },
                    onClick = { if (lockScreenPlayer) AppSettings.setLockScreenAnimatedArtwork(!lockScreenAnimatedArtwork) },
                )
            }
            val lockScreenTallArtworkTitle = stringResource(R.string.lock_screen_tall_artwork)
            row(lockScreenTallArtworkTitle, "artwork", "portrait", "cover", "lock screen") {
                SettingsRow(
                    icon = SfIcons.Fullscreen,
                    title = lockScreenTallArtworkTitle,
                    subtitle = stringResource(R.string.lock_screen_tall_artwork_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = lockScreenTallArtwork,
                            onCheckedChange = AppSettings::setLockScreenTallArtwork,
                            enabled = lockScreenPlayer,
                        )
                    },
                    onClick = { if (lockScreenPlayer) AppSettings.setLockScreenTallArtwork(!lockScreenTallArtwork) },
                )
            }
            val lockScreenQuickActionsTitle = stringResource(R.string.lock_screen_quick_actions)
            row(lockScreenQuickActionsTitle, "flashlight", "torch", "camera", "lock screen") {
                SettingsRow(
                    icon = SfIcons.SmartButton,
                    title = lockScreenQuickActionsTitle,
                    subtitle = stringResource(R.string.lock_screen_quick_actions_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = lockScreenQuickActions,
                            onCheckedChange = AppSettings::setLockScreenQuickActions,
                            enabled = lockScreenPlayer,
                        )
                    },
                    onClick = { if (lockScreenPlayer) AppSettings.setLockScreenQuickActions(!lockScreenQuickActions) },
                )
            }
            val lockScreenKeepAwakeTitle = stringResource(R.string.lock_screen_keep_awake)
            row(lockScreenKeepAwakeTitle, "awake", "screen on", "timeout", "lock screen") {
                SettingsRow(
                    icon = SfIcons.Brightness,
                    title = lockScreenKeepAwakeTitle,
                    subtitle = stringResource(R.string.lock_screen_keep_awake_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = lockScreenKeepAwake,
                            onCheckedChange = AppSettings::setLockScreenKeepAwake,
                            enabled = lockScreenPlayer,
                        )
                    },
                    onClick = { if (lockScreenPlayer) AppSettings.setLockScreenKeepAwake(!lockScreenKeepAwake) },
                )
            }
        }
        if (shows(SettingsCategory.PERFORMANCE)) SearchableSettingsGroup(search, header = stringResource(R.string.performance)) {

            val highPerformanceModeTitle = stringResource(R.string.high_performance_mode)
            row(highPerformanceModeTitle, "frame rate", "refresh rate", "hz", "battery", "smooth") {
                SettingsRow(
                    icon = SfIcons.Performance,
                    title = highPerformanceModeTitle,
                    subtitle = if (highPerformanceMode) {
                        stringResource(R.string.high_performance_active, selectedPerformanceRefreshRate)
                    } else {
                        stringResource(R.string.high_performance_subtitle)
                    },
                    trailing = {
                        IosSwitch(
                            checked = highPerformanceMode,
                            onCheckedChange = { enabled ->
                                if (enabled) {
                                    showPerformanceWarning = true
                                } else {
                                    AppSettings.setHighPerformanceMode(false)
                                }
                            },
                        )
                    },
                    onClick = {
                        if (highPerformanceMode) {
                            AppSettings.setHighPerformanceMode(false)
                        } else {
                            showPerformanceWarning = true
                        }
                    },
                )
            }
            if (highPerformanceMode) {
                val refreshRateTitle = stringResource(R.string.refresh_rate)
                row(refreshRateTitle, "hz", "frame rate") {
                    SettingsRow(
                        icon = SfIcons.FrameRate,
                        title = refreshRateTitle,
                    )
                    SegmentedControl(
                        options = supportedRefreshRates.map { "$it Hz" },
                        selectedIndex = supportedRefreshRates.indexOf(selectedPerformanceRefreshRate),
                        onSelect = { index ->
                            AppSettings.setPerformanceRefreshRate(supportedRefreshRates[index])
                        },
                        modifier = Modifier.padding(
                            start = TEXT_INSET,
                            end = ROW_INSET,
                            bottom = 14.dp,
                        ),
                    )
                }
            }
        }


        if (shows(SettingsCategory.LOCAL_MUSIC)) SearchableSettingsGroup(search, header = stringResource(R.string.local_music)) {

            val localMusicFolderTitle = stringResource(R.string.local_music_folder)
            row(localMusicFolderTitle, "folder", "offline", "files") {
                SettingsRow(
                    icon = SfIcons.Folder,
                    title = localMusicFolderTitle,
                    subtitle = LocalMediaRepository.selectedFolderLabel(localMusicFolderUri)
                        ?: stringResource(R.string.all_audio_folders),
                    onClick = { localMusicFolderPicker.launch(null) },
                )
            }
            if (localMusicFolderUri.isNotBlank()) {
                val useAllAudioFoldersTitle = stringResource(R.string.use_all_audio_folders)
                row(useAllAudioFoldersTitle, "folder") {
                    SettingsRow(
                        icon = SfIcons.LibraryMusic,
                        title = useAllAudioFoldersTitle,
                        subtitle = stringResource(R.string.use_all_audio_folders_subtitle),
                        onClick = { AppSettings.setLocalMusicFolderUri("") },
                    )
                }
            }
            val filterNonMusicAudioTitle = stringResource(R.string.filter_non_music_audio)
            row(filterNonMusicAudioTitle, "podcast", "recording") {
                SettingsRow(
                    icon = SfIcons.FilterAlt,
                    title = filterNonMusicAudioTitle,
                    subtitle = stringResource(R.string.filter_non_music_audio_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = filterNonMusicAudio,
                            onCheckedChange = AppSettings::setFilterNonMusicAudio,
                        )
                    },
                    onClick = { AppSettings.setFilterNonMusicAudio(!filterNonMusicAudio) },
                )
            }
        }


        if (shows(SettingsCategory.NETWORK)) SearchableSettingsGroup(search, header = stringResource(R.string.network)) {
            val proxyTitle = stringResource(R.string.proxy)
            row(proxyTitle, "proxy", "http", "https", "socks5", "network", "connection") {
                SettingsRow(
                    icon = SfIcons.Dns,
                    title = proxyTitle,
                    subtitle = when {
                        !proxyEnabled -> stringResource(R.string.proxy_off)
                        proxyHost.isBlank() || proxyPort == 0 -> stringResource(R.string.proxy_not_configured)
                        else -> {
                            val host = if (proxyHost.contains(':')) "[$proxyHost]" else proxyHost
                            "${proxyProtocol.name} · $host:$proxyPort"
                        }
                    },
                    value = stringResource(if (proxyEnabled) R.string.proxy_on else R.string.proxy_off_state),
                    onClick = onEditProxy,
                )
            }
        }

        val cacheUnlimited = cacheLimitBytes == AppSettings.UNLIMITED_CACHE_LIMIT_BYTES

        // The slider's last stop, one step past the largest fixed size, is
        // "Unlimited" — see [AppSettings.setAudioCacheLimitBytes].
        val cacheLimitMb = if (cacheUnlimited) CACHE_UNLIMITED_STOP_MB else (cacheLimitBytes / (1024 * 1024)).toInt()

        val unlimitedLabel = stringResource(R.string.song_cache_unlimited)

        val cacheLimitLabel = if (cacheUnlimited) unlimitedLabel else formatCacheSize(cacheLimitMb)

        if (shows(SettingsCategory.STORAGE)) SearchableSettingsGroup(search, header = stringResource(R.string.storage)) {

            val showCacheFolderTitle = stringResource(R.string.show_cache_folder)
            row(showCacheFolderTitle, "cache", "cached songs", "library", "folder") {
                SettingsRow(
                    icon = SfIcons.Cached,
                    title = showCacheFolderTitle,
                    subtitle = stringResource(R.string.show_cache_folder_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = showCacheFolder,
                            onCheckedChange = AppSettings::setShowCacheFolder,
                        )
                    },
                    onClick = { AppSettings.setShowCacheFolder(!showCacheFolder) },
                )
            }
            val songCacheLimitTitle = stringResource(R.string.song_cache_limit)
            row(songCacheLimitTitle, "cache", "space", "unlimited") {
                SliderRow(
                    icon = SfIcons.Storage,
                    title = songCacheLimitTitle,
                    subtitle = when {
                        cacheUnlimited -> stringResource(R.string.song_cache_unlimited_subtitle)
                        cacheLimitMb > CACHE_WARNING_MB ->
                            stringResource(R.string.song_cache_large_subtitle, cacheLimitLabel)
                        else -> stringResource(R.string.song_cache_limit_subtitle)
                    },
                    value = cacheLimitLabel,
                    sliderValue = cacheLimitMb.toFloat(),
                    onSliderValue = {
                        AppSettings.setAudioCacheLimitBytes(it.roundToInt().toLong() * 1024 * 1024)
                    },
                    valueRange = (AppSettings.DEFAULT_CACHE_LIMIT_BYTES / (1024 * 1024)).toFloat()..
                        CACHE_UNLIMITED_STOP_MB.toFloat(),
                    steps = 19,
                )
            }
            val clearSongCacheTitle = stringResource(R.string.clear_song_cache)
            row(clearSongCacheTitle, "cache", "free space") {
                SettingsRow(
                    icon = SfIcons.DeleteSweep,
                    title = clearSongCacheTitle,
                    subtitle = stringResource(R.string.clear_song_cache_subtitle),
                    onClick = { confirmClearSongCache = true },
                )
            }
            val clearImageCacheTitle = stringResource(R.string.clear_image_cache)
            row(clearImageCacheTitle, "cache", "artwork", "free space") {
                SettingsRow(
                    icon = SfIcons.DeleteSweep,
                    title = clearImageCacheTitle,
                    subtitle = stringResource(R.string.clear_image_cache_subtitle),
                    onClick = {
                        val loader = SingletonImageLoader.get(context)
                        loader.memoryCache?.clear()
                        loader.diskCache?.clear()
                        Toast.makeText(context, context.getString(R.string.image_cache_cleared), Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }


        // Only in a build that carries the watch app — see app/build.gradle.kts.
        // On the main page it is listed with the categories; here it answers
        // a search.
        if (searching && watchAvailable) {
            SearchableSettingsGroup(search) {
                row(stringResource(R.string.wear_os_section), "watch", "wear os", "galaxy watch", "pixel watch", "install") {
                    WearOsSettingsRow(onClick = onWearOs)
                }
            }
        }


        if (shows(SettingsCategory.YOUR_DATA)) SearchableSettingsGroup(search, header = stringResource(R.string.your_data)) {

            val replayTitle = stringResource(R.string.replay)
            row(replayTitle, "재생 기록", "stats", "history", "wrapped") {
                SettingsRow(
                    icon = SfIcons.BarChart,
                    title = replayTitle,
                    subtitle = stringResource(R.string.replay_subtitle),
                    onClick = onOpenReplay,
                )
            }
            val workOutGenresTitle = stringResource(R.string.work_out_genres)
            row(workOutGenresTitle, "genre", "replay") {
                SettingsRow(
                    icon = SfIcons.LocalOffer,
                    title = workOutGenresTitle,
                    subtitle = if (replayGenres) {
                        stringResource(R.string.replay_genres_enabled_subtitle)
                    } else {
                        stringResource(R.string.replay_genres_disabled_subtitle)
                    },
                    trailing = {
                        IosSwitch(
                            checked = replayGenres,
                            onCheckedChange = AppSettings::setReplayGenres,
                        )
                    },
                    onClick = { AppSettings.setReplayGenres(!replayGenres) },
                )
            }
            val exportDataTitle = stringResource(R.string.export_data)
            row(exportDataTitle, "backup") {
                SettingsRow(
                    icon = SfIcons.FileUpload,
                    title = exportDataTitle,
                    subtitle = exportStatus ?: stringResource(R.string.export_data_subtitle),
                    onClick = { exportPicker.launch(Backup.suggestedName()) },
                )
            }
            val importDataTitle = stringResource(R.string.import_data)
            row(importDataTitle, "backup", "restore") {
                SettingsRow(
                    icon = SfIcons.FileDownload,
                    title = importDataTitle,
                    subtitle = importStatus ?: stringResource(R.string.import_data_subtitle),
                    onClick = { confirmImport = true },
                )
            }
            val autoBackupTitle = stringResource(R.string.auto_backup_size)
            row(autoBackupTitle, "backup", "google", "drive", "백업", "자동") {
                com.music.bitchord.ui.components.AutoBackupSizeRow(autoBackupTitle)
            }
            val driveBackupTitle = stringResource(R.string.drive_backup_title)
            row(driveBackupTitle, "backup", "restore", "google", "drive", "cloud") {
                DriveBackupSettingsRow(title = driveBackupTitle, onClick = onDriveBackup)
            }
        }


        if (shows(SettingsCategory.MISCELLANEOUS)) SearchableSettingsGroup(search, header = stringResource(R.string.ko_cat_about)) {

            val updateCheckTitle = stringResource(R.string.update_check)
            row(updateCheckTitle, "update", "version", "업데이트", "버전") {
                com.music.bitchord.ui.components.UpdateCheckRow(updateCheckTitle)
            }
            val betaUpdatesTitle = stringResource(R.string.beta_updates)
            row(betaUpdatesTitle, "beta", "update", "version", "베타", "업데이트", "시험판") {
                com.music.bitchord.ui.components.BetaUpdatesRow(betaUpdatesTitle)
            }
            val whatsNewTitle = stringResource(R.string.whats_new_row)
            row(whatsNewTitle, "update", "what's new", "changelog", "업데이트", "새 기능", "변경 내역") {
                com.music.bitchord.ui.components.WhatsNewRow(whatsNewTitle)
            }
            val collabProbeTitle = stringResource(R.string.ko_collab_probe)
            griffin {
                row(collabProbeTitle, "collaborative", "playlist", "diagnostic", "공동", "재생목록", "진단", "확인") {
                    com.music.bitchord.ui.components.CollabProbeRow(collabProbeTitle)
                }
            }
            val aboutTitle = stringResource(R.string.about_griffin_row)
            row(aboutTitle, "about", "version", "license", "bitchord", "griffin", "정보", "버전", "라이선스", "그리핀") {
                com.music.bitchord.ui.components.AboutGriffinRow(aboutTitle)
            }
            val upstreamTitle = stringResource(R.string.upstream_project_row)
            row(upstreamTitle, "bitchord", "license", "source", "github", "비트코드", "원본", "라이선스", "소스") {
                com.music.bitchord.ui.components.UpstreamProjectRow(upstreamTitle)
            }
        }

        if (section == SettingsCategory.HELP) com.music.bitchord.ui.components.HelpPage(signedIn, onGuideShortcut)

        if (shows(SettingsCategory.LANGUAGE)) SearchableSettingsGroup(search, header = stringResource(R.string.language)) {
            val appLanguageTitle = stringResource(R.string.app_language)
            row(appLanguageTitle, "locale", "translate") {
                val selectedLanguage = AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag()
                    ?: Locale.getDefault().toLanguageTag()
                SettingsRow(
                    icon = SfIcons.Language,
                    title = appLanguageTitle,
                    subtitle = stringResource(languageDisplayNameRes(selectedLanguage)),
                    onClick = onAppLanguage,
                )
            }
        }

        // Read after every group above has had its turn at the query, which is
        // what makes this an accurate "nothing here" rather than a guess.
        if (searching && !search.anyMatch) {
            MessageState(stringResource(R.string.settings_search_empty, searchQuery))
        }

        // The version line is the page's colophon, not a setting: it belongs to
        // the whole list, so it goes when the list is narrowed to a few rows.
        if (section == null && searchQuery.isBlank()) {
        Text(
            text = buildAnnotatedString {
                // KO: Griffin's own line, then the credit to BitChord it is built on.
                append("griffin $version  ")
                val linkStyles = TextLinkStyles(
                    style = SpanStyle(
                        color = MaterialTheme.colorScheme.primary,
                        textDecoration = TextDecoration.Underline,
                    ),
                )
                withLink(LinkAnnotation.Url("https://github.com/Daechil/Griffin", linkStyles)) {
                    append("GitHub")
                }
                append("\nbased on bitchord  ")
                withLink(LinkAnnotation.Url("https://github.com/TeamBitChord/BitChord", linkStyles)) {
                    append("Source")
                }
                append("  ")
                withLink(LinkAnnotation.Url("https://github.com/kushagrasinghx", linkStyles)) {
                    append("Developer")
                }
                append("  ")
                withLink(LinkAnnotation.Url("https://discord.gg/pDdKfrdHY6", linkStyles)) {
                    append("Discord")
                }
                append("  ")
                withLink(LinkAnnotation.Url("https://bitchord.kushagrasingh.in/", linkStyles)) {
                    append("Website")
                }
                append("\n~YouTube Music & Listen Together Backend")
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 24.dp, bottom = 8.dp),
        )
        }
    }
    }
    if (jumpTargets != null) SettingsJumpChipsPinned(jumpTargets, scrollState, contentPadding)
    if (spotlightHost != null) SettingsSpotlightEffect(spotlightHost, scrollState, contentPadding, jumpTargets)
    }

    // Everything in the Cached songs folder goes with it, so say so first.
    if (confirmClearSongCache) {
        AlertDialog(
            onDismissRequest = { confirmClearSongCache = false },
            title = { Text(stringResource(R.string.clear_song_cache_title)) },
            text = { Text(stringResource(R.string.clear_song_cache_warning)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearSongCache = false
                    AudioCache.clear {
                        Toast.makeText(context, context.getString(R.string.song_cache_cleared), Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text(stringResource(R.string.clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearSongCache = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // Deleting also turns Automix and Karaoke off: left on, they would simply
    // download their models again.
    if (confirmDeleteAutomixModel) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAutomixModel = false },
            title = { Text(stringResource(R.string.automix_model_delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.automix_model_delete_warning,
                        (AutomixModels.presentBytes / 1_000_000).toInt(),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAutomixModel = false
                    AppSettings.setSmartFadeEnabled(false)
                    AppSettings.karaokeEnabled.value = false
                    AutomixModels.delete()
                }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAutomixModel = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // Asked before the picker opens rather than after a file is chosen: the
    // thing being confirmed is that this device's own history is about to be
    // thrown away, and that is true whichever file gets picked.
    if (confirmImport) {
        AlertDialog(
            onDismissRequest = { confirmImport = false },
            title = { Text(stringResource(R.string.import_backup_title)) },
            text = {
                Text(stringResource(R.string.import_backup_warning))
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmImport = false
                    importPicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                }) {
                    Text(stringResource(R.string.choose_file))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmImport = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showPerformanceWarning) {
        AlertDialog(
            onDismissRequest = { showPerformanceWarning = false },
            title = { Text(stringResource(R.string.high_performance_before_enabling)) },
            text = { Text(stringResource(R.string.high_performance_battery_warning)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPerformanceWarning = false
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", context.packageName, null)
                        }
                        val settingsIntent = intent.takeIf {
                            it.resolveActivity(context.packageManager) != null
                        } ?: Intent(Settings.ACTION_SETTINGS)
                        batterySettingsLauncher.launch(settingsIntent)
                    },
                ) {
                    Text(stringResource(R.string.open_battery_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = { showPerformanceWarning = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showPerformanceConfirmation) {
        AlertDialog(
            onDismissRequest = { showPerformanceConfirmation = false },
            title = { Text(stringResource(R.string.enable_high_performance_title)) },
            text = { Text(stringResource(R.string.enable_high_performance_confirmation)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPerformanceConfirmation = false
                        AppSettings.setHighPerformanceMode(true)
                    },
                ) {
                    Text(stringResource(R.string.enable))
                }
            },
            dismissButton = {
                TextButton(onClick = { showPerformanceConfirmation = false }) {
                    Text(stringResource(R.string.not_yet))
                }
            },
        )
    }

    if (showListenBrainzTokenDialog) {
        var tokenInput by remember { mutableStateOf(listenBrainzToken) }
        AlertDialog(
            onDismissRequest = { showListenBrainzTokenDialog = false },
            title = { Text(stringResource(R.string.listenbrainz_token)) },
            text = {
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    label = { Text(stringResource(R.string.api_token)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    AppSettings.setListenBrainzToken(tokenInput.trim())
                    showListenBrainzTokenDialog = false
                }) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showListenBrainzTokenDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** The key of the AI chosen in Settings; the other one's, if any, is not used. */
internal fun activeAiKey(provider: AiProviderId, claudeApiKey: String, geminiApiKey: String): String = when (provider) {
    AiProviderId.CLAUDE -> claudeApiKey
    AiProviderId.GEMINI -> geminiApiKey
}

/** "3 months of listening" — the unit a backup is actually measured in. */
internal fun Context.countOfMonths(months: Int): String = if (months == 0) {
    getString(R.string.no_listening_history)
} else {
    resources.getQuantityString(R.plurals.listening_month_count, months, months)
}

@Composable
private fun AudioQuality.localizedLabel(): String = stringResource(
    when (this) {
        AudioQuality.LOW -> R.string.low
        AudioQuality.MEDIUM -> R.string.medium
        AudioQuality.HIGH -> R.string.high
        AudioQuality.LOSSLESS -> R.string.lossless
    },
)

@Composable
private fun DownloadQuality.localizedLabel(): String = stringResource(
    when (this) {
        DownloadQuality.STANDARD -> R.string.standard
        DownloadQuality.HIGH -> R.string.high
        DownloadQuality.LOSSLESS -> R.string.lossless
    },
)

@Composable
private fun ThemeMode.localizedLabel(): String = stringResource(
    when (this) {
        ThemeMode.SYSTEM -> R.string.system
        ThemeMode.LIGHT -> R.string.light
        ThemeMode.DARK -> R.string.dark
    },
)

@Composable
private fun PlayerTheme.localizedLabel(): String = stringResource(
    when (this) {
        PlayerTheme.DEFAULT -> R.string.player_theme_default
        PlayerTheme.LEGACY -> R.string.player_theme_legacy
        PlayerTheme.SIMPLE -> R.string.player_theme_simple
    },
)

@Composable
private fun PlayerTheme.description(): String = stringResource(
    when (this) {
        PlayerTheme.DEFAULT -> R.string.player_theme_default_subtitle
        PlayerTheme.LEGACY -> R.string.player_theme_legacy_subtitle
        PlayerTheme.SIMPLE -> R.string.player_theme_simple_subtitle
    },
)

@Composable
private fun AppFont.localizedLabel(): String = stringResource(
    when (this) {
        AppFont.DEFAULT -> R.string.font_default
        AppFont.LEGACY -> R.string.font_legacy
        AppFont.SYSTEM -> R.string.ko_font_system
    },
)

/** The typeface each [AppFont] sets, named under its label. */
@Composable
private fun AppFont.description(): String = stringResource(
    when (this) {
        AppFont.DEFAULT -> R.string.font_default_subtitle
        AppFont.LEGACY -> R.string.font_legacy_subtitle
        AppFont.SYSTEM -> R.string.ko_font_system_subtitle
    },
)

@Composable
private fun AutomixPerformanceMode.localizedLabel(): String = stringResource(
    when (this) {
        AutomixPerformanceMode.EFFICIENT -> R.string.automix_mode_efficient
        AutomixPerformanceMode.BALANCED -> R.string.automix_mode_balanced
        AutomixPerformanceMode.PERFORMANCE -> R.string.automix_mode_performance
    },
)

/**
 * Hands the device's own effect panel this app's audio session.
 *
 * Shared with [EqualizerScreen], which offers the same escape hatch a second
 * time next to the equaliser it might be an alternative to.
 */
internal fun openEqualizer(context: Context, sessionId: Int) {
    val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
        putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
        putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
        putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(context, context.getString(R.string.no_equalizer), Toast.LENGTH_SHORT).show()
    }
}

/** Above this, the cache limit slider's subtitle warns rather than reassures. */
private const val CACHE_WARNING_MB = 2048

/**
 * Where the cache limit slider's "Unlimited" stop sits: one 512MB step past
 * [AppSettings.MAX_CACHE_LIMIT_BYTES], so the fixed sizes keep their positions.
 */
private const val CACHE_UNLIMITED_STOP_MB = 10 * 1024 + 512

/** "512 MB", "2 GB", "2.5 GB" — whichever reads more naturally at that size. */
private fun formatCacheSize(mb: Int): String {
    if (mb < 1024) return "$mb MB"
    val gb = mb / 1024f
    return if (gb == gb.toInt().toFloat()) "${gb.toInt()} GB" else "%.1f GB".format(Locale.ROOT, gb)
}

/** Who you're signed in as, straight from YouTube Music's account menu. */
@Composable
internal fun AccountCard(
    signedIn: Boolean,
    account: Account?,
    onSignIn: () -> Unit,
    onClick: (() -> Unit)? = null,
    /** Sits inside a [SettingsGroup] that already supplies the card, so draws none of its own. */
    grouped: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (grouped) {
                    Modifier
                } else {
                    Modifier
                        .padding(horizontal = GROUP_INSET)
                        .clip(GroupShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                },
            )
            .then(
                when {
                    signedIn && onClick != null -> Modifier.clickable(onClick = onClick)
                    !signedIn -> Modifier.clickable(onClick = onSignIn)
                    else -> Modifier
                },
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (account?.thumbnailUrl != null) {
            AsyncImage(
                model = account.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(52.dp).clip(CircleShape).thumbnailBorder(CircleShape),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    SfIcons.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = account?.name
                    ?: stringResource(if (signedIn) R.string.signed_in else R.string.not_signed_in),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = account?.email?.takeIf { it.isNotBlank() }
                    ?: stringResource(
                        if (signedIn) R.string.youtube_music_account else R.string.tap_to_sign_in_google,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!signedIn) {
            Spacer(Modifier.width(8.dp))
            Chevron()
        }
    }
}

/**
 * A setting the bit-perfect output bypasses, faded and closed to touch while
 * that output is ready. With the mode on but its DAC unplugged the setting
 * works, and looks it.
 *
 * Only the touches that would change something are taken, so the page still
 * scrolls when a swipe starts on one of these rows: the press and the
 * release (no ripple, no click, no switch flip) and a sideways drag (no
 * slider). A vertical drag is left alone, and the list's scrolling still
 * starts from a press that was taken, so it scrolls as from any other row.
 */
@Composable
private fun BypassedByBitPerfect(bypassed: Boolean, content: @Composable () -> Unit) {
    val alpha by animateFloatAsState(if (bypassed) 0.38f else 1f, label = "bypassed")
    // A Column, not a Box: a row can be several stacked pieces (a title row
    // and its control), and a Box would draw them over one another.
    Column(
        Modifier
            .alpha(alpha)
            .then(
                if (bypassed) {
                    Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
                            var sideways: Boolean? = null
                            var travel = Offset.Zero
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { change ->
                                    when {
                                        change.changedToUpIgnoreConsumed() -> change.consume()
                                        change.positionChanged() -> {
                                            travel += change.positionChange()
                                            if (sideways == null && travel.getDistance() > viewConfiguration.touchSlop / 2) {
                                                sideways = abs(travel.x) > abs(travel.y)
                                            }
                                            if (sideways == true) change.consume()
                                        }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        content()
    }
}

@Composable
private fun BitPerfectMode.localizedLabel(): String = stringResource(
    when (this) {
        BitPerfectMode.OFF -> R.string.off
        BitPerfectMode.USB_ANDROID -> R.string.bit_perfect_mode_usb_android
        BitPerfectMode.DAP_EXCLUSIVE -> R.string.bit_perfect_mode_dap_exclusive
        BitPerfectMode.USB_DIRECT -> R.string.bit_perfect_mode_usb_direct
    },
)

/** Whether this phone can use [this] at all, independent of what is plugged in. */
private val BitPerfectMode.isSupported: Boolean
    get() = when (this) {
        BitPerfectMode.OFF -> true
        BitPerfectMode.USB_ANDROID -> Build.VERSION.SDK_INT >= 34
        BitPerfectMode.DAP_EXCLUSIVE -> Build.VERSION.SDK_INT >= 27
        BitPerfectMode.USB_DIRECT -> true
    }

@Composable
private fun BitPerfectMode.description(): String = stringResource(
    when {
        this == BitPerfectMode.USB_ANDROID && !isSupported -> R.string.bit_perfect_requires_android_14
        this == BitPerfectMode.DAP_EXCLUSIVE && !isSupported -> R.string.bit_perfect_requires_android_8_1
        this == BitPerfectMode.OFF -> R.string.bit_perfect_mode_off_subtitle
        this == BitPerfectMode.USB_ANDROID -> R.string.bit_perfect_mode_usb_android_subtitle
        this == BitPerfectMode.USB_DIRECT -> R.string.bit_perfect_mode_usb_direct_subtitle
        else -> R.string.bit_perfect_mode_dap_exclusive_subtitle
    },
)

/**
 * What the exclusive output is doing now, rather than what was asked of it:
 * a mode can be on while the playing track still goes through the mixer.
 */
@Composable
private fun bitPerfectSubtitle(mode: BitPerfectMode, status: BitPerfectOutput.Status): String = when {
    mode == BitPerfectMode.OFF || !mode.isSupported -> mode.description()
    status.active && status.dacLimited -> stringResource(
        R.string.bit_perfect_status_dac_limited,
        status.deviceName.orEmpty(),
        "%.1f".format(status.sampleRateHz / 1000.0),
        status.outputBits,
    )
    status.active && !status.exact -> stringResource(
        R.string.bit_perfect_status_inexact,
        status.deviceName.orEmpty(),
    )
    status.active -> stringResource(
        R.string.bit_perfect_status_active,
        status.deviceName.orEmpty(),
        "%.1f".format(status.sampleRateHz / 1000.0),
        status.outputBits,
    )
    status.fallbackReason != null -> stringResource(R.string.bit_perfect_status_unavailable, status.fallbackReason)
    else -> stringResource(R.string.bit_perfect_status_waiting)
}

// ---- Building blocks --------------------------------------------------------

internal val GroupShape = RoundedCornerShape(14.dp)
internal val GROUP_INSET = 16.dp
internal val ROW_INSET = 16.dp
internal val ICON_SIZE = 22.dp
internal val ICON_GAP = 14.dp

/** Where a row's text starts — dividers are inset to match, as on iOS. */
internal val TEXT_INSET = ROW_INSET + ICON_SIZE + ICON_GAP

/**
 * What is typed into the field under the Settings title, and whether anything
 * on the screen has answered to it.
 *
 * A blank query matches everything, so the screen with the field untouched is
 * the screen as it was before there was a field. Rows ask [matches] as they
 * are composed; the empty state at the foot of the list reads [anyMatch] after
 * every group has had its turn, which is why this is made fresh on each pass
 * rather than remembered.
 */
private class SettingsSearch(
    // Trimmed where it is matched, because a trailing space is a typo rather than a
    // search for something ending in one — and on a phone keyboard it is one keystroke
    // away from every word typed.
    private val query: String,
    /** Drawing one category's page rather than the main one: its top bar names it. */
    val inPage: Boolean = false,
) {
    var anyMatch = false
        private set

    fun matches(vararg keywords: String?): Boolean {
        // KO: by a setting's old name too; see SettingsWords.
        val hit = SettingsWords.matches(query, keywords.asList())
        if (hit) anyMatch = true
        return hit
    }
}

/**
 * KO: 무손실 재생 — auto verify ([LosslessAutoVerify]) and read-ahead / wait
 * ([com.music.bitchord.playback.ReadAhead]). Short titles so the Griffin tag fits beside them;
 * the step choices are chips rather than a tap that cycles.
 */
@Composable
private fun SettingsGroupScope.losslessPlaybackRows(askNotifications: () -> Unit) {
    val context = LocalContext.current
    val on by LosslessAutoVerify.enabled.collectAsStateWithLifecycle()
    var notificationsAllowed by remember {
        mutableStateOf(
            LosslessReminderAlarms.canShowVerifyNotification(context, LosslessReminderAlarms.CHANNEL_PROGRESS_ID) &&
                LosslessReminderAlarms.canShowVerifyNotification(context, LosslessReminderAlarms.CHANNEL_ID),
        )
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsAllowed =
            LosslessReminderAlarms.canShowVerifyNotification(context, LosslessReminderAlarms.CHANNEL_PROGRESS_ID) &&
                LosslessReminderAlarms.canShowVerifyNotification(context, LosslessReminderAlarms.CHANNEL_ID)
    }
    val toggleAutoVerify: (Boolean) -> Unit = { enabled ->
        LosslessAutoVerify.setEnabled(enabled)
        if (enabled) askNotifications()
    }
    val verifyTitle = stringResource(R.string.lossless_auto_verify)
    row(verifyTitle, "lossless", "flac", "tidal", "qobuz", "verify", "무손실", "인증") {
        SettingsRow(
            icon = SfIcons.Cached,
            title = verifyTitle,
            subtitle = stringResource(if (on) R.string.lossless_auto_verify_on else R.string.lossless_auto_verify_off),
            trailing = { IosSwitch(checked = on, onCheckedChange = toggleAutoVerify) },
            onClick = { toggleAutoVerify(!on) },
        )
    }
    if (on && !notificationsAllowed) {
        val notificationsOffTitle = stringResource(R.string.lossless_verify_notifications_off_title)
        row(notificationsOffTitle, "lossless", "notification", "알림", "무손실", "인증") {
            SettingsRow(
                icon = SfIcons.ErrorOutline,
                title = notificationsOffTitle,
                subtitle = stringResource(R.string.lossless_verify_notifications_off_body),
                onClick = {
                    val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                },
            )
        }
    }
    val ahead by AppSettings.losslessReadAhead.collectAsStateWithLifecycle()
    val whenBuffered by AppSettings.losslessReadAheadWhenBuffered.collectAsStateWithLifecycle()
    val meteredOne by AppSettings.losslessReadAheadMeteredOne.collectAsStateWithLifecycle()
    val wait by AppSettings.losslessWaitSeconds.collectAsStateWithLifecycle()
    val off = stringResource(R.string.lossless_off_short)
    val aheadTitle = stringResource(R.string.lossless_read_ahead)
    val aheadSteps = (0..com.music.bitchord.playback.ReadAhead.MAX).toList()
    val aheadLabels = aheadSteps.map { if (it == 0) off else stringResource(R.string.lossless_tracks, it) }
    val aheadSubtitle = if (ahead == 0) stringResource(R.string.lossless_read_ahead_off) else stringResource(R.string.lossless_read_ahead_on, ahead)
    row(aheadTitle, "lossless", "flac", "tidal", "qobuz", "read ahead", "무손실", "미리") {
        SettingsRow(
            icon = SfIcons.Download,
            title = aheadTitle,
            subtitleContent = {
                ChoiceChips(aheadSubtitle, aheadLabels, aheadSteps.indexOf(ahead)) {
                    AppSettings.setLosslessReadAhead(aheadSteps[it])
                }
            },
        )
    }
    if (ahead > 0) {
        val timingTitle = stringResource(R.string.lossless_read_ahead_timing)
        val timingSubtitle = stringResource(
            if (whenBuffered) R.string.lossless_read_ahead_timing_buffered else R.string.lossless_read_ahead_timing_now,
        )
        val timingLabels = listOf(
            stringResource(R.string.lossless_timing_now_short),
            stringResource(R.string.lossless_timing_buffered_short),
        )
        row(timingTitle, "lossless", "flac", "무손실", "미리", "시점") {
            SettingsRow(
                icon = SfIcons.Clock,
                title = timingTitle,
                subtitleContent = {
                    ChoiceChips(timingSubtitle, timingLabels, if (whenBuffered) 1 else 0) {
                        AppSettings.setLosslessReadAheadWhenBuffered(it == 1)
                    }
                },
            )
        }
        val meteredTitle = stringResource(R.string.lossless_read_ahead_metered)
        row(meteredTitle, "lossless", "flac", "mobile data", "무손실", "모바일 데이터") {
            SettingsRow(
                icon = SfIcons.SignalCellularAlt,
                title = meteredTitle,
                subtitle = stringResource(R.string.lossless_read_ahead_metered_body),
                trailing = { IosSwitch(checked = meteredOne, onCheckedChange = AppSettings::setLosslessReadAheadMeteredOne) },
                onClick = { AppSettings.setLosslessReadAheadMeteredOne(!meteredOne) },
            )
        }
    }
    val waitTitle = stringResource(R.string.lossless_wait)
    val waitSteps = com.music.bitchord.playback.ReadAhead.WAIT_STEPS
    val waitLabels = waitSteps.map { if (it == 0) off else stringResource(R.string.lossless_seconds, it) }
    val waitSubtitle = if (wait == 0) stringResource(R.string.lossless_wait_off) else stringResource(R.string.lossless_wait_on, wait)
    row(waitTitle, "lossless", "flac", "wait", "무손실", "기다리기") {
        SettingsRow(
            icon = SfIcons.SleepTimer,
            title = waitTitle,
            subtitleContent = {
                ChoiceChips(waitSubtitle, waitLabels, waitSteps.indexOf(wait)) {
                    AppSettings.setLosslessWaitSeconds(waitSteps[it])
                }
            },
        )
    }
}

/** KO: 가사 자동 번역 — a switch, then (when on) Claude only or Claude else Google; asked from the service, see AutoLyricsTranslation. */
@Composable
private fun SettingsGroupScope.autoTranslationRow() {
    val mode by AppSettings.autoTranslation.collectAsStateWithLifecycle()
    val on = mode != AppSettings.AUTO_TRANSLATE_OFF
    // Turned on, Claude still goes first; Google only steps in when Claude can't.
    val toggle = { AppSettings.setAutoTranslation(if (on) AppSettings.AUTO_TRANSLATE_OFF else AppSettings.AUTO_TRANSLATE_ANY) }
    val title = stringResource(R.string.auto_translation)
    row(title, "lyrics", "translate", "auto", "claude", "google", "자동", "번역", "가사") {
        SettingsRow(
            icon = SfIcons.Translate,
            title = title,
            subtitle = stringResource(R.string.auto_translation_subtitle),
            trailing = { IosSwitch(checked = on, onCheckedChange = { toggle() }) },
            onClick = toggle,
        )
    }
    if (on) {
        val engineTitle = stringResource(R.string.auto_translation_engine)
        row(engineTitle, "lyrics", "translate", "auto", "claude", "google", "자동", "번역", "방법") {
            SettingsRow(
                icon = SfIcons.AutoAwesome,
                title = engineTitle,
                subtitleContent = {
                    ChoiceChips(
                        subtitle = stringResource(
                            if (mode == AppSettings.AUTO_TRANSLATE_CLAUDE) R.string.auto_translation_claude else R.string.auto_translation_any,
                        ),
                        labels = listOf(
                            stringResource(R.string.auto_translation_claude_short),
                            stringResource(R.string.auto_translation_any_short),
                        ),
                        selected = if (mode == AppSettings.AUTO_TRANSLATE_CLAUDE) 0 else 1,
                    ) { AppSettings.setAutoTranslation(if (it == 0) AppSettings.AUTO_TRANSLATE_CLAUDE else AppSettings.AUTO_TRANSLATE_ANY) }
                },
            )
        }
    }
}

/** KO: one line saying what the choice in force does, then the choices as chips. */
@Composable
private fun ChoiceChips(subtitle: String, labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEachIndexed { index, label ->
            com.music.bitchord.ui.components.FilterChip(label, selected = index == selected) { onPick(index) }
        }
    }
}

/** Collects the rows of one group that survived the search. */
private class SettingsGroupScope(
    private val search: SettingsSearch,
    private val header: String?,
) {
    class Entry(val divided: Boolean, val content: @Composable () -> Unit, val griffin: Boolean = false, val focus: SettingsFocus? = null)

    val entries = mutableListOf<Entry>()

    /** KO: whether the rows being added are this build's own; see [griffin]. */
    var griffinRows = false

    /**
     * KO: rows only this build has. They are drawn with a Griffin tag, and searching
     * "griffin" (or 그리핀) lists them all.
     */
    inline fun griffin(rows: SettingsGroupScope.() -> Unit) {
        griffinRows = true
        rows()
        griffinRows = false
    }

    /**
     * One searchable setting. [keywords] is everything somebody might type
     * looking for it: its title at least, plus whatever its subtitle or the
     * controls under it say that the title doesn't — "Spotify", say, for the
     * canvas link that lives under Animated cover art.
     *
     * [divided] is false for the rows drawn as part of the row above them
     * rather than as settings in their own right, so they keep hugging their
     * parent when both survive the filter.
     */
    fun row(
        vararg keywords: String?,
        divided: Boolean = true,
        focus: SettingsFocus? = null,
        content: @Composable () -> Unit,
    ) {
        // The header counts for every row beneath it: searching "playback"
        // should turn up the playback group entire, not nothing at all.
        val all = if (griffinRows) arrayOf(*keywords, "griffin", "그리핀") else keywords
        if (search.matches(header, *all)) entries += Entry(divided, content, griffinRows, focus)
    }
}

/**
 * A [SettingsGroup] whose rows are filtered by the search field, and which
 * takes itself off the screen when none of them are left. Dividers fall
 * between the rows that survived rather than around the gaps left by the ones
 * that didn't, so a filtered card is indistinguishable from a hand-written one.
 *
 * Inline so [content] is not a restartable lambda of its own. It only collects
 * rows into [SettingsGroupScope.entries], and drawing them happens here: as its
 * own recompose scope, a setting it reads — Automix hiding the crossfade
 * slider, say — re-ran it alone, filling a list nothing redrew, and the row
 * only came or went whenever something else recomposed the screen.
 */
@Composable
private inline fun SearchableSettingsGroup(
    search: SettingsSearch,
    header: String? = null,
    footer: String? = null,
    topSpacing: Dp = 26.dp,
    /**
     * Keeps [header] on the category's own page. For a page of several groups,
     * where each header names its part rather than repeating the page title,
     * and dropping them left the cards stacked against each other.
     */
    headerInPage: Boolean = false,
    /** KO: the card as a whole, a [SettingsSpotlight] target. */
    groupFocus: SettingsFocus? = null,
    content: @Composable SettingsGroupScope.() -> Unit,
) {
    val scope = SettingsGroupScope(search, header)
    scope.content()
    if (scope.entries.isEmpty()) return
    // A category's page is titled by its large heading; the header over its
    // first card would only say the same word again. The card takes the
    // header's place, straight under the heading, as on Account's page.
    val inPageHeader = header != null && search.inPage && !headerInPage
    SettingsGroup(
        header = header.takeUnless { inPageHeader },
        footer = footer,
        topSpacing = if (inPageHeader) 0.dp else topSpacing,
        // Passed down, not applied here: this body is inlined at every group on the page.
        focus = groupFocus,
    ) {
        scope.entries.forEachIndexed { index, entry ->
            when {
                index > 0 && entry.divided -> RowDivider()
                // An undivided row is drawn tight to the top because something
                // it belongs to is usually above it. Filtered down to itself it
                // has nothing to sit under, so it is given that room back.
                index == 0 && !entry.divided -> Spacer(Modifier.height(10.dp))
            }
            CompositionLocalProvider(LocalSubRowStandalone provides entry.divided, LocalGriffinRow provides entry.griffin) {
                SettingsSpotlightEntry(entry.focus, entry.content)
            }
        }
    }
}

/**
 * The large heading a Settings page leads with, under the bar's own small one —
 * the main page's "Settings", and every page opened from it.
 */
@Composable
internal fun SettingsPageTitle(text: String) {
    // The back button floats over the page with no bar behind it, so the title would slide up under it, and
    // a page only a little longer than the screen comes to rest just there. It is gone by the time it gets there.
    val buttonBottom = with(LocalDensity.current) { topBarControlBottom().toPx() }
    val fadeRoom = with(LocalDensity.current) { (topBarContentPadding() + TITLE_TOP).toPx() } - buttonBottom
    var top by remember { mutableFloatStateOf(Float.POSITIVE_INFINITY) }
    Text(
        text = text,
        style = MaterialTheme.typography.displayLarge,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier
            .padding(start = 20.dp, end = 20.dp, top = TITLE_TOP, bottom = 14.dp)
            .onGloballyPositioned { top = it.positionInWindow().y }
            .graphicsLayer { alpha = titleAlpha(top - buttonBottom, fadeRoom) },
    )
}

private val TITLE_TOP = 8.dp

/**
 * One inset card of rows, with an uppercase header above and an optional
 * plain-language [footer] below. Rows are separated by [RowDivider].
 */
@Composable
internal fun SettingsGroup(
    header: String? = null,
    footer: String? = null,
    /** Room above the card, where there is no [header] to provide it. */
    topSpacing: Dp = 26.dp,
    /** KO: the card as a [SettingsSpotlight] target, drawn under [GroupShape] so the shimmer keeps its corners. */
    focus: SettingsFocus? = null,
    content: @Composable () -> Unit,
) {
    if (header != null) {
        Text(
            text = header.uppercase(Locale.ROOT),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(
                start = GROUP_INSET + 4.dp,
                end = GROUP_INSET,
                top = 26.dp,
                bottom = 8.dp,
            ).jumpTarget(header),
        )
    } else {
        Spacer(Modifier.height(topSpacing))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = GROUP_INSET)
            .clip(GroupShape)
            .then(Modifier.settingsSpotlight(focus))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        content()
    }
    if (footer != null) {
        Text(
            text = footer,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(
                start = GROUP_INSET + 4.dp,
                end = GROUP_INSET + 4.dp,
                top = 6.dp,
                bottom = 4.dp,
            ),
        )
    }
}

@Composable
internal fun RowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = TEXT_INSET),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outline,
    )
}

/**
 * A row's description with what tapping the row does set under it in
 * [actionColor] — for rows whose action is too long to sit on the right.
 */
@Composable
private fun SubtitleWithAction(
    subtitle: String,
    action: String,
    actionColor: Color = MaterialTheme.colorScheme.primary,
) {
    Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = action,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
        color = actionColor,
        modifier = Modifier.padding(top = 6.dp),
    )
}

/**
 * The standard row: glyph, title, optional subtitle, and on the right either
 * [trailing] (a switch, say) or the current [value] followed by a chevron.
 *
 * [iconPainter] is for the handful of rows whose glyph is a drawable rather
 * than a Material icon — the Dolby double-D, which is a mark and not something
 * to approximate with the nearest speaker outline. Exactly one of it and [icon]
 * is expected; the painter wins where both are given.
 *
 * [iconContent] takes the glyph's place outright — the account row's avatar —
 * and wins over both.
 */
@Composable
internal fun SettingsRow(
    icon: ImageVector? = null,
    title: String,
    subtitle: String? = null,
    subtitleContent: (@Composable () -> Unit)? = null,
    value: String? = null,
    badge: String? = null,
    enabled: Boolean = true,
    iconPainter: Painter? = null,
    iconContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null && enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .alpha(if (enabled) 1f else 0.45f)
            .heightIn(min = 52.dp)
            .padding(horizontal = ROW_INSET, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconContent != null) {
            iconContent()
        } else if (iconPainter != null) {
            Icon(
                painter = iconPainter,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(ICON_SIZE),
            )
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(ICON_SIZE),
            )
        }
        Spacer(Modifier.width(ICON_GAP))
        Column(Modifier.weight(1f)) {
            // A long title keeps its words; the tag and badge wrap under it instead.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (LocalGriffinRow.current) GriffinTag()
                if (badge != null) Badge(badge)
            }
            if (subtitleContent != null) {
                subtitleContent()
            } else if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        if (trailing != null) {
            trailing()
        } else if (value != null || onClick != null) {
            if (value != null) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 120.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Chevron()
        }
    }
}

/**
 * Whether the [SettingsSubRow] being drawn is a row of its own, under a
 * divider or at the top of its card, rather than hanging off the row above.
 * Set per row by [SearchableSettingsGroup], which knows which rows are divided.
 */
private val LocalSubRowStandalone = staticCompositionLocalOf { false }

/** KO: whether the row being drawn is one of this build's own; see [SettingsGroupScope.griffin]. */
private val LocalGriffinRow = staticCompositionLocalOf { false }

/** KO: the small "Griffin" mark beside a row's title. */
@Composable
private fun GriffinTag() {
    Text(
        text = "Griffin",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        modifier = Modifier
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(50))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/**
 * A toggle that reads as part of the option above it rather than a setting
 * of its own: no icon, no divider, and pulled up close against its parent
 * instead of getting the same breathing room a full [SettingsRow] gets.
 *
 * Also drawn as a plain toggle row of its own, under a divider. There it gets
 * the same gap above its title as below it, or the title sits on the line.
 */
@Composable
internal fun SettingsSubRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    badge: String? = null,
    subtitle: String? = null,
    enabled: Boolean = true,
    /**
     * Lined up under the parent row's title rather than its icon, with room
     * for a two-line title and a gap before the switch — the KO page's own
     * sub-rows; upstream's keep their look.
     */
    aligned: Boolean = false,
    indent: Dp = 0.dp,
    titleMaxLines: Int = 2,
    subtitleEndPadding: Dp = 0.dp,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .alpha(if (enabled) 1f else 0.45f)
            .padding(
                start = ROW_INSET + if (aligned) ICON_SIZE + ICON_GAP else indent,
                end = ROW_INSET,
                top = if (LocalSubRowStandalone.current) 10.dp else 0.dp,
                bottom = if (aligned) 12.dp else 10.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Badge(badge)
                }
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    modifier = Modifier.padding(end = subtitleEndPadding),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        IosSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

/** Marks the connection whose ceiling is actually in force right now. */
@Composable
internal fun Badge(text: String) {
    Text(
        text = text.uppercase(Locale.ROOT),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
internal fun Chevron() {
    Icon(
        SfIcons.ChevronRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.size(20.dp),
    )
}

/** A continuous setting: label and current value on one line, track beneath. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SliderRow(
    icon: ImageVector,
    title: String,
    value: String,
    sliderValue: Float,
    onSliderValue: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    subtitle: String? = null,
) {
    val colors = SliderDefaults.colors(
        thumbColor = MaterialTheme.colorScheme.primary,
        activeTrackColor = MaterialTheme.colorScheme.primary,
        inactiveTrackColor = MaterialTheme.colorScheme.outline,
    )
    Column(Modifier.padding(start = ROW_INSET, end = ROW_INSET, top = 12.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(ICON_SIZE),
            )
            Spacer(Modifier.width(ICON_GAP))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = sliderValue,
            onValueChange = onSliderValue,
            valueRange = valueRange,
            steps = steps,
            colors = colors,
            // Bare track: the step ticks and the end-stop dot are noise when the
            // value is already spelled out on the line above.
            track = { state ->
                SliderDefaults.Track(
                    sliderState = state,
                    colors = colors,
                    drawStopIndicator = null,
                    drawTick = { _, _ -> },
                )
            },
            modifier = Modifier.padding(start = ICON_SIZE + ICON_GAP),
        )
    }
}

/** Sign out: centered, accent-coloured, no glyph — the shape of a real one. */
@Composable
internal fun DestructiveRow(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/**
 * Sliding pill selector, for the handful of settings with two or three states —
 * and the Search tab's source switcher. See [PillSegmentedControl].
 */
@Composable
internal fun SegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    disabled: Set<Int> = emptySet(),
) {
    PillSegmentedControl(options, selectedIndex, onSelect, modifier, enabled, disabled)
}

// ---- Pages ------------------------------------------------------------------

/**
 * The groups of Settings that are pages of their own, in the order the main
 * page lists them. Account, Listen Together and Audio quality aren't here:
 * they stay on the main page, where they always were.
 */
enum class SettingsCategory(@param:StringRes val title: Int) {
    // KO: in groups by what they are for, the ones looked for most first. This build's
    // own rows sit among them with a Griffin tag; KO_FEATURES is its Claude page.
    PLAYBACK(R.string.playback),
    LYRICS(R.string.ko_cat_lyrics),
    KO_FEATURES(R.string.ko_cat_claude),
    PLAYER(R.string.ko_cat_player),
    CONTENT_PREFERENCES(R.string.ko_cat_home),
    APPEARANCE(R.string.appearance),
    LOCK_SCREEN(R.string.lock_screen),
    DOWNLOADS(R.string.downloads),
    LOCAL_MUSIC(R.string.local_music),
    STORAGE(R.string.storage),
    NETWORK(R.string.network),
    YOUR_DATA(R.string.your_data),
    PERFORMANCE(R.string.performance),
    LANGUAGE(R.string.language),
    MISCELLANEOUS(R.string.ko_cat_about),
    HELP(R.string.help_title),
    ;

    val icon: ImageVector
        get() = when (this) {
            PLAYBACK -> SfIcons.PlayCircle
            LYRICS -> com.music.bitchord.ui.icons.BitChordIcons.Lyrics
            KO_FEATURES -> SfIcons.AutoAwesome
            PLAYER -> SfIcons.Album
            CONTENT_PREFERENCES -> com.music.bitchord.ui.icons.BitChordIcons.Home
            APPEARANCE -> SfIcons.Appearance
            LOCK_SCREEN -> SfIcons.Lock
            DOWNLOADS -> SfIcons.Download
            LOCAL_MUSIC -> SfIcons.LibraryMusic
            STORAGE -> SfIcons.Storage
            NETWORK -> SfIcons.Dns
            YOUR_DATA -> SfIcons.YourData
            PERFORMANCE -> SfIcons.Performance
            LANGUAGE -> SfIcons.Language
            MISCELLANEOUS -> SfIcons.Info
            HELP -> SfIcons.Help
        }

    /** Pages of several groups, which get the chips to jump between them. */
    val sectioned: Boolean get() = this in setOf(PLAYBACK, LYRICS, KO_FEATURES, PLAYER)
}

/** KO: what finds Settings › 도움말과 안내, besides its name. */
internal val HELP_SEARCH_WORDS = arrayOf("도움말", "안내", "가이드", "튜토리얼", "처음", "help", "guide", "tips", "tutorial")

/** The settings whose options are a page of their own — see [SettingsChoicePage]. */
enum class SettingsChoiceKind(@param:StringRes val title: Int) {
    AUDIO_QUALITY_WIFI(R.string.on_wifi),
    AUDIO_QUALITY_CELLULAR(R.string.on_mobile_data),
    DOWNLOAD_QUALITY(R.string.download_quality),
    AUTOMIX_PERFORMANCE(R.string.automix_performance),
    BIT_PERFECT(R.string.bit_perfect_output),
    FONT(R.string.font),
}

/** The main page's list of categories: a glyph and a name each, and a chevron into it. */
@Composable
private fun SettingsCategoryList(onOpen: (SettingsCategory) -> Unit) {
    SettingsGroup {
        // KO: help has a row of its own further up; see HELP_SEARCH_WORDS.
        (SettingsCategory.entries - SettingsCategory.HELP).forEachIndexed { index, category ->
            if (index > 0) RowDivider()
            SettingsRow(
                icon = category.icon,
                title = stringResource(category.title),
                onClick = { onOpen(category) },
            )
        }
    }
}

/**
 * One of [SettingsChoiceKind]'s settings as a page: its options in a card,
 * the one in force ticked, and what the choice is about in the footer. A pick
 * is saved at once and [onChosen] then leaves the page, as the drawer this
 * replaces closed on one.
 */
@Composable
fun SettingsChoicePage(
    choice: SettingsChoiceKind,
    onChosen: () -> Unit,
    /** Asks before a bit-perfect mode is turned on — see [SettingsScreen]. */
    onConfirmBitPerfect: (BitPerfectMode) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(choice.title))
        when (choice) {
            SettingsChoiceKind.AUDIO_QUALITY_WIFI, SettingsChoiceKind.AUDIO_QUALITY_CELLULAR -> {
                val wifi = choice == SettingsChoiceKind.AUDIO_QUALITY_WIFI
                val wifiQuality by AppSettings.audioQualityWifi.collectAsStateWithLifecycle()
                val cellularQuality by AppSettings.audioQualityCellular.collectAsStateWithLifecycle()
                ChoiceGroup(
                    // Best first — the option most people want shouldn't be last.
                    options = AudioQuality.entries.reversed(),
                    selected = if (wifi) wifiQuality else cellularQuality,
                    label = { it.localizedLabel() },
                    detail = { stringResource(R.string.quality_hourly, it.detail, it.hourly) },
                    footer = stringResource(
                        R.string.audio_quality_connection,
                        stringResource(if (wifi) R.string.wifi else R.string.mobile_data).lowercase(Locale.getDefault()),
                    ),
                ) { quality ->
                    // Writes the one ceiling being edited and nothing else —
                    // which sources a rung consults is read per stream off the
                    // connection in force; see [AudioQuality.permits].
                    if (wifi) AppSettings.setAudioQualityWifi(quality) else AppSettings.setAudioQualityCellular(quality)
                    onChosen()
                }
            }

            // Priced per track rather than per hour, unlike the streaming
            // ceilings: a stream is paid for again on every replay, a download
            // once. Same list, different question.
            SettingsChoiceKind.DOWNLOAD_QUALITY -> {
                val selected by AppSettings.downloadQuality.collectAsStateWithLifecycle()
                ChoiceGroup(
                    options = DownloadQuality.entries.reversed(),
                    selected = selected,
                    label = { it.localizedLabel() },
                    detail = { stringResource(R.string.quality_per_track, it.detail, it.perTrack) },
                    footer = stringResource(R.string.download_quality_dialog_subtitle),
                ) { quality ->
                    AppSettings.setDownloadQuality(quality)
                    onChosen()
                }
            }

            SettingsChoiceKind.AUTOMIX_PERFORMANCE -> {
                val selected by AppSettings.automixPerformanceMode.collectAsStateWithLifecycle()
                ChoiceGroup(
                    options = AutomixPerformanceMode.entries,
                    selected = selected,
                    label = { it.localizedLabel() },
                    detail = {
                        stringResource(
                            when (it) {
                                AutomixPerformanceMode.EFFICIENT -> R.string.automix_mode_efficient_subtitle
                                AutomixPerformanceMode.BALANCED -> R.string.automix_mode_balanced_subtitle
                                AutomixPerformanceMode.PERFORMANCE -> R.string.automix_mode_performance_subtitle
                            },
                        )
                    },
                    footer = stringResource(R.string.automix_performance_warning),
                ) { mode ->
                    AppSettings.setAutomixPerformanceMode(mode)
                    onChosen()
                }
            }

            SettingsChoiceKind.BIT_PERFECT -> {
                val selected by AppSettings.bitPerfectMode.collectAsStateWithLifecycle()
                ChoiceGroup(
                    options = BitPerfectMode.entries,
                    selected = selected,
                    label = { it.localizedLabel() },
                    detail = { it.description() },
                    footer = stringResource(R.string.bit_perfect_sheet_warning),
                    enabled = { it.isSupported },
                ) { mode ->
                    onChosen()
                    // Leaving the mode needs no warning; entering it hands
                    // volume to the DAC, at full scale.
                    if (mode == BitPerfectMode.OFF) AppSettings.setBitPerfectMode(mode) else onConfirmBitPerfect(mode)
                }
            }

            SettingsChoiceKind.FONT -> {
                val selected by AppSettings.appFont.collectAsStateWithLifecycle()
                ChoiceGroup(
                    options = AppFont.entries,
                    selected = selected,
                    label = { it.localizedLabel() },
                    detail = { it.description() },
                    footer = stringResource(R.string.font_footer),
                ) { font ->
                    AppSettings.setAppFont(font)
                    onChosen()
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

/**
 * A card of options, one of them ticked: the body of every choice page. A
 * label and a dimmer line under it per option; [enabled] greys out the ones
 * this device can't take.
 */
@Composable
internal fun <T> ChoiceGroup(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    footer: String?,
    detail: (@Composable (T) -> String)? = null,
    enabled: (T) -> Boolean = { true },
    /** Set where the card is one of several on its page rather than the whole of it. */
    header: String? = null,
    onSelect: (T) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    // Every page it is the body of leads with its large heading — see
    // [SettingsPageTitle], whose own bottom padding is all the room it needs.
    SettingsGroup(header = header, footer = footer, topSpacing = 0.dp) {
        options.forEachIndexed { index, option ->
            if (index > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = ROW_INSET),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            val available = enabled(option)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = available) {
                        if (HapticsSettings.enabled) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        onSelect(option)
                    }
                    .alpha(if (available) 1f else 0.45f)
                    .heightIn(min = 52.dp)
                    .padding(horizontal = ROW_INSET, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = label(option),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    detail?.let {
                        Text(
                            text = it(option),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (option == selected) {
                    Spacer(Modifier.width(12.dp))
                    Icon(
                        SfIcons.Check,
                        contentDescription = stringResource(R.string.selected),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}


/** The row label for a Claude model id. */
internal fun claudeModelLabelRes(model: String): Int =
    if (com.music.bitchord.data.lyrics.LyricsTranslation.isClaudeSonnet(model)) R.string.claude_model_sonnet else R.string.claude_model_haiku

internal fun claudeModelDetailRes(model: String): Int =
    if (com.music.bitchord.data.lyrics.LyricsTranslation.isClaudeSonnet(model)) R.string.claude_model_sonnet_detail else R.string.claude_model_haiku_detail

internal fun geminiModelLabelRes(model: String): Int = when (model) {
    com.music.bitchord.data.lyrics.GeminiClient.GEMINI_FLASH_LITE -> R.string.gemini_model_flash_lite
    com.music.bitchord.data.lyrics.GeminiClient.GEMINI_FLASH -> R.string.gemini_model_flash
    com.music.bitchord.data.lyrics.GeminiClient.GEMINI_HELIUM -> R.string.gemini_model_helium
    com.music.bitchord.data.lyrics.GeminiClient.GEMINI_4_NEON -> R.string.gemini_model_neon
    else -> R.string.gemini_model_35_flash_lite
}

internal fun geminiModelDetailRes(model: String): Int = when (model) {
    com.music.bitchord.data.lyrics.GeminiClient.GEMINI_FLASH_LITE -> R.string.gemini_model_flash_lite_detail
    com.music.bitchord.data.lyrics.GeminiClient.GEMINI_FLASH -> R.string.gemini_model_flash_detail
    com.music.bitchord.data.lyrics.GeminiClient.GEMINI_HELIUM -> R.string.gemini_model_helium_detail
    com.music.bitchord.data.lyrics.GeminiClient.GEMINI_4_NEON -> R.string.gemini_model_neon_detail
    else -> R.string.gemini_model_35_flash_lite_detail
}

internal fun claudeSpeechLabelRes(speech: String): Int = when (speech) {
    com.music.bitchord.data.lyrics.LyricsTranslation.SPEECH_CASUAL -> R.string.claude_speech_casual
    com.music.bitchord.data.lyrics.LyricsTranslation.SPEECH_POLITE -> R.string.claude_speech_polite
    else -> R.string.claude_speech_auto
}

internal fun claudeModeLabelRes(mode: String): Int = when (mode) {
    com.music.bitchord.data.lyrics.LyricsTranslation.MODE_LITERAL -> R.string.claude_mode_literal
    else -> R.string.claude_mode_natural
}

/** "12.4" — megabytes, one decimal. */
internal fun megabytes(bytes: Long): String = String.format(Locale.US, "%.1f", bytes / 1_048_576.0)

/**
 * 1234 -> "1.2K", 2_500_000 -> "2.5M"; in Korean, by its own units —
 * 1234 -> "1,234", 12_345 -> "1.2만", 2_500_000 -> "250만", 1.5억.
 */
internal fun compactTokens(count: Long): String {
    if (Locale.getDefault().language == "ko") {
        fun trim(value: Double) = String.format(Locale.US, "%.1f", value).removeSuffix(".0")
        return when {
            count >= 100_000_000L -> trim(count / 100_000_000.0) + "억"
            count >= 1_000_000L -> (count / 10_000L).toString() + "만"
            count >= 10_000L -> trim(count / 10_000.0) + "만"
            else -> java.text.NumberFormat.getIntegerInstance(Locale.KOREA).format(count)
        }
    }
    return when {
        count >= 1_000_000L -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
        count >= 1_000L -> String.format(Locale.US, "%.1fK", count / 1_000.0)
        else -> count.toString()
    }
}

/** One check this phone failed for Karaoke's stems, with what it measured and what it needs. */
@Composable
private fun karaokeShortfallText(shortfall: com.music.bitchord.playback.karaoke.KaraokeDevice.Shortfall): String {
    val device = com.music.bitchord.playback.karaoke.KaraokeDevice
    return when (shortfall) {
        com.music.bitchord.playback.karaoke.KaraokeDevice.Shortfall.LowRamDevice ->
            stringResource(R.string.karaoke_reason_low_ram)
        is com.music.bitchord.playback.karaoke.KaraokeDevice.Shortfall.Memory ->
            stringResource(R.string.karaoke_reason_memory, "%.1f".format(shortfall.bytes / 1e9), device.REQUIRED_MEMORY_GB)
        is com.music.bitchord.playback.karaoke.KaraokeDevice.Shortfall.Cores ->
            stringResource(R.string.karaoke_reason_cores, shortfall.count, device.REQUIRED_CORES)
        com.music.bitchord.playback.karaoke.KaraokeDevice.Shortfall.Not64Bit ->
            stringResource(R.string.karaoke_reason_32bit)
        is com.music.bitchord.playback.karaoke.KaraokeDevice.Shortfall.TooSlow -> shortfall.speed?.let {
            stringResource(R.string.karaoke_reason_too_slow, "%.2f".format(it), shortfall.threads, "%.1f".format(device.REQUIRED_SPEED))
        } ?: stringResource(R.string.karaoke_reason_too_slow_untimed)
    }
}
