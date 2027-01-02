package com.music.bitchord.ui.components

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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.GuideState
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.hi_res_lossless
import com.music.bitchord.sharedui.resources.lossless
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
import org.jetbrains.compose.resources.StringResource

/**
 * KO: the first-use guide: eight short pages on what this build adds, each a theme with a few
 * lines, something to look at or try, and one way to the place it talks about. Shown once to
 * a new install after upstream's onboarding (name, sign-in), and never on its own to someone
 * who already used the app (see [GuideState]): they find it in Settings › 도움말과 안내.
 *
 * "Take me there" goes through [targetRouteFor], and leaving that page brings the guide
 * back where it was.
 */
internal object WelcomeGuide {
    const val UNDECIDED = GuideState.UNDECIDED
    const val PENDING = GuideState.PENDING
    const val DONE = GuideState.DONE

    /** Open from Settings › 도움말과 안내, or by [WelcomeGuideHost] for a new install. */
    val open = MutableStateFlow(false)

    /** The stack entry a "take me there" button pushed, and the guide page to come back to. */
    data class ReturnAnchor(val entryId: Long, val page: Int)

    val startPage = MutableStateFlow(0)
    val pendingReturn = MutableStateFlow<ReturnAnchor?>(null)

    /** Forgets where the last viewing was. */
    fun reset() {
        SettingsSpotlight.clear()
        pendingReturn.value = null
        startPage.value = 0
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

    /** Whether to open it now: still pending, and onboarding (name, sign-in) out of the way. */
    fun shouldShow(state: Int, onboarded: Boolean): Boolean = state == PENDING && onboarded

    enum class PageId { WELCOME, LYRICS, AI, SOUND, MUSIC, TOGETHER, OUTSIDE, READY }

    class Page(
        val id: PageId,
        val icon: ImageVector,
        @param:StringRes val title: Int,
        val lines: List<Int>,
        /** Where "take me there" goes, and the setting it scrolls to and picks out; see [SettingsSpotlight]. */
        val shortcut: GuideShortcut? = null,
        val focus: SettingsFocus? = null,
    )

    val pages: List<Page> = listOf(
        Page(PageId.WELCOME, SfIcons.MusicNote, R.string.guide_welcome_title, listOf(R.string.guide_welcome_body_1, R.string.guide_welcome_body_2)),
        Page(
            PageId.LYRICS, SfIcons.Translate, R.string.guide_lyrics_title,
            listOf(R.string.guide_lyrics_body_1, R.string.guide_lyrics_body_2, R.string.guide_lyrics_body_3),
        ),
        Page(PageId.AI, SfIcons.AutoAwesome, R.string.guide_ai_title, listOf(R.string.guide_ai_body_1, R.string.guide_ai_body_2)),
        Page(
            PageId.SOUND, SfIcons.GraphicEq, R.string.guide_sound_title,
            listOf(R.string.guide_sound_body_1, R.string.guide_sound_body_2, R.string.guide_sound_body_3),
            shortcut = GuideShortcut.SOURCES,
        ),
        Page(
            PageId.MUSIC, SfIcons.LibraryMusic, R.string.guide_music_title,
            listOf(R.string.guide_music_body_1, R.string.guide_music_body_2, R.string.guide_music_body_3),
            shortcut = GuideShortcut.SPOTIFY,
        ),
        Page(
            PageId.TOGETHER, SfIcons.Groups, R.string.guide_together_title,
            listOf(R.string.guide_together_body_1, R.string.guide_together_body_2, R.string.guide_together_body_3),
            shortcut = GuideShortcut.LISTEN_TOGETHER,
        ),
        Page(
            PageId.OUTSIDE, SfIcons.Phone, R.string.guide_outside_title,
            listOf(R.string.guide_outside_body_1, R.string.guide_outside_body_2, R.string.guide_outside_body_3),
            shortcut = GuideShortcut.LYRICS_SETTINGS,
            focus = SettingsFocus.FLOATING_LYRICS,
        ),
        Page(
            PageId.READY, SfIcons.Check, R.string.guide_ready_title,
            listOf(R.string.guide_ready_body_1, R.string.guide_ready_body_2, R.string.guide_ready_body_3),
        ),
    )

    /** By the names the player's badge has for them. */
    val qualities: List<Pair<StringResource, Int>> = listOf(
        Res.string.lossless to R.string.guide_sound_lossless,
        Res.string.hi_res_lossless to R.string.guide_sound_hi_res,
    )

    /** Where an AI is chosen and its key entered. */
    val AI_PAGE_INDEX = pages.indexOfFirst { it.id == PageId.AI }
}

/** The places a "take me there" button can go. */
internal enum class GuideShortcut {
    LYRICS_SETTINGS,
    CLAUDE_SETTINGS,
    SOURCES,
    SPOTIFY,
    LISTEN_TOGETHER,
    ACCOUNT_INTEGRATIONS,
}

internal fun targetRouteFor(shortcut: GuideShortcut): AppRoute = when (shortcut) {
    GuideShortcut.LYRICS_SETTINGS -> AppRoute.SettingsSection(SettingsCategory.LYRICS)
    GuideShortcut.CLAUDE_SETTINGS -> AppRoute.SettingsSection(SettingsCategory.KO_FEATURES)
    GuideShortcut.SOURCES -> AppRoute.Sources
    GuideShortcut.SPOTIFY -> AppRoute.Spotify
    GuideShortcut.LISTEN_TOGETHER -> AppRoute.ListenTogether
    GuideShortcut.ACCOUNT_INTEGRATIONS -> AppRoute.AccountScrobbling
}

/** Opens [shortcut]'s page on top of the one showing, [focus] picked out on it, and returns its stack entry. */
internal fun AppNavigator.follow(shortcut: GuideShortcut, focus: SettingsFocus?): RouteEntry? {
    val route = targetRouteFor(shortcut)
    if (focus != null) SettingsSpotlight.request(focus, fallbackFor(focus), missingNoticeFor(focus)) else SettingsSpotlight.clear()
    push(route)
    return entries.lastOrNull()?.takeIf { it.route == route }
}

/** Where a target not on the page (a row shown only with an AI key, say) lands instead. */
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

/** Asked when going on from the AI page with no AI's key, once ever: it is fine to start without one. */
internal fun shouldAskAboutAi(page: Int, hasKey: Boolean, asked: Boolean): Boolean =
    page == WelcomeGuide.AI_PAGE_INDEX && !hasKey && !asked

internal data class ChecklistSnapshot(
    val signedIn: Boolean,
    val wordByWord: Boolean,
    val aiOn: Boolean,
    val betterQuality: Boolean,
    val spotify: Boolean,
    val outsideLyrics: Boolean,
)

internal data class ChecklistEntry(
    @param:StringRes val name: Int,
    val done: Boolean,
    val shortcut: GuideShortcut,
    val focus: SettingsFocus? = null,
)

internal fun checklistItems(snapshot: ChecklistSnapshot): List<ChecklistEntry> = listOf(
    ChecklistEntry(R.string.guide_check_youtube, snapshot.signedIn, GuideShortcut.ACCOUNT_INTEGRATIONS),
    ChecklistEntry(R.string.guide_check_syllables, snapshot.wordByWord, GuideShortcut.LYRICS_SETTINGS, SettingsFocus.LYRICS_SOURCES),
    ChecklistEntry(R.string.guide_check_ai, snapshot.aiOn, GuideShortcut.CLAUDE_SETTINGS, SettingsFocus.CLAUDE_TRANSLATION),
    ChecklistEntry(R.string.guide_check_lossless, snapshot.betterQuality, GuideShortcut.SOURCES),
    ChecklistEntry(R.string.guide_check_spotify, snapshot.spotify, GuideShortcut.SPOTIFY),
    ChecklistEntry(R.string.guide_check_outside_app, snapshot.outsideLyrics, GuideShortcut.LYRICS_SETTINGS, SettingsFocus.FLOATING_LYRICS),
)

/** AI translation works: on, with a key for the AI in use. */
internal fun aiReady(provider: AiProviderId, on: Boolean, claudeKey: String, geminiKey: String): Boolean =
    on && (if (provider == AiProviderId.CLAUDE) claudeKey else geminiKey).isNotBlank()

/** Splits "星(ほし)の" into (text, reading) pieces; text with no reading has null. */
internal fun rubySegments(marked: String): List<Pair<String, String?>> =
    Regex("""([一-龯々])\(([^)]*)\)|([^一-龯々]+|[一-龯々])""").findAll(marked).map { match ->
        val (kanji, reading, plain) = match.destructured
        if (kanji.isEmpty()) plain to null else kanji to reading
    }.toList()

/** Hosted from [KoHealthAlerts]: opens the guide for a new install after onboarding, and again after a shortcut. */
@Composable
internal fun WelcomeGuideHost(
    navigator: AppNavigator? = null,
    signedIn: StateFlow<Boolean>? = null,
    suspendReturn: () -> Boolean = { false },
) {
    val onboarded by AppSettings.onboardingComplete.collectAsStateWithLifecycle()
    val state by AppSettings.welcomeGuideState.collectAsStateWithLifecycle()
    val updateOpen by KoAlerts.openUpdate.collectAsStateWithLifecycle()
    LaunchedEffect(onboarded, state, updateOpen) {
        // Still PENDING while someone is off on a shortcut: the return below reopens it.
        if (WelcomeGuide.shouldShow(state, onboarded) && !updateOpen && WelcomeGuide.pendingReturn.value == null && !WelcomeGuide.open.value) {
            WelcomeGuide.openFresh()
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
        signedIn = signedIn?.collectAsStateWithLifecycle()?.value == true,
        onShortcut = { shortcut, focus, page ->
            // Not DONE yet: only finishing or skipping ends the guide.
            navigator?.follow(shortcut, focus)?.let { WelcomeGuide.pendingReturn.value = WelcomeGuide.ReturnAnchor(it.id, page) }
            WelcomeGuide.open.value = false
        },
        onFinish = { skipped ->
            WelcomeGuide.open.value = false
            WelcomeGuide.reset()
            AppSettings.finishGuide(hasAiKey = AppSettings.claudeApiKey.value.isNotBlank() || AppSettings.geminiApiKey.value.isNotBlank())
            // Said on the way out too, for whoever skipped before the last page said it.
            if (skipped) KoNotice.show(replayHint)
        },
    )
}

@Composable
private fun WelcomeGuideWindow(
    signedIn: Boolean,
    onShortcut: (GuideShortcut, SettingsFocus?, Int) -> Unit,
    onFinish: (skipped: Boolean) -> Unit,
) {
    val pages = WelcomeGuide.pages
    // Composed anew each time the window opens, so the initial page is all the restoring there is.
    val pagerState = rememberPagerState(
        initialPage = WelcomeGuide.startPage.value.coerceIn(0, pages.lastIndex),
        pageCount = { pages.size },
    )
    val claudeKey by AppSettings.claudeApiKey.collectAsStateWithLifecycle()
    val geminiKey by AppSettings.geminiApiKey.collectAsStateWithLifecycle()
    val hasKey = claudeKey.isNotBlank() || geminiKey.isNotBlank()
    val asked by AppSettings.guideAiSkipAsked.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf(false) }
    // Held here, not in the page's lazy card, so the key guide outlives a recomposed page.
    var keyGuide by remember { mutableStateOf<AiProviderId?>(null) }
    val scope = rememberCoroutineScope()
    val index = pagerState.currentPage
    val last = index == pages.lastIndex
    // From targetPage, so a second tap during the slide goes one further.
    fun go(step: Int) {
        scope.launch { pagerState.animateScrollToPage((pagerState.targetPage + step).coerceIn(0, pages.lastIndex)) }
    }
    fun forward() {
        when {
            last -> onFinish(false)
            shouldAskAboutAi(index, hasKey, asked) -> {
                AppSettings.setGuideAiSkipAsked(true)
                asking = true
            }
            else -> go(1)
        }
    }
    // The buttons' measured height (navigation bar included), so each page's last lines can scroll clear of them.
    var barHeight by remember { mutableIntStateOf(0) }
    val bottom = with(LocalDensity.current) { barHeight.toDp() } + 16.dp
    KoWindowShell(
        title = stringResource(R.string.guide_title),
        // Back is "skip": the guide is never in the way of the app. The key guide is a window of its own and takes Back first.
        onBack = { if (asking) asking = false else onFinish(!last) },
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
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PageDots(count = pages.size, current = index)
                    Text(
                        text = stringResource(R.string.guide_page, index + 1, pages.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    GuidePrimaryButton(
                        label = stringResource(if (last) R.string.guide_done else R.string.guide_next),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        onClick = ::forward,
                    )
                    if (pages[index].id == WelcomeGuide.PageId.AI && !hasKey) {
                        GuideTextButton(stringResource(R.string.guide_ai_later), enabled = true, onClick = ::forward)
                    }
                }
            }
            if (asking) {
                StartWithoutAiAlert(
                    onStart = {
                        asking = false
                        go(1)
                    },
                    onChoose = { asking = false },
                )
            }
        },
        bar = {
            GuideBar(
                onBack = { go(-1) }.takeIf { index > 0 },
                onSkip = { onFinish(true) }.takeIf { !last },
            )
        },
    ) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth().weight(1f)) { number ->
            GuidePage(
                page = pages[number],
                signedIn = signedIn,
                onShortcut = { shortcut, focus -> onShortcut(shortcut, focus, number) },
                bottom = bottom,
                onKeyGuide = { keyGuide = it },
            )
        }
    }
    // Its own window over the guide's: Back closes only it, the page and the typed key stay.
    keyGuide?.let { KeyGuideWindow(it, onDismiss = { keyGuide = null }) }
}

/** "Back" and "Skip" either side of the title; either is gone where it does nothing. */
@Composable
private fun GuideBar(onBack: (() -> Unit)?, onSkip: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 52.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GuideTextButton(stringResource(R.string.guide_back), enabled = onBack != null) { onBack?.invoke() }
            Text(
                text = stringResource(R.string.guide_title),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            GuideTextButton(stringResource(R.string.guide_skip), enabled = onSkip != null) { onSkip?.invoke() }
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun GuidePage(
    page: WelcomeGuide.Page,
    signedIn: Boolean,
    onShortcut: (GuideShortcut, SettingsFocus?) -> Unit,
    bottom: Dp,
    onKeyGuide: (AiProviderId) -> Unit,
) {
    // imePadding: the key field and its button stay above the keyboard.
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = bottom)) {
        item(contentType = "page-text") { GuideHeading(page) }
        when (page.id) {
            WelcomeGuide.PageId.WELCOME -> item { FeatureGrid() }
            WelcomeGuide.PageId.LYRICS -> windowCard(rows = listOf(Unit)) { LyricsPreview() }
            WelcomeGuide.PageId.AI -> item {
                Column(Modifier.padding(horizontal = 16.dp).padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.guide_ai_choose),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.W600),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    AiChooser(onKeyGuide)
                }
            }
            WelcomeGuide.PageId.SOUND -> windowCard(rows = WelcomeGuide.qualities) { (badge, meaning) ->
                FactRow(org.jetbrains.compose.resources.stringResource(badge), stringResource(meaning))
            }
            WelcomeGuide.PageId.MUSIC -> windowCard(rows = listOf(false, true)) { spotify ->
                if (spotify) {
                    val token by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()
                    FactRow(
                        stringResource(R.string.spotify),
                        stringResource(if (token.isNotBlank()) R.string.guide_music_connected else R.string.guide_music_not_connected),
                    )
                } else {
                    FactRow("YouTube Music", stringResource(if (signedIn) R.string.guide_music_signed_in else R.string.guide_music_signed_out))
                }
            }
            WelcomeGuide.PageId.TOGETHER -> if (!signedIn) item { GuideNote(R.string.guide_together_sign_in) }
            WelcomeGuide.PageId.OUTSIDE -> item { GuideNote(R.string.guide_outside_note) }
            WelcomeGuide.PageId.READY -> windowCard(rows = listOf(Unit)) { SetupChecklist(signedIn, onShortcut) }
        }
        page.shortcut?.let { shortcut ->
            item(contentType = "shortcut") {
                Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                    GuidePillButton(stringResource(R.string.guide_go), trailingIcon = SfIcons.ChevronRight) { onShortcut(shortcut, page.focus) }
                }
            }
        }
    }
}

@Composable
private fun GuideHeading(page: WelcomeGuide.Page) {
    Column(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(page.icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        }
        Text(
            text = stringResource(page.title),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.W700),
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 4.dp).semantics { heading() },
        )
        page.lines.forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GuideBullet()
                Text(
                    text = stringResource(line),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun GuideNote(@StringRes text: Int) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp),
    )
}

@Composable
private fun FactRow(name: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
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

/** Page 1's four pictures: what the pages after it are about. */
@Composable
private fun FeatureGrid() {
    val features = listOf(
        SfIcons.Translate to R.string.guide_welcome_lyrics,
        SfIcons.GraphicEq to R.string.guide_welcome_sound,
        SfIcons.LibraryMusic to R.string.guide_welcome_music,
        SfIcons.Groups to R.string.guide_welcome_together,
    )
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        features.chunked(2).forEach { pair ->
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { (icon, label) ->
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 14.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                        Text(
                            text = stringResource(label),
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W600),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StartWithoutAiAlert(onStart: () -> Unit, onChoose: () -> Unit) {
    AlertScaffold(
        // Unfrosted inside the guide's own window, so there is nothing to blur.
        hazeState = remember { HazeState() },
        onDismiss = onChoose,
        frosted = false,
        actions = {
            AlertRule()
            AlertAction(label = stringResource(R.string.guide_ai_ask_confirm), emphasised = true, onClick = onStart)
            AlertRule()
            AlertAction(label = stringResource(R.string.guide_ai_ask_choose), emphasised = false, onClick = onChoose)
        },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.guide_ai_ask_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            for (line in listOf(R.string.guide_ai_ask_body_1, R.string.guide_ai_ask_body_2)) {
                Text(
                    text = stringResource(line),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** A made-up line to try the four ways of showing lyrics on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LyricsPreview() {
    val chips = listOf(
        R.string.guide_sample_original,
        R.string.guide_sample_translation,
        R.string.guide_sample_reading,
        R.string.guide_sample_furigana,
    )
    val lines = listOf(
        R.string.guide_sample_original_line,
        R.string.guide_sample_translation_line,
        R.string.guide_sample_reading_line,
        R.string.guide_sample_furigana_line,
    )
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val line = stringResource(lines[mode])
    val lineStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.W700)
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(
            text = stringResource(R.string.guide_sample_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(Modifier.fillMaxWidth().heightIn(min = 72.dp), contentAlignment = Alignment.CenterStart) {
            if (lines[mode] == R.string.guide_sample_furigana_line) {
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

/** What is set up and what is not, each with a button to where it is: the guide's last page and the help page. */
@Composable
internal fun SetupChecklist(signedIn: Boolean, onShortcut: (GuideShortcut, SettingsFocus?) -> Unit) {
    val wordByWord by AppSettings.prioritizeSyllableSync.collectAsStateWithLifecycle()
    val provider by AppSettings.aiProvider.collectAsStateWithLifecycle()
    val aiOn by AppSettings.claudeTranslation.collectAsStateWithLifecycle()
    val claudeKey by AppSettings.claudeApiKey.collectAsStateWithLifecycle()
    val geminiKey by AppSettings.geminiApiKey.collectAsStateWithLifecycle()
    val sources by SourceRegistry.configs.collectAsStateWithLifecycle()
    val spotifyToken by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()
    val floating by AppSettings.floatingLyrics.collectAsStateWithLifecycle()
    val lockScreen by AppSettings.lockScreenLyrics.collectAsStateWithLifecycle()
    val bluetooth by AppSettings.bluetoothLyrics.collectAsStateWithLifecycle()
    val items = checklistItems(
        ChecklistSnapshot(
            signedIn = signedIn,
            wordByWord = wordByWord,
            aiOn = aiReady(provider, aiOn, claudeKey, geminiKey),
            betterQuality = sources.any { it.enabled && it.kind.isLossless },
            spotify = spotifyToken.isNotBlank(),
            outsideLyrics = floating || lockScreen || bluetooth,
        ),
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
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
        items.forEachIndexed { index, entry ->
            if (index > 0) HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
            val state = stringResource(if (entry.done) R.string.guide_check_done else R.string.guide_check_todo)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(20.dp).semantics { contentDescription = state }, contentAlignment = Alignment.Center) {
                    if (entry.done) {
                        Icon(SfIcons.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                    } else {
                        Box(Modifier.size(16.dp).border(1.5.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
                    }
                }
                Text(
                    text = stringResource(entry.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                GuidePillButton(stringResource(if (entry.done) R.string.guide_check_open else R.string.guide_check_setup)) {
                    onShortcut(entry.shortcut, entry.focus)
                }
            }
        }
    }
}
