package com.music.bitchord

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.auth.DiscordLoginScreen
import com.music.bitchord.auth.GoogleAccountSession
import com.music.bitchord.auth.SpotifyLoginScreen
import com.music.bitchord.auth.WebSessionMode
import com.music.bitchord.auth.YtMusicLoginScreen
import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.OfflinePlaylist
import com.music.bitchord.data.OfflinePlaylists
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.scrobbling.LastFM
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.BitPerfectMode
import com.music.bitchord.data.settings.LibraryViewType
import com.music.bitchord.data.settings.LocalMusicSort
import com.music.bitchord.data.settings.SongSort
import com.music.bitchord.data.smb.SmbRepository
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.spotify.LocalPlaylist
import com.music.bitchord.data.webdav.WebDavRepository
import com.music.bitchord.data.webdav.WebDavUploads
import com.music.bitchord.ui.AddonBlockedAlert
import com.music.bitchord.ui.MainViewModel
import com.music.bitchord.ui.components.AccountProfileSelector
import com.music.bitchord.ui.components.AppLanguageDialog
import com.music.bitchord.ui.components.BrowseTarget
import com.music.bitchord.ui.components.ChoiceAlert
import com.music.bitchord.ui.components.ClaudeAlerts
import com.music.bitchord.ui.components.ConfirmationAlert
import com.music.bitchord.ui.components.DacVolumeHud
import com.music.bitchord.ui.components.FieldConfig
import com.music.bitchord.ui.components.InfoAlert
import com.music.bitchord.ui.components.LastfmLoginAlert
import com.music.bitchord.ui.components.ListenBrainzTokenAlert
import com.music.bitchord.ui.components.LyricsSourcesDialog
import com.music.bitchord.ui.components.PlaylistPickerSheet
import com.music.bitchord.ui.components.QueuePlaylistPicker
import com.music.bitchord.ui.components.ServerEditorHost
import com.music.bitchord.ui.components.SpotifyImportAlert
import com.music.bitchord.ui.components.TranslationLanguageDialog
import com.music.bitchord.ui.components.UpdateAvailableDialog
import com.music.bitchord.ui.components.WebDavConflictAlert
import com.music.bitchord.ui.components.optimizedHazeEffect
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.navigation.AppDestination
import com.music.bitchord.ui.navigation.AppNavigator
import com.music.bitchord.ui.navigation.AppRoute
import com.music.bitchord.ui.screens.DiscordDialog
import com.music.bitchord.ui.screens.DiscordDialogHost
import com.music.bitchord.ui.screens.DriveBackupAlerts
import com.music.bitchord.ui.screens.DriveBackupAlertsHost
import com.music.bitchord.ui.screens.LocalFolderState
import com.music.bitchord.ui.screens.PartyServerEditor
import com.music.bitchord.ui.screens.SignatureApiEditor
import com.music.bitchord.ui.screens.SourceEditorAlert
import com.music.bitchord.ui.screens.SpotifyCanvasAuthScreen
import com.music.bitchord.ui.screens.localizedLabel
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 앱 전역 다이얼로그·시트·로그인 오버레이 표시 상태를 한 곳에 모아 관리해요.
 * `BitChordApp`의 로컬 상태 슬롯과 바이트코드를 줄이고, 다이얼로그 토글 시
 * 호스트 컴포저블만 재구성되도록 분리해요.
 */
@Stable
internal class AppDialogsState {
    /** 인앱 브라우저 세션 모드 (로그인 또는 YouTube Music 채널 선택). */
    var webSession by mutableStateOf<WebSessionMode?>(null)
    var showSpotifyCanvasAuth by mutableStateOf(false)

    // SourcesScreen 밖(루트)에서 호스팅해 haze 블러 배경과 전체 화면 스크림을 확보해요.
    var editingSource by mutableStateOf<SourceConfig?>(null)
    var choosingSourceQuality by mutableStateOf<SourceConfig?>(null)
    var confirmBitPerfect by mutableStateOf<BitPerfectMode?>(null)
    var confirmFixedVolume by mutableStateOf(false)
    val driveAlerts = DriveBackupAlerts()
    var blockedAddonSong by mutableStateOf<Song?>(null)
    var addonLeftOutOfDownload by mutableStateOf<Pair<String, SourceRegistry.DownloadExclusion>?>(null)
    var editingPartyServer by mutableStateOf(false)
    var editingSignatureApi by mutableStateOf(false)
    var librarySortMenuOpen by mutableStateOf(false)
    var showLyricsSources by mutableStateOf(false)
    var showAppLanguage by mutableStateOf(false)
    var showTranslationLanguage by mutableStateOf(false)
    var showClaudeKey by mutableStateOf(false)
    var showClaudeModel by mutableStateOf(false)
    var showClaudeSpeech by mutableStateOf(false)
    var showClaudeMode by mutableStateOf(false)
    var showClaudeUsage by mutableStateOf(false)
    var showClaudeLog by mutableStateOf(false)
    var showAccountSelector by mutableStateOf(false)
    var showListenBrainzLogin by mutableStateOf(false)
    var showLastfmLogin by mutableStateOf(false)
    var showWebDavEditor by mutableStateOf(false)
    var showSmbEditor by mutableStateOf(false)
    var showDiscordLogin by mutableStateOf(false)
    var showSpotifyLogin by mutableStateOf(false)
    var discordDialog by mutableStateOf<DiscordDialog?>(null)
    var showLyricsOffset by mutableStateOf(false)
    var showUpdateDialog by mutableStateOf(false)
    var showSpotifyImportDialog by mutableStateOf(false)
    var songSortMenuOpen by mutableStateOf(false)
    var folderMenuOpen by mutableStateOf(false)

    // 플레이리스트 추가/생성 시트 상태
    var playlistTarget by mutableStateOf<Song?>(null)
    var albumPlaylistTarget by mutableStateOf<BrowseTarget?>(null)
    var queuePlaylistSongs by mutableStateOf<List<Song>?>(null)
    var queuePlaylistCompletion by mutableStateOf<CompletableDeferred<Boolean>?>(null)
    var creatingPlaylist by mutableStateOf(false)
    var offlinePlaylistTarget by mutableStateOf<Song?>(null)
    var creatingOfflinePlaylist by mutableStateOf(false)
}

/**
 * 로컬에 저장된 플레이리스트 목록을 Library 선반용 [ShelfItem] 목록으로 변환해 캐싱해요.
 */
@Composable
internal fun rememberLocalPlaylistItems(
    localPlaylists: List<LocalPlaylist>,
): List<ShelfItem> {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(localPlaylists, configuration) {
        localPlaylists.map { playlist ->
            ShelfItem(
                title = playlist.title,
                subtitle = context.getString(R.string.local_playlist_subtitle, playlist.songs.size),
                thumbnailUrl = playlist.songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl,
                videoId = null,
                browseId = playlist.browseId,
            )
        }
    }
}

/**
 * 내비게이션 스택과 상세 페이지 스택에서 벗어난 페이지의 스크롤·저장 상태를 정리해요.
 */
@Composable
internal fun SyncPageStates(
    navigator: AppNavigator,
    detailStack: List<DetailPage>,
    detailListStates: MutableMap<String, LazyListState>,
    localFolderStates: MutableMap<String, LocalFolderState>,
    pageStates: SaveableStateHolder,
    pageKeysSeen: MutableSet<String>,
) {
    val openDetailIds = remember(detailStack) {
        detailStack.map { it.browseId }
    }
    LaunchedEffect(openDetailIds) {
        val open = openDetailIds.toHashSet()
        detailListStates.keys.retainAll(open)
        localFolderStates.keys.retainAll(open)
    }
    val currentDetailStack = rememberUpdatedState(detailStack)
    val livePageKeys by remember(navigator) {
        derivedStateOf {
            val details = currentDetailStack.value
            buildSet(navigator.entries.size + details.size) {
                navigator.entries.forEach { add(AppDestination.Route(it).key) }
                details.forEach { add(AppDestination.Release(it.browseId).key) }
            }
        }
    }
    LaunchedEffect(livePageKeys) {
        val gone = pageKeysSeen.filter { it !in livePageKeys }
        gone.forEach(pageStates::removeState)
        pageKeysSeen.removeAll(gone.toSet())
    }
}

/**
 * 루트 다이얼로그들의 뒤로 가기 우선순위를 기존 순서 그대로 유지해요.
 */
@Composable
internal fun AppDialogBackHandlers(dialogs: AppDialogsState) {
    BackHandler(enabled = dialogs.showUpdateDialog) { dialogs.showUpdateDialog = false }
    BackHandler(enabled = dialogs.showListenBrainzLogin) { dialogs.showListenBrainzLogin = false }
    BackHandler(enabled = dialogs.showLastfmLogin) { dialogs.showLastfmLogin = false }
    BackHandler(enabled = dialogs.discordDialog != null) { dialogs.discordDialog = null }
    BackHandler(enabled = dialogs.editingSource != null) { dialogs.editingSource = null }
    BackHandler(enabled = dialogs.choosingSourceQuality != null) { dialogs.choosingSourceQuality = null }
    BackHandler(enabled = dialogs.editingPartyServer) { dialogs.editingPartyServer = false }
    BackHandler(enabled = dialogs.editingSignatureApi) { dialogs.editingSignatureApi = false }
}

/**
 * 재생목록 추가/생성 시트와 Spotify 가져오기 다이얼로그를 호스팅해요.
 */
@Composable
internal fun PlaylistPickerDialogsHost(
    dialogs: AppDialogsState,
    viewModel: MainViewModel,
    hazeState: HazeState,
    signedIn: Boolean,
    playlists: List<UserPlaylist>,
    playlistsLoading: Boolean,
    offlinePlaylists: List<OfflinePlaylist>,
    showQueueNotice: (String) -> Unit,
) {
    val context = LocalContext.current

    dialogs.queuePlaylistSongs?.let { targets ->
        val completion = dialogs.queuePlaylistCompletion
        val finish: (Boolean) -> Unit = { completed ->
            completion?.complete(completed)
            if (dialogs.queuePlaylistCompletion === completion) dialogs.queuePlaylistSongs = null
        }
        key(completion) {
            QueuePlaylistPicker(
                songs = targets,
                viewModel = viewModel,
                onNotice = { message -> Toast.makeText(context, message, Toast.LENGTH_LONG).show() },
                onComplete = { finish(true) },
                onDismiss = { finish(false) },
            )
        }
    }

    // ---- Add to playlist / new playlist ----
    if (dialogs.playlistTarget != null || dialogs.creatingPlaylist) {
        val target = dialogs.playlistTarget
        val dismiss = {
            dialogs.playlistTarget = null
            dialogs.creatingPlaylist = false
        }
        PlaylistPickerSheet(
            playlists = playlists,
            loading = playlistsLoading,
            song = target,
            startCreating = target == null,
            onDismiss = dismiss,
            onAdd = { picked ->
                target?.let { song ->
                    viewModel.addToPlaylists(picked, song) { added, alreadyThere, failed ->
                        showQueueNotice(
                            when {
                                added > 1 -> context.resources.getQuantityString(
                                    R.plurals.added_to_playlists_notice, added, added,
                                )
                                added == 1 -> context.getString(R.string.song_added_to_playlist)
                                alreadyThere > 0 && failed == 0 ->
                                    context.getString(R.string.song_already_in_playlist)
                                else -> context.getString(R.string.failed)
                            },
                        )
                    }
                }
            },
            onCreate = { title, privacy ->
                viewModel.createPlaylist(title, privacy, target)
            },
        )
    }

    dialogs.albumPlaylistTarget?.let { target ->
        PlaylistPickerSheet(
            playlists = playlists,
            loading = playlistsLoading,
            song = target.songs.firstOrNull(),
            headerTitle = target.title,
            onDismiss = { dialogs.albumPlaylistTarget = null },
            onAdd = { picked ->
                viewModel.addSongsToPlaylists(picked, target.songs) { added, alreadyThere, failed ->
                    showQueueNotice(
                        when {
                            added > 0 -> context.getString(R.string.song_added_to_playlist)
                            alreadyThere > 0 && failed == 0 -> context.getString(R.string.song_already_in_playlist)
                            else -> context.getString(R.string.failed)
                        },
                    )
                }
            },
            onCreate = { title, privacy ->
                viewModel.createPlaylistWithVideoIds(
                    title = title,
                    privacy = privacy,
                    videoIds = target.songs.map { it.videoId },
                    songs = target.songs,
                )
            },
        )
    }

    // ---- Add to a device playlist / new device playlist ----
    if (dialogs.offlinePlaylistTarget != null || dialogs.creatingOfflinePlaylist) {
        val target = dialogs.offlinePlaylistTarget
        val dismiss = {
            dialogs.offlinePlaylistTarget = null
            dialogs.creatingOfflinePlaylist = false
        }
        val choices = remember(offlinePlaylists) {
            offlinePlaylists.map { playlist ->
                UserPlaylist(
                    playlistId = playlist.id,
                    title = playlist.title,
                    subtitle = context.resources.getQuantityString(
                        R.plurals.song_count_plural,
                        playlist.songs.size,
                        playlist.songs.size,
                    ),
                    thumbnailUrl = playlist.songs.firstNotNullOfOrNull { it.thumbnailUrl }
                        .takeUnless { playlist.isLiked },
                )
            }
        }
        PlaylistPickerSheet(
            playlists = choices,
            loading = false,
            song = target,
            startCreating = target == null,
            offline = true,
            onDismiss = dismiss,
            onAdd = { picked ->
                target?.let { song ->
                    val result = OfflinePlaylists.add(picked.mapTo(HashSet()) { it.playlistId }, listOf(song))
                    showQueueNotice(
                        when {
                            result.added > 1 -> context.resources.getQuantityString(
                                R.plurals.added_to_playlists_notice, result.added, result.added,
                            )
                            result.added == 1 -> context.getString(R.string.song_added_to_playlist)
                            result.alreadyThere > 0 -> context.getString(R.string.song_already_in_playlist)
                            else -> context.getString(R.string.failed)
                        },
                    )
                }
            },
            onCreate = { title, _ ->
                OfflinePlaylists.create(title, listOfNotNull(target))
                if (target != null) showQueueNotice(context.getString(R.string.song_added_to_playlist))
            },
        )
    }

    if (dialogs.showSpotifyImportDialog) {
        BackHandler { dialogs.showSpotifyImportDialog = false }
        SpotifyImportAlert(
            hazeState = hazeState,
            signedIn = signedIn,
            onImported = { title, privacy, songs ->
                viewModel.createPlaylistWithVideoIds(
                    title,
                    privacy,
                    songs.map { it.videoId },
                    songs,
                ) { browseId, pTitle, savedLocally ->
                    showQueueNotice(
                        context.getString(
                            if (savedLocally && signedIn) R.string.spotify_import_local_fallback
                            else R.string.spotify_import_done,
                            pTitle,
                        ),
                    )
                    browseId?.let { id ->
                        viewModel.openDetail(id, pTitle, "${songs.size} songs", songs.firstOrNull()?.thumbnailUrl)
                    }
                }
            },
            onDismiss = { dialogs.showSpotifyImportDialog = false },
        )
    }
}

/**
 * 루트 위에 올라가는 로그인 WebView, 알림 다이얼로그, 정렬 메뉴, 볼륨 HUD를 호스팅해요.
 */
@Composable
internal fun AppDialogsHost(
    dialogs: AppDialogsState,
    viewModel: MainViewModel,
    navigator: AppNavigator,
    hazeState: HazeState,
    scope: CoroutineScope,
    onboardingComplete: Boolean,
    updateNotice: AppUpdateChecker.UpdateInfo?,
    googleAccounts: List<GoogleAccountSession>,
    activeAccountId: String?,
    activeProfileId: String?,
    listenBrainzToken: String,
    detail: DetailPage?,
    songSort: SongSort,
    folderSortOf: (String) -> LocalMusicSort,
    folderViewTypeOf: (String) -> LibraryViewType,
    inOwnWindowForDownloadNotice: Boolean,
    onSelectLibraryTab: () -> Unit,
) {
    val context = LocalContext.current

    // ---- Google sign-in (full screen WebView) ----
    dialogs.webSession?.let { mode ->
        BackHandler { dialogs.webSession = null }
        var captureRequest by remember(mode) { mutableIntStateOf(0) }
        var captureFailed by remember(mode) { mutableStateOf(false) }
        var pageReady by remember(mode) { mutableStateOf(false) }
        var confirmingProfile by remember(mode) { mutableStateOf(false) }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { dialogs.webSession = null }) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.close),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = when (mode) {
                                WebSessionMode.SIGN_IN -> stringResource(R.string.sign_in_youtube_music)
                                WebSessionMode.SWITCH_CHANNEL -> stringResource(R.string.choose_profile)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        if (pageReady) {
                            Text(
                                text = if (captureFailed) {
                                    stringResource(R.string.profile_unavailable)
                                } else {
                                    stringResource(R.string.switch_profile_hint)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                            )
                        }
                    }
                    if (pageReady) {
                        TextButton(
                            onClick = {
                                captureFailed = false
                                confirmingProfile = true
                                captureRequest++
                            },
                            enabled = !confirmingProfile,
                        ) {
                            Text(
                                if (confirmingProfile) stringResource(R.string.checking)
                                else stringResource(R.string.use_this_profile),
                            )
                        }
                    }
                }
                YtMusicLoginScreen(
                    mode = mode,
                    initialCookie = if (mode == WebSessionMode.SWITCH_CHANNEL) {
                        googleAccounts.firstOrNull { it.accountId == activeAccountId }?.cookie
                    } else null,
                    captureRequest = captureRequest,
                    onPageReady = { pageReady = it },
                    onCaptureUnavailable = {
                        confirmingProfile = false
                        captureFailed = true
                    },
                    onCaptured = { session ->
                        viewModel.onWebSession(session, mode) { accepted ->
                            confirmingProfile = false
                            if (accepted) {
                                dialogs.webSession = null
                                if (mode == WebSessionMode.SIGN_IN) {
                                    navigator.clear()
                                    onSelectLibraryTab()
                                }
                            } else {
                                captureFailed = true
                            }
                        }
                    },
                )
            }
        }
    }

    // ---- Update available (once per launch; held until the welcome is done) ----
    if (dialogs.showUpdateDialog && onboardingComplete) {
        updateNotice?.let { update ->
            UpdateAvailableDialog(
                version = update.version,
                notes = update.notes,
                hazeState = hazeState,
                onDismiss = { dialogs.showUpdateDialog = false },
                onDownload = {
                    if (update.apkUrl != null) {
                        scope.launch { AppUpdateChecker.downloadApk(context) }
                    } else {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.releaseUrl)))
                        dialogs.showUpdateDialog = false
                    }
                },
                onCancelDownload = {
                    AppUpdateChecker.cancelDownload()
                },
                onInstall = {
                    val ready = AppUpdateChecker.download.value as? AppUpdateChecker.DownloadState.Ready
                    ready?.let { AppUpdateChecker.installApk(context, it.file) }
                },
                onOpenReleasePage = {
                    AppUpdateChecker.resetDownload()
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.releaseUrl)))
                    dialogs.showUpdateDialog = false
                },
            )
        }
    }

    if (dialogs.showLyricsSources) {
        BackHandler { dialogs.showLyricsSources = false }
        LyricsSourcesDialog(
            hazeState = hazeState,
            onDismiss = { dialogs.showLyricsSources = false },
        )
    }

    if (dialogs.songSortMenuOpen) {
        BackHandler { dialogs.songSortMenuOpen = false }
        FrostedSortMenu(
            hazeState = hazeState,
            selected = songSort,
            offerTrackNumber = (detail?.songs as? UiState.Success)?.data
                .orEmpty()
                .any { it.trackNumber != null },
            onSelect = { option ->
                detail?.browseId?.let { AppSettings.setDetailSongSort(it, option) }
                dialogs.songSortMenuOpen = false
            },
            onFlipDateDirection = {
                detail?.browseId?.let { browseId ->
                    val next = when (songSort) {
                        SongSort.DATE_ADDED_DESC -> SongSort.DATE_ADDED_ASC
                        SongSort.DATE_ADDED_ASC -> SongSort.DATE_ADDED_DESC
                        else -> SongSort.DATE_ADDED_DESC
                    }
                    AppSettings.setDetailSongSort(browseId, next)
                }
            },
            onDismiss = { dialogs.songSortMenuOpen = false },
        )
    }

    val menuFolder = detail?.browseId?.takeIf { it.isDeviceFolder() }
    if (dialogs.folderMenuOpen && menuFolder != null) {
        BackHandler { dialogs.folderMenuOpen = false }
        val downloadsFolder = menuFolder == "local:downloads"
        val viewType = folderViewTypeOf(menuFolder)
        FrostedFolderMenu(
            hazeState = hazeState,
            sort = folderSortOf(menuFolder),
            viewType = viewType,
            onSort = { option ->
                if (downloadsFolder) AppSettings.setDownloadedMusicSort(option)
                else AppSettings.setLocalMusicSort(option)
                dialogs.folderMenuOpen = false
            },
            onToggleViewType = {
                val next = if (viewType == LibraryViewType.GRID) LibraryViewType.LIST else LibraryViewType.GRID
                if (downloadsFolder) AppSettings.setDownloadedMusicViewType(next)
                else AppSettings.setLocalMusicViewType(next)
                dialogs.folderMenuOpen = false
            },
            onDismiss = { dialogs.folderMenuOpen = false },
        )
    }

    if (dialogs.showAccountSelector) {
        BackHandler { dialogs.showAccountSelector = false }
        AccountProfileSelector(
            accounts = googleAccounts,
            activeAccountId = activeAccountId,
            activeProfileId = activeProfileId,
            hazeState = hazeState,
            onSelect = { selected, profile -> viewModel.selectProfile(selected.accountId, profile.profileId) },
            onAddAccount = {
                dialogs.showAccountSelector = false
                dialogs.webSession = WebSessionMode.SIGN_IN
            },
            onRemoveAccount = { selected ->
                viewModel.removeAccount(selected.accountId)
                dialogs.showAccountSelector = false
            },
            onOpenSettings = {
                dialogs.showAccountSelector = false
                navigator.push(AppRoute.Settings)
            },
            onDismiss = { dialogs.showAccountSelector = false },
        )
    }

    if (dialogs.showAppLanguage) {
        BackHandler { dialogs.showAppLanguage = false }
        AppLanguageDialog(
            hazeState = hazeState,
            onDismiss = { dialogs.showAppLanguage = false },
        )
    }

    if (dialogs.showTranslationLanguage) {
        BackHandler { dialogs.showTranslationLanguage = false }
        TranslationLanguageDialog(
            hazeState = hazeState,
            onDismiss = { dialogs.showTranslationLanguage = false },
        )
    }

    ClaudeAlerts(
        hazeState = hazeState,
        navigator = navigator,
        signedIn = viewModel.signedIn,
        // KO: the guide waits under a sign-in page rather than opening over it.
        suspendReturn = {
            dialogs.webSession != null || dialogs.showSpotifyLogin || dialogs.showSpotifyCanvasAuth ||
                dialogs.showAccountSelector || dialogs.showDiscordLogin
        },
        showKey = dialogs.showClaudeKey,
        onDismissKey = { dialogs.showClaudeKey = false },
        showModel = dialogs.showClaudeModel,
        onDismissModel = { dialogs.showClaudeModel = false },
        showSpeech = dialogs.showClaudeSpeech,
        onDismissSpeech = { dialogs.showClaudeSpeech = false },
        showMode = dialogs.showClaudeMode,
        onDismissMode = { dialogs.showClaudeMode = false },
        showUsage = dialogs.showClaudeUsage,
        onDismissUsage = { dialogs.showClaudeUsage = false },
        showLog = dialogs.showClaudeLog,
        onDismissLog = { dialogs.showClaudeLog = false },
    )

    if (dialogs.showListenBrainzLogin) {
        var tokenInput by remember { mutableStateOf(listenBrainzToken) }
        ListenBrainzTokenAlert(
            hazeState = hazeState,
            tokenInput = tokenInput,
            onTokenInputChange = { tokenInput = it },
            onSave = {
                AppSettings.setListenBrainzToken(tokenInput.trim())
                dialogs.showListenBrainzLogin = false
            },
            onDismiss = { dialogs.showListenBrainzLogin = false },
        )
    }

    if (dialogs.showLastfmLogin) {
        var usernameInput by remember { mutableStateOf("") }
        var passwordInput by remember { mutableStateOf("") }
        var lastfmError by remember { mutableStateOf<String?>(null) }
        var lastfmLoading by remember { mutableStateOf(false) }
        LastfmLoginAlert(
            hazeState = hazeState,
            usernameInput = usernameInput,
            onUsernameInputChange = { usernameInput = it },
            passwordInput = passwordInput,
            onPasswordInputChange = { passwordInput = it },
            error = lastfmError,
            loading = lastfmLoading,
            onSignIn = {
                lastfmLoading = true
                lastfmError = null
                scope.launch {
                    try {
                        LastFM.initialize(
                            apiKey = AppSettings.lastfmApiKey.value,
                            secret = AppSettings.lastfmSecret.value,
                        )
                        LastFM.getMobileSession(usernameInput.trim(), passwordInput)
                            .onSuccess { auth ->
                                AppSettings.setLastfmSessionKey(auth.session.key)
                                AppSettings.setLastfmUsername(auth.session.name)
                                AppSettings.setLastfmEnabled(true)
                                dialogs.showLastfmLogin = false
                            }
                            .onFailure { e ->
                                lastfmError = e.message ?: context.getString(R.string.login_failed)
                            }
                    } catch (e: Exception) {
                        lastfmError = e.message ?: context.getString(R.string.login_failed)
                    } finally {
                        lastfmLoading = false
                    }
                }
            },
            onDismiss = { if (!lastfmLoading) dialogs.showLastfmLogin = false },
        )
    }

    if (dialogs.showWebDavEditor) {
        BackHandler { dialogs.showWebDavEditor = false }
        ServerEditorHost(
            hazeState = hazeState,
            title = stringResource(R.string.webdav),
            description = stringResource(R.string.webdav_description),
            fields = listOf(
                FieldConfig(
                    initial = AppSettings.webdavUrl.value,
                    placeholder = stringResource(R.string.webdav_server_url_hint),
                    keyboardType = KeyboardType.Uri,
                ),
                FieldConfig(
                    initial = AppSettings.webdavUsername.value,
                    placeholder = stringResource(R.string.username),
                ),
                FieldConfig(
                    initial = AppSettings.webdavPassword.value,
                    placeholder = stringResource(R.string.password),
                    keyboardType = KeyboardType.Password,
                    isPassword = true,
                ),
            ),
            canSubmit = { it[0].isNotBlank() },
            testFailedRes = R.string.webdav_test_failed,
            onTest = { (url, username, password) ->
                WebDavRepository.testConnection(
                    url.trim(),
                    username.trim(),
                    password,
                )
            },
            onSave = { (url, username, password) ->
                AppSettings.setWebDavUrl(url.trim())
                AppSettings.setWebDavUsername(username.trim())
                AppSettings.setWebDavPassword(password)
                dialogs.showWebDavEditor = false
            },
            onDismiss = { dialogs.showWebDavEditor = false },
        )
    }

    if (dialogs.showSmbEditor) {
        BackHandler { dialogs.showSmbEditor = false }
        ServerEditorHost(
            hazeState = hazeState,
            title = stringResource(R.string.smb),
            description = stringResource(R.string.smb_description),
            fields = listOf(
                FieldConfig(
                    initial = AppSettings.smbHost.value,
                    placeholder = stringResource(R.string.smb_server_hint),
                    keyboardType = KeyboardType.Uri,
                ),
                FieldConfig(
                    initial = AppSettings.smbShare.value,
                    placeholder = stringResource(R.string.smb_share_hint),
                ),
                FieldConfig(
                    initial = AppSettings.smbBasePath.value,
                    placeholder = stringResource(R.string.smb_folder_hint),
                ),
                FieldConfig(
                    initial = AppSettings.smbUsername.value,
                    placeholder = stringResource(R.string.username),
                ),
                FieldConfig(
                    initial = AppSettings.smbPassword.value,
                    placeholder = stringResource(R.string.password),
                    keyboardType = KeyboardType.Password,
                    isPassword = true,
                ),
            ),
            canSubmit = { it[0].isNotBlank() && it[1].isNotBlank() },
            testFailedRes = R.string.smb_test_failed,
            onTest = { (host, share, folder, username, password) ->
                SmbRepository.testConnection(
                    host.trim(),
                    share.trim(),
                    folder.trim(),
                    username.trim(),
                    password,
                )
            },
            onSave = { (host, share, folder, username, password) ->
                AppSettings.setSmbHost(host.trim())
                AppSettings.setSmbShare(share.trim())
                AppSettings.setSmbBasePath(folder.trim())
                AppSettings.setSmbUsername(username.trim())
                AppSettings.setSmbPassword(password)
                dialogs.showSmbEditor = false
            },
            onDismiss = { dialogs.showSmbEditor = false },
        )
    }

    // A clash mid-upload, answered here so the scrim covers the tab bar
    // and mini player like every other alert.
    val uploadConflict by WebDavUploads.conflict.collectAsStateWithLifecycle()
    uploadConflict?.let { req ->
        var applyToAll by remember(req) { mutableStateOf(false) }
        val answer: (WebDavUploads.Choice) -> Unit = { choice ->
            req.answer.complete(
                WebDavUploads.Resolution(choice, applyToAll),
            )
        }
        BackHandler { answer(WebDavUploads.Choice.SKIP) }
        WebDavConflictAlert(
            hazeState = hazeState,
            fileName = req.fileName,
            showApplyToAll = req.remaining > 0,
            applyToAll = applyToAll,
            onApplyToAllChange = { applyToAll = it },
            onOverwrite = { answer(WebDavUploads.Choice.OVERWRITE) },
            onKeepBoth = { answer(WebDavUploads.Choice.KEEP_BOTH) },
            onSkip = { answer(WebDavUploads.Choice.SKIP) },
            onDismiss = { answer(WebDavUploads.Choice.SKIP) },
        )
    }

    // ---- Discord sign-in (full screen WebView) ----
    if (dialogs.showDiscordLogin) {
        BackHandler { dialogs.showDiscordLogin = false }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { dialogs.showDiscordLogin = false }) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.close),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Text(
                        "Sign in to Discord",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                DiscordLoginScreen(
                    onTokenCaptured = { token ->
                        AppSettings.setDiscordToken(token)
                        dialogs.showDiscordLogin = false
                    },
                )
            }
        }
    }

    // ---- Spotify sign-in (full screen WebView) ----
    if (dialogs.showSpotifyLogin) {
        BackHandler { dialogs.showSpotifyLogin = false }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { dialogs.showSpotifyLogin = false }) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.close),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Text(
                        stringResource(R.string.spotify_sign_in),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                SpotifyLoginScreen(
                    modifier = Modifier.navigationBarsPadding(),
                    onConnected = { token ->
                        AppSettings.setSpotifySpdcToken(token)
                        dialogs.showSpotifyLogin = false
                    },
                )
            }
        }
    }

    if (dialogs.showSpotifyCanvasAuth) {
        BackHandler { dialogs.showSpotifyCanvasAuth = false }
        SpotifyCanvasAuthScreen(
            onNavigateUp = { dialogs.showSpotifyCanvasAuth = false },
        )
    }

    dialogs.discordDialog?.let { which ->
        DiscordDialogHost(
            which = which,
            hazeState = hazeState,
            onDismiss = { dialogs.discordDialog = null },
        )
    }

    if (dialogs.editingPartyServer) {
        PartyServerEditor(
            hazeState = hazeState,
            onDismiss = { dialogs.editingPartyServer = false },
        )
    }

    if (dialogs.editingSignatureApi) {
        SignatureApiEditor(
            hazeState = hazeState,
            onDismiss = { dialogs.editingSignatureApi = false },
        )
    }

    dialogs.editingSource?.let { config ->
        SourceEditorAlert(
            hazeState = hazeState,
            config = config,
            onDismiss = { dialogs.editingSource = null },
            onSaved = { dialogs.editingSource = null },
            onDelete = {
                SourceRegistry.remove(config.id)
                dialogs.editingSource = null
            },
            scope = scope,
        )
    }

    dialogs.choosingSourceQuality?.let { config ->
        ChoiceAlert(
            hazeState = hazeState,
            title = stringResource(R.string.audio_quality),
            message = null,
            options = config.qualityOptions,
            selected = config.activeQuality,
            label = { it?.label.orEmpty() },
            onSelect = { option ->
                SourceRegistry.config(config.id)?.let {
                    SourceRegistry.update(it.copy(pickedQuality = option?.value))
                }
                dialogs.choosingSourceQuality = null
            },
            onDismiss = { dialogs.choosingSourceQuality = null },
        )
    }

    dialogs.confirmBitPerfect?.let { mode ->
        ConfirmationAlert(
            hazeState = hazeState,
            title = stringResource(R.string.bit_perfect_confirm_title),
            description = stringResource(R.string.bit_perfect_confirm_message),
            confirmLabel = stringResource(R.string.enable),
            onConfirm = {
                AppSettings.setBitPerfectMode(mode)
                dialogs.confirmBitPerfect = null
            },
            onDismiss = { dialogs.confirmBitPerfect = null },
        )
    }

    // Google Drive backup's questions; see DriveBackupAlertsHost.
    DriveBackupAlertsHost(
        alerts = dialogs.driveAlerts,
        hazeState = hazeState,
        onRestoreStarted = { if (navigator.visibleRoute() == AppRoute.DriveDevices) navigator.pop() },
    )

    if (dialogs.confirmFixedVolume) {
        ConfirmationAlert(
            hazeState = hazeState,
            title = stringResource(R.string.usb_allow_fixed_volume_confirm_title),
            description = stringResource(R.string.usb_allow_fixed_volume_confirm_message),
            confirmLabel = stringResource(R.string.enable),
            onConfirm = {
                AppSettings.setUsbAllowFixedVolume(true)
                dialogs.confirmFixedVolume = false
            },
            onDismiss = { dialogs.confirmFixedVolume = false },
        )
    }

    // Over the page and its frosted bars, under nothing but the alerts.
    DacVolumeHud(hazeState)

    dialogs.blockedAddonSong?.let { song ->
        AddonBlockedAlert(
            hazeState = hazeState,
            song = song,
            onDismiss = { dialogs.blockedAddonSong = null },
        )
    }

    dialogs.addonLeftOutOfDownload?.let { (addon, why) ->
        InfoAlert(
            hazeState = hazeState,
            title = stringResource(R.string.download_addon_left_out_title, addon),
            description = when (why) {
                SourceRegistry.DownloadExclusion.DOWNLOADS_NOT_ALLOWED ->
                    stringResource(R.string.download_addon_not_allowed, addon)
                SourceRegistry.DownloadExclusion.NEEDS_LOSSLESS_OUTPUT ->
                    stringResource(R.string.download_addon_needs_lossless_output, addon)
            },
            onDismiss = { dialogs.addonLeftOutOfDownload = null },
            inOwnWindow = inOwnWindowForDownloadNotice,
        )
    }
}

@Composable
private fun FrostedSortMenu(
    hazeState: HazeState,
    selected: SongSort,
    offerTrackNumber: Boolean,
    onSelect: (SongSort) -> Unit,
    onFlipDateDirection: () -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(hazeState = hazeState, onDismiss = onDismiss) {
        val dateActive = selected == SongSort.DATE_ADDED_ASC ||
            selected == SongSort.DATE_ADDED_DESC
        val arrowRotation by animateFloatAsState(
            targetValue = if (selected == SongSort.DATE_ADDED_ASC) 180f else 0f,
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
            label = "dateAddedArrow",
        )
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { onFlipDateDirection() }
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.sort_date_added_toggle),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            if (dateActive) {
                Icon(
                    Icons.Rounded.ArrowUpward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.rotate(arrowRotation),
                )
            }
        }
        SongSort.entries
            .filter { it != SongSort.DATE_ADDED_ASC && it != SongSort.DATE_ADDED_DESC }
            .filter { offerTrackNumber || it != SongSort.TRACK_NUMBER }
            .forEach { option ->
                FrostedMenuRow(
                    label = option.localizedLabel(),
                    checked = option == selected,
                    onClick = { onSelect(option) },
                )
            }
    }
}

/**
 * A device folder's menu, off the same button: list or grid for its tabs, then
 * its sort orders — the Files app's arrangement, view first and order under it.
 */
@Composable
private fun FrostedFolderMenu(
    hazeState: HazeState,
    sort: LocalMusicSort,
    viewType: LibraryViewType,
    onSort: (LocalMusicSort) -> Unit,
    onToggleViewType: () -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(hazeState = hazeState, onDismiss = onDismiss) {
        val grid = viewType == LibraryViewType.GRID
        FrostedMenuRow(
            label = stringResource(if (grid) R.string.switch_to_list_view else R.string.switch_to_grid_view),
            checked = false,
            onClick = onToggleViewType,
            icon = if (grid) BitChordIcons.ListView else BitChordIcons.GridView,
        )
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        LocalMusicSort.entries.forEach { option ->
            FrostedMenuRow(
                label = option.localizedLabel(),
                checked = option == sort,
                onClick = { onSort(option) },
            )
        }
    }
}

/** The scrim and frosted panel both top-bar menus are drawn on. */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
private fun FrostedMenuPanel(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val shape = MaterialTheme.shapes.extraLarge
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = .48f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.TopEnd,
    ) {
        Surface(
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = shape,
            modifier = Modifier
                .padding(top = 56.dp, end = 20.dp)
                .width(IntrinsicSize.Max)
                .clip(shape)
                .then(
                    if (reduceDynamicBlur) {
                        Modifier.background(MaterialTheme.colorScheme.surface)
                    } else {
                        Modifier.optimizedHazeEffect(
                            state = hazeState,
                            style = HazeMaterials.thin(MaterialTheme.colorScheme.surface),
                        )
                    },
                )
                .clickable(onClick = {}),
        ) {
            Column(Modifier.padding(vertical = 8.dp), content = content)
        }
    }
}

/** One option on a frosted menu: its label, and a tick or [icon] at the end. */
@Composable
private fun FrostedMenuRow(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        if (checked) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        } else if (icon != null) {
            Spacer(Modifier.width(16.dp))
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun SongSort.localizedLabel(): String = when (this) {
    SongSort.DEFAULT -> stringResource(R.string.sort_default)
    SongSort.TRACK_NUMBER -> stringResource(R.string.sort_track_number)
    SongSort.TITLE_ASC -> stringResource(R.string.sort_title_ascending)
    SongSort.TITLE_DESC -> stringResource(R.string.sort_title_descending)
    SongSort.DATE_ADDED_ASC -> stringResource(R.string.sort_date_added_oldest)
    SongSort.DATE_ADDED_DESC -> stringResource(R.string.sort_date_added)
}
