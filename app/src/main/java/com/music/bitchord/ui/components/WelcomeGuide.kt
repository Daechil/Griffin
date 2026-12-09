package com.music.bitchord.ui.components

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.navigation.AppNavigator
import com.music.bitchord.ui.navigation.AppRoute
import com.music.bitchord.ui.navigation.RouteEntry
import com.music.bitchord.ui.screens.SettingsCategory
import com.music.bitchord.ui.screens.SettingsFocus
import com.music.bitchord.ui.screens.SettingsSpotlight
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * KO: the first-use guide — the features of this build that are easy to miss, a
 * page a theme, each with what it does and where it is. Shown once to a new
 * install after upstream's onboarding (name, sign-in); never on its own to someone
 * updating, who finds it in Settings › 기타 like everyone else.
 *
 * Every place named in it is a real menu path, written from the labels the
 * screens show; a guide that sends people to a row that is not there is worse than
 * none. The "take me there" buttons go through [targetRouteFor],
 * and leaving that page brings the guide back where it was.
 */
internal object WelcomeGuide {
    const val UNDECIDED = 0
    const val PENDING = 1
    const val DONE = 2

    /** Open from Settings › 기타, or by [WelcomeGuideHost] for a new install. */
    val open = MutableStateFlow(false)

    /** The stack entry a "take me there" button pushed, and the guide page to come back to. */
    data class ReturnAnchor(val entryId: Long, val page: Int)

    /** Page 3, where the Claude key is entered. */
    const val CLAUDE_PAGE_INDEX = 2

    val startPage = MutableStateFlow(0)
    val pendingReturn = MutableStateFlow<ReturnAnchor?>(null)
    val claudeSkipWarned = MutableStateFlow(false)

    /** Forgets where the last viewing was. */
    fun reset() {
        SettingsSpotlight.clear()
        pendingReturn.value = null
        startPage.value = 0
        claudeSkipWarned.value = false
    }

    fun openFresh() {
        reset()
        open.value = true
    }

    fun openFromReturn(page: Int) {
        SettingsSpotlight.clear()
        pendingReturn.value = null
        startPage.value = page.coerceIn(0, pages.lastIndex)
        open.value = true
    }

    /**
     * Decided once, on the first launch of a build that has the guide: someone not
     * through onboarding yet, or on a fresh install, is new and gets it; anyone else
     * has been using the app and does not. (Install time alone would miss a person
     * who installed, stopped at onboarding, and updated before finishing it.)
     */
    fun firstState(onboarded: Boolean, freshInstall: Boolean): Int =
        if (!onboarded || freshInstall) PENDING else DONE

    /** Whether to open it now: still pending, and onboarding (name, sign-in) out of the way. */
    fun shouldShow(state: Int, onboarded: Boolean): Boolean = state == PENDING && onboarded

    class Row(
        @param:StringRes val name: Int,
        @param:StringRes val body: Int,
        @param:StringRes val where: Int? = null,
        val shortcut: GuideShortcut? = null,
        /** The setting the shortcut scrolls to and picks out; see [SettingsSpotlight]. */
        val focus: SettingsFocus? = null,
    )

    /** What a page shows besides its rows. */
    enum class Extra { FEATURES, LYRICS_PREVIEW, CLAUDE_SETUP, CHECKLIST }

    class Page(
        val icon: ImageVector,
        @param:StringRes val title: Int,
        @param:StringRes val intro: Int? = null,
        val rows: List<Row>,
        val shortcut: GuideShortcut? = null,
        val extra: Extra? = null,
        val focus: SettingsFocus? = null,
    )

    val pages: List<Page> = listOf(
        Page(SfIcons.MusicNote, R.string.guide_p1_title, R.string.guide_p1_intro, emptyList(), extra = Extra.FEATURES),
        Page(
            SfIcons.Translate, R.string.guide_p2_title, null,
            listOf(
                Row(R.string.guide_lyrics_translate_name, R.string.guide_lyrics_translate_body, R.string.guide_where_player_lyrics),
                Row(R.string.guide_lyrics_retranslate_name, R.string.guide_lyrics_retranslate_body),
                Row(R.string.guide_lyrics_furigana_name, R.string.guide_lyrics_furigana_body, R.string.guide_where_player_furigana),
                Row(R.string.prioritize_syllable_lyrics, R.string.guide_lyrics_syllable_body, R.string.guide_where_lyrics_sources),
            ),
            shortcut = GuideShortcut.LYRICS_SETTINGS,
            extra = Extra.LYRICS_PREVIEW,
            focus = SettingsFocus.LYRICS_SOURCES,
        ),
        Page(
            SfIcons.AutoAwesome, R.string.guide_p3_title, R.string.guide_p3_intro,
            listOf(
                Row(R.string.claude_translation, R.string.guide_claude_on_body, R.string.guide_where_ko_claude),
                Row(R.string.auto_translation, R.string.guide_auto_translation_body, R.string.guide_where_ko_playback),
                Row(R.string.translate_ahead, R.string.guide_claude_ahead_body, R.string.guide_where_ahead_menu),
                Row(R.string.claude_monthly_cap, R.string.guide_claude_cap_body, R.string.guide_where_ko_cost),
            ),
            shortcut = GuideShortcut.CLAUDE_SETTINGS,
            extra = Extra.CLAUDE_SETUP,
            focus = SettingsFocus.CLAUDE_TRANSLATION,
        ),
        Page(
            SfIcons.Bluetooth, R.string.guide_p4_title, null,
            listOf(
                Row(R.string.floating_lyrics, R.string.guide_listen_floating_body, R.string.guide_where_ko_playback, shortcut = GuideShortcut.LYRICS_SETTINGS, focus = SettingsFocus.FLOATING_LYRICS),
                Row(R.string.bluetooth_lyrics, R.string.guide_listen_bluetooth_body, R.string.guide_where_ko_playback, shortcut = GuideShortcut.LYRICS_SETTINGS, focus = SettingsFocus.BLUETOOTH_LYRICS),
                Row(R.string.radio_fresh, R.string.guide_listen_fresh_body, R.string.guide_where_ko_queue, shortcut = GuideShortcut.PLAYBACK_SETTINGS, focus = SettingsFocus.RADIO_FRESH),
                Row(R.string.queue_tidy_auto, R.string.guide_listen_tidy_body, R.string.guide_where_ko_queue, shortcut = GuideShortcut.PLAYBACK_SETTINGS, focus = SettingsFocus.QUEUE_TIDY_AUTO),
            ),
        ),
        Page(
            SfIcons.BarChart, R.string.guide_p5_title, null,
            listOf(
                Row(R.string.guide_charts_name, R.string.guide_charts_body, R.string.guide_where_charts),
                Row(R.string.guide_spotify_play_name, R.string.guide_spotify_play_body, R.string.guide_where_spotify),
                Row(R.string.guide_spotify_pick_name, R.string.guide_spotify_pick_body),
                Row(R.string.guide_spotify_save_name, R.string.guide_spotify_save_body, R.string.guide_where_spotify_save),
            ),
            shortcut = GuideShortcut.SPOTIFY,
        ),
        Page(
            SfIcons.Groups, R.string.listen_together, null,
            listOf(
                Row(R.string.listen_together, R.string.guide_party_body, R.string.guide_where_party),
                Row(R.string.guide_party_link_name, R.string.guide_party_link_body),
            ),
            shortcut = GuideShortcut.LISTEN_TOGETHER,
        ),
        Page(
            SfIcons.Downloaded, R.string.guide_p7_title, null,
            listOf(
                Row(R.string.guide_more_chips_name, R.string.guide_more_chips_body, R.string.guide_where_ko),
                Row(R.string.whats_new_row, R.string.guide_more_whats_new_body, R.string.guide_where_whats_new),
                Row(R.string.guide_replay_row, R.string.guide_more_replay_body, R.string.guide_where_replay),
            ),
            extra = Extra.CHECKLIST,
        ),
    )
}

/** The places a "take me there" button can go. */
internal enum class GuideShortcut {
    LYRICS_SETTINGS,
    CLAUDE_SETTINGS,
    PLAYBACK_SETTINGS,
    SPOTIFY,
    LISTEN_TOGETHER,
    ACCOUNT_INTEGRATIONS,
}

internal fun targetRouteFor(shortcut: GuideShortcut): AppRoute = when (shortcut) {
    GuideShortcut.LYRICS_SETTINGS -> AppRoute.SettingsSection(SettingsCategory.LYRICS)
    GuideShortcut.CLAUDE_SETTINGS -> AppRoute.SettingsSection(SettingsCategory.KO_FEATURES)
    GuideShortcut.PLAYBACK_SETTINGS -> AppRoute.SettingsSection(SettingsCategory.PLAYBACK)
    GuideShortcut.SPOTIFY -> AppRoute.Spotify
    GuideShortcut.LISTEN_TOGETHER -> AppRoute.ListenTogether
    GuideShortcut.ACCOUNT_INTEGRATIONS -> AppRoute.AccountScrobbling
}

/** Where a target not on the page (a row shown only with a Claude key, say) lands instead. */
internal fun fallbackFor(focus: SettingsFocus): SettingsFocus? = when (focus) {
    SettingsFocus.QUEUE_TIDY_AUTO -> SettingsFocus.QUEUE_GROUP
    SettingsFocus.LYRICS_SOURCES -> SettingsFocus.LYRICS_DISPLAY_GROUP
    else -> null
}

/** What to say when [fallbackFor] was used instead. */
internal fun missingNoticeFor(focus: SettingsFocus): Int? = when (focus) {
    SettingsFocus.QUEUE_TIDY_AUTO -> R.string.guide_queue_tidy_needs_claude
    SettingsFocus.LYRICS_SOURCES -> R.string.guide_lyrics_sources_needs_synced
    else -> null
}

/** Back to the guide once the page it sent someone to is closed, and nothing is up over the app. */
internal fun shouldResumeGuide(
    anchor: WelcomeGuide.ReturnAnchor?,
    entries: List<RouteEntry>,
    open: Boolean,
    suspendReturn: Boolean,
): Boolean = anchor != null && !open && !suspendReturn && entries.none { it.id == anchor.entryId }

/** Asked once, on "next" from the Claude page with no key. */
internal fun shouldWarnNoClaudeKey(
    currentPage: Int,
    claudePageIndex: Int = WelcomeGuide.CLAUDE_PAGE_INDEX,
    hasClaudeKey: Boolean,
    alreadyWarned: Boolean,
): Boolean = currentPage == claudePageIndex && !hasClaudeKey && !alreadyWarned

internal data class ChecklistSnapshot(
    val signedIn: Boolean,
    val prioritizeSyllable: Boolean,
    val claudeConfigured: Boolean,
    val outsideLyrics: Boolean,
    val spotifyConnected: Boolean,
)

internal data class ChecklistEntry(
    @param:StringRes val name: Int,
    val done: Boolean,
    val shortcut: GuideShortcut,
    val focus: SettingsFocus? = null,
)

internal fun checklistItems(snapshot: ChecklistSnapshot): List<ChecklistEntry> = listOf(
    ChecklistEntry(R.string.guide_check_signin, snapshot.signedIn, GuideShortcut.ACCOUNT_INTEGRATIONS),
    ChecklistEntry(R.string.guide_check_syllable, snapshot.prioritizeSyllable, GuideShortcut.LYRICS_SETTINGS, SettingsFocus.LYRICS_SOURCES),
    ChecklistEntry(R.string.guide_check_claude, snapshot.claudeConfigured, GuideShortcut.CLAUDE_SETTINGS, SettingsFocus.CLAUDE_TRANSLATION),
    ChecklistEntry(R.string.guide_check_outside, snapshot.outsideLyrics, GuideShortcut.LYRICS_SETTINGS, SettingsFocus.FLOATING_LYRICS),
    ChecklistEntry(R.string.guide_check_spotify, snapshot.spotifyConnected, GuideShortcut.SPOTIFY),
)

/** Splits "星(ほし)の" into (text, reading) pieces; text with no reading has null. */
internal fun rubySegments(marked: String): List<Pair<String, String?>> =
    Regex("""([一-龯々])\(([^)]*)\)|([^一-龯々]+|[一-龯々])""").findAll(marked).map { match ->
        val (kanji, reading, plain) = match.destructured
        if (kanji.isEmpty()) plain to null else kanji to reading
    }.toList()

/** One-time hints on the screens themselves. */
internal object GuideTips {
    const val CHART = "ko_charts"
    const val SPOTIFY = "spotify_library"
    const val PARTY = "listen_together"
}

internal fun shouldShowGuideTip(tipId: String, onboarded: Boolean, guideOpen: Boolean, dismissed: Set<String>): Boolean =
    onboarded && !guideOpen && tipId !in dismissed

@Composable
internal fun GuideTipBanner(tipId: String, title: String, body: String, modifier: Modifier = Modifier) {
    val onboarded by AppSettings.onboardingComplete.collectAsStateWithLifecycle()
    val guideOpen by WelcomeGuide.open.collectAsStateWithLifecycle()
    val dismissed by AppSettings.dismissedGuideTips.collectAsStateWithLifecycle()
    if (!shouldShowGuideTip(tipId, onboarded, guideOpen, dismissed)) return
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = SfIcons.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.W700),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 4.dp, end = 12.dp),
            )
            TextButton(onClick = { AppSettings.dismissGuideTip(tipId) }, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.guide_tip_dismiss))
            }
        }
    }
}

/** Hosted from [KoHealthAlerts]: decides the guide once, and opens it for a new install after onboarding. */
@Composable
internal fun WelcomeGuideHost(
    navigator: AppNavigator? = null,
    signedIn: StateFlow<Boolean>? = null,
    suspendReturn: () -> Boolean = { false },
) {
    val context = LocalContext.current
    val onboarded by AppSettings.onboardingComplete.collectAsStateWithLifecycle()
    val state by AppSettings.welcomeGuideState.collectAsStateWithLifecycle()
    LaunchedEffect(onboarded, state) {
        when {
            state == WelcomeGuide.UNDECIDED ->
                AppSettings.setWelcomeGuideState(WelcomeGuide.firstState(onboarded, freshInstall(context)))
            // Still PENDING while someone is off on a shortcut: the return below reopens it.
            WelcomeGuide.shouldShow(state, onboarded) && WelcomeGuide.pendingReturn.value == null &&
                !WelcomeGuide.open.value -> WelcomeGuide.openFresh()
        }
    }
    val open by WelcomeGuide.open.collectAsState()
    val pendingReturn by WelcomeGuide.pendingReturn.collectAsState()
    LaunchedEffect(navigator, pendingReturn, open) {
        val anchor = pendingReturn ?: return@LaunchedEffect
        if (open || navigator == null) return@LaunchedEffect
        snapshotFlow {
            shouldResumeGuide(anchor, navigator.entries, WelcomeGuide.open.value, suspendReturn())
        }.first { it }
        WelcomeGuide.openFromReturn(anchor.page)
    }
    if (!open) return
    val replayHint = stringResource(R.string.guide_skipped_notice)
    WelcomeGuideWindow(
        signedIn = signedIn,
        onShortcut = navigator?.let { nav ->
            { shortcut: GuideShortcut, focus: SettingsFocus?, page: Int ->
                val route = targetRouteFor(shortcut)
                if (focus != null) SettingsSpotlight.request(focus, fallbackFor(focus), missingNoticeFor(focus)) else SettingsSpotlight.clear()
                nav.push(route)
                // Not DONE yet: only finishing or skipping ends the guide.
                nav.entries.lastOrNull()?.takeIf { it.route == route }?.let {
                    WelcomeGuide.pendingReturn.value = WelcomeGuide.ReturnAnchor(it.id, page)
                }
                WelcomeGuide.open.value = false
            }
        },
        onFinish = { skipped ->
            WelcomeGuide.open.value = false
            WelcomeGuide.reset()
            AppSettings.setWelcomeGuideState(WelcomeGuide.DONE)
            // Said on the way out too, for whoever skipped before the last page said it.
            if (skipped) KoNotice.show(replayHint)
        },
    )
}

private fun freshInstall(context: Context): Boolean = runCatching {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    info.firstInstallTime == info.lastUpdateTime
}.getOrDefault(false)

@Composable
private fun WelcomeGuideWindow(
    signedIn: StateFlow<Boolean>?,
    onShortcut: ((GuideShortcut, SettingsFocus?, Int) -> Unit)?,
    onFinish: (skipped: Boolean) -> Unit,
) {
    val pages = WelcomeGuide.pages
    // Composed anew each time the window opens, so the initial page is all the restoring there is.
    val pagerState = rememberPagerState(
        initialPage = WelcomeGuide.startPage.value.coerceIn(0, pages.lastIndex),
        pageCount = { pages.size },
    )
    val claudeKey by AppSettings.claudeApiKey.collectAsStateWithLifecycle()
    val claudeSkipWarned by WelcomeGuide.claudeSkipWarned.collectAsStateWithLifecycle()
    var showNoClaudeWarning by remember { mutableStateOf(false) }
    // KO: held here, not in the page's lazy card, so the key how-to window outlives a recomposed page.
    var showKeyGuide by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val index = pagerState.currentPage
    val last = index == pages.lastIndex
    // From targetPage, so a second tap during the slide goes one further.
    fun go(step: Int) {
        scope.launch { pagerState.animateScrollToPage((pagerState.targetPage + step).coerceIn(0, pages.lastIndex)) }
    }
    // KO: the buttons' measured height (navigation bar included), so each page's last rows can scroll clear of them.
    var barHeight by remember { mutableIntStateOf(0) }
    val bottom = with(LocalDensity.current) { barHeight.toDp() } + 16.dp
    KoWindowShell(
        title = stringResource(R.string.guide_title),
        // Back is "skip": the guide is never in the way of the app.
        // ClaudeKeyGuideWindow is a Dialog of its own and takes Back before this shell sees it.
        onBack = {
            when {
                showNoClaudeWarning -> showNoClaudeWarning = false
                else -> onFinish(!last)
            }
        },
        overlay = {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { barHeight = it.height }
                    .background(MaterialTheme.colorScheme.background),
            ) {
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    PageDots(count = pages.size, current = index)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GuideTextButton(stringResource(R.string.guide_back), enabled = index > 0) { go(-1) }
                        Text(
                            text = stringResource(R.string.guide_page, index + 1, pages.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        GuideTextButton(stringResource(R.string.guide_skip), enabled = !last) { onFinish(true) }
                    }
                    GuidePrimaryButton(
                        label = stringResource(if (last) R.string.guide_done else R.string.guide_next),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        onClick = {
                            when {
                                last -> onFinish(false)
                                shouldWarnNoClaudeKey(
                                    currentPage = index,
                                    hasClaudeKey = claudeKey.isNotBlank(),
                                    alreadyWarned = claudeSkipWarned,
                                ) -> showNoClaudeWarning = true
                                else -> go(1)
                            }
                        },
                    )
                }
            }
            if (showNoClaudeWarning) {
                NoClaudeKeyAlert(
                    onRegister = { showNoClaudeWarning = false },
                    onContinue = {
                        WelcomeGuide.claudeSkipWarned.value = true
                        showNoClaudeWarning = false
                        go(1)
                    },
                )
            }
        },
    ) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth().weight(1f)) { number ->
            GuidePage(
                pages[number],
                signedIn,
                onShortcut?.let { send -> { shortcut: GuideShortcut, focus: SettingsFocus? -> send(shortcut, focus, number) } },
                bottom,
                onKeyGuide = { showKeyGuide = true },
            )
        }
    }
    // Its own Dialog over the guide's: Back closes only it, the page and the typed key stay.
    if (showKeyGuide) {
        ClaudeKeyGuideWindow(onDismiss = { showKeyGuide = false })
    }
}

@Composable
private fun GuidePage(
    page: WelcomeGuide.Page,
    signedIn: StateFlow<Boolean>?,
    onShortcut: ((GuideShortcut, SettingsFocus?) -> Unit)?,
    bottom: Dp,
    onKeyGuide: () -> Unit,
) {
    val title = stringResource(page.title)
    val intro = page.intro?.let { stringResource(it) }
    val whereLabel = stringResource(R.string.guide_where)
    // imePadding: the key field and its button stay above the keyboard.
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = bottom)) {
        item(contentType = "page-title") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = page.icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.W700),
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
        intro?.let { windowText(it) }
        when (page.extra) {
            WelcomeGuide.Extra.FEATURES -> windowCard(rows = listOf(Unit)) { FeatureBadges() }
            WelcomeGuide.Extra.LYRICS_PREVIEW -> windowCard(rows = listOf(Unit)) { LyricsPreview() }
            WelcomeGuide.Extra.CLAUDE_SETUP -> windowCard(rows = listOf(Unit)) { ClaudeSetupCard(onKeyGuide) }
            WelcomeGuide.Extra.CHECKLIST -> windowCard(rows = listOf(Unit)) { Checklist(signedIn, onShortcut) }
            null -> Unit
        }
        if (page.rows.isNotEmpty()) {
            windowCard(rows = page.rows) { row -> GuideRowView(row, whereLabel, onShortcut) }
        }
        val shortcut = page.shortcut
        if (shortcut != null && onShortcut != null) {
            item(contentType = "shortcut") {
                Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
                    GuidePillButton(stringResource(R.string.guide_go), trailingIcon = SfIcons.ChevronRight) {
                        onShortcut(shortcut, page.focus)
                    }
                }
            }
        }
    }
}

@Composable
private fun PageDots(count: Int, current: Int) {
    // Decorative: the "n / N" under it is what is read out.
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        repeat(count) { i ->
            val width by animateDpAsState(if (i == current) 20.dp else 6.dp, label = "guide-dot")
            val color = if (i == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
            Box(Modifier.width(width).height(6.dp).clip(CircleShape).background(color))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeatureBadges() {
    FlowRow(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(
            R.string.guide_feature_lyrics,
            R.string.guide_feature_charts,
            R.string.guide_feature_spotify,
            R.string.listen_together,
        ).forEach { label ->
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)) {
                Text(
                    text = stringResource(label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** Page 3: the Claude key, entered right here. The key is only ever shown masked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClaudeSetupCard(onKeyGuide: () -> Unit) {
    val context = LocalContext.current
    val savedKey by AppSettings.claudeApiKey.collectAsStateWithLifecycle()
    val claudeOn by AppSettings.claudeTranslation.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    // remember, not rememberSaveable: a key being typed is never written to saved state.
    var input by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun save() {
        val key = input.trim()
        if (key.isEmpty()) return
        if (!ClaudeKeyCheck.looksLikeClaudeKey(key)) {
            invalid = true
            return
        }
        AppSettings.setClaudeApiKey(key)
        AppSettings.setClaudeTranslation(true)
        input = ""
        editing = false
        focus.clearFocus()
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (savedKey.isNotBlank() && !editing) {
            Text(
                text = stringResource(R.string.guide_claude_key_saved),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.primary,
            )
            if (!claudeOn) {
                GuidePrimaryButton(
                    label = stringResource(R.string.guide_claude_key_turn_on),
                    compact = true,
                    onClick = { AppSettings.setClaudeTranslation(true) },
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                GuidePillButton(stringResource(R.string.guide_claude_key_change)) { editing = true }
                GuidePillButton(stringResource(R.string.claude_key_guide_open), trailingIcon = SfIcons.ChevronRight, onClick = onKeyGuide)
                TextButton(
                    onClick = {
                        AppSettings.setClaudeApiKey("")
                        AppSettings.setClaudeTranslation(false)
                    },
                ) {
                    Text(stringResource(R.string.guide_claude_key_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        } else {
            Text(
                text = stringResource(R.string.claude_api_key),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.claude_api_key_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val summaryShape = RoundedCornerShape(10.dp)
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = summaryShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.5.dp, MaterialTheme.colorScheme.outline, summaryShape),
            ) {
                Text(
                    text = stringResource(R.string.claude_key_guide_summary),
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GuidePillButton(
                    label = stringResource(R.string.claude_key_guide_open),
                    trailingIcon = SfIcons.ChevronRight,
                    onClick = onKeyGuide,
                )
                GuidePillButton(
                    label = stringResource(R.string.claude_key_guide_open_keys),
                    trailingIcon = SfIcons.Open,
                    onClick = { ClaudeKeyGuide.openInBrowser(context, ClaudeKeyGuide.KEYS_URL) },
                )
            }
            PillTextField(
                value = input,
                onValueChange = { input = it; invalid = false },
                placeholder = stringResource(R.string.claude_api_key),
                isPassword = true,
                // The card is already surfaceVariant.
                container = MaterialTheme.colorScheme.surface,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
            if (invalid) {
                Text(
                    text = stringResource(R.string.claude_key_not_claude),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                GuidePrimaryButton(
                    label = stringResource(R.string.guide_claude_key_save),
                    enabled = input.isNotBlank(),
                    compact = true,
                    onClick = { save() },
                )
                if (savedKey.isNotBlank()) {
                    TextButton(onClick = { editing = false; input = ""; invalid = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
        }
        if (savedKey.isBlank()) {
            val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
            val amber = if (dark) Color(0xFFFFB86B) else Color(0xFFB35A00)
            val warnShape = RoundedCornerShape(12.dp)
            Surface(
                color = amber.copy(alpha = 0.12f),
                shape = warnShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, amber.copy(alpha = 0.30f), warnShape),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = SfIcons.Warning,
                            contentDescription = null,
                            tint = amber,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.guide_claude_optional_title),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.W700),
                            color = amber,
                        )
                    }
                    Text(
                        text = stringResource(R.string.guide_claude_optional_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun NoClaudeKeyAlert(onRegister: () -> Unit, onContinue: () -> Unit) {
    AlertScaffold(
        // Unfrosted inside the guide's own window, so there is nothing to blur.
        hazeState = remember { HazeState() },
        onDismiss = onRegister,
        frosted = false,
        actions = {
            AlertRule()
            AlertAction(label = stringResource(R.string.guide_claude_warn_register), emphasised = true, onClick = onRegister)
            AlertRule()
            AlertAction(label = stringResource(R.string.guide_claude_warn_continue), emphasised = false, onClick = onContinue)
        },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.guide_claude_warn_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.guide_claude_warn_body),
                modifier = Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** A made-up line to try the four ways of showing lyrics on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LyricsPreview() {
    val chips = listOf(
        R.string.guide_preview_original_chip,
        R.string.guide_preview_translation_chip,
        R.string.guide_preview_reading_chip,
        R.string.guide_preview_furigana_chip,
    )
    val lines = listOf(
        R.string.guide_preview_original,
        R.string.guide_preview_translation,
        R.string.guide_preview_reading,
        R.string.guide_preview_furigana,
    )
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val line = stringResource(lines[mode])
    val lineStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.W700)
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(
            text = stringResource(R.string.guide_preview_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(Modifier.fillMaxWidth().heightIn(min = 72.dp), contentAlignment = Alignment.CenterStart) {
            if (lines[mode] == R.string.guide_preview_furigana) {
                FlowRow {
                    rubySegments(line).forEach { (text, reading) ->
                        Column(Modifier.align(Alignment.Bottom), horizontalAlignment = Alignment.CenterHorizontally) {
                            reading?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(text, style = lineStyle, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            } else {
                Text(line, style = lineStyle, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            chips.forEachIndexed { i, chip ->
                val selected = i == mode
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 34.dp)
                        .clip(CircleShape)
                        .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                        .then(
                            if (selected) Modifier else Modifier.border(0.5.dp, MaterialTheme.colorScheme.outline, CircleShape),
                        )
                        .semantics { this.selected = selected }
                        .clickable(role = Role.Tab) { mode = i }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(chip),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun Checklist(signedIn: StateFlow<Boolean>?, onShortcut: ((GuideShortcut, SettingsFocus?) -> Unit)?) {
    val isSignedIn = signedIn?.collectAsStateWithLifecycle()?.value == true
    val syllable by AppSettings.prioritizeSyllableSync.collectAsStateWithLifecycle()
    val claudeOn by AppSettings.claudeTranslation.collectAsStateWithLifecycle()
    val claudeKey by AppSettings.claudeApiKey.collectAsStateWithLifecycle()
    val floating by AppSettings.floatingLyrics.collectAsStateWithLifecycle()
    val bluetooth by AppSettings.bluetoothLyrics.collectAsStateWithLifecycle()
    val spotifyToken by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()
    val items = checklistItems(
        ChecklistSnapshot(
            signedIn = isSignedIn,
            prioritizeSyllable = syllable,
            claudeConfigured = claudeOn && claudeKey.isNotBlank(),
            outsideLyrics = floating || bluetooth,
            spotifyConnected = spotifyToken.isNotBlank(),
        ),
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.guide_check_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W700),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.guide_check_progress, items.count { it.done }, items.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        items.forEachIndexed { idx, entry ->
            if (idx > 0) {
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val state = stringResource(if (entry.done) R.string.guide_check_done else R.string.guide_check_todo)
                Box(
                    modifier = Modifier.size(20.dp).semantics { contentDescription = state },
                    contentAlignment = Alignment.Center,
                ) {
                    if (entry.done) {
                        Icon(
                            imageVector = SfIcons.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Box(
                            Modifier
                                .size(16.dp)
                                .border(1.5.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = stringResource(entry.name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (entry.name == R.string.guide_check_claude && !entry.done) {
                        Text(
                            text = stringResource(R.string.guide_check_claude_missing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                if (onShortcut != null) {
                    GuidePillButton(stringResource(if (entry.done) R.string.guide_check_open else R.string.guide_check_setup)) {
                        onShortcut(entry.shortcut, entry.focus)
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideRowView(row: WelcomeGuide.Row, whereLabel: String, onShortcut: ((GuideShortcut, SettingsFocus?) -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(
            text = stringResource(row.name),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W600),
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(row.body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 4.dp),
        )
        val shortcut = row.shortcut
        val where = row.where
        when {
            where != null && shortcut != null && onShortcut != null -> Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$whereLabel ${stringResource(where)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.W600),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 10.dp),
                )
                GuidePillButton(stringResource(R.string.guide_go), trailingIcon = SfIcons.ChevronRight) {
                    onShortcut(shortcut, row.focus)
                }
            }
            where != null -> Text(
                text = "$whereLabel ${stringResource(where)}",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            shortcut != null && onShortcut != null -> Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.CenterEnd) {
                GuidePillButton(stringResource(R.string.guide_go), trailingIcon = SfIcons.ChevronRight) {
                    onShortcut(shortcut, row.focus)
                }
            }
        }
    }
}

@Composable
private fun GuidePrimaryButton(
    label: String,
    enabled: Boolean = true,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(if (compact) 12.dp else 14.dp)
    Box(
        modifier = modifier
            .heightIn(min = if (compact) 44.dp else 50.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.35f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = if (compact) 10.dp else 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = (if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium)
                .copy(fontWeight = FontWeight.W600),
            color = MaterialTheme.colorScheme.onPrimary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun GuidePillButton(
    label: String,
    trailingIcon: ImageVector? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 34.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(
                start = 12.dp,
                end = if (trailingIcon != null) 9.dp else 12.dp,
                top = 6.dp,
                bottom = 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.W600),
            color = MaterialTheme.colorScheme.primary,
        )
        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun GuideTextButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.W600),
        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0f),
        modifier = Modifier
            .heightIn(min = 48.dp)
            // Kept in place but silent when it does nothing, so TalkBack does not offer it.
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.clearAndSetSemantics {})
            .padding(horizontal = 12.dp, vertical = 14.dp),
    )
}

/** Settings › 기타: the guide once more. */
@Composable
fun WelcomeGuideReplayRow(title: String) {
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Info,
        title = title,
        subtitle = stringResource(R.string.guide_replay_row_subtitle),
        onClick = { WelcomeGuide.openFresh() },
    )
}
