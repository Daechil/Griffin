package com.music.bitchord.ui.components

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.navigation.AppNavigator
import com.music.bitchord.ui.navigation.AppRoute
import com.music.bitchord.ui.screens.SettingsCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * KO: the first-use guide — the features of this build that are easy to miss, a
 * page a theme, each with what it does and where it is. Shown once to a new
 * install after upstream's onboarding (name, sign-in); never on its own to someone
 * updating, who finds it in Settings › 기타 like everyone else.
 *
 * Every place named in it is a real menu path, written from the labels the
 * screens show; a guide that sends people to a row that is not there is worse than
 * none. The "take me there" buttons go through [routesFor].
 */
internal object WelcomeGuide {
    const val UNDECIDED = 0
    const val PENDING = 1
    const val DONE = 2

    /** Open from Settings › 기타, or by [WelcomeGuideHost] for a new install. */
    val open = MutableStateFlow(false)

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
    )

    /** What a page shows besides its rows. */
    enum class Extra { FEATURES, LYRICS_PREVIEW, CHECKLIST }

    class Page(
        val mark: String,
        @param:StringRes val title: Int,
        @param:StringRes val intro: Int? = null,
        val rows: List<Row>,
        val shortcut: GuideShortcut? = null,
        val extra: Extra? = null,
    )

    val pages: List<Page> = listOf(
        Page("👋", R.string.guide_p1_title, R.string.guide_p1_intro, emptyList(), extra = Extra.FEATURES),
        Page(
            "🎤", R.string.guide_p2_title, null,
            listOf(
                Row(R.string.guide_lyrics_translate_name, R.string.guide_lyrics_translate_body, R.string.guide_where_player_lyrics),
                Row(R.string.guide_lyrics_retranslate_name, R.string.guide_lyrics_retranslate_body),
                Row(R.string.guide_lyrics_furigana_name, R.string.guide_lyrics_furigana_body, R.string.guide_where_player_furigana),
                Row(R.string.prioritize_syllable_lyrics, R.string.guide_lyrics_syllable_body, R.string.guide_where_lyrics_sources),
            ),
            shortcut = GuideShortcut.LYRICS_SETTINGS,
            extra = Extra.LYRICS_PREVIEW,
        ),
        Page(
            "✨", R.string.guide_p3_title, R.string.guide_p3_intro,
            listOf(
                Row(R.string.claude_translation, R.string.guide_claude_on_body, R.string.guide_where_ko_claude),
                Row(R.string.auto_translation, R.string.guide_auto_translation_body, R.string.guide_where_ko_playback),
                Row(R.string.translate_ahead, R.string.guide_claude_ahead_body, R.string.guide_where_ahead_menu),
                Row(R.string.claude_monthly_cap, R.string.guide_claude_cap_body, R.string.guide_where_ko_cost),
            ),
            shortcut = GuideShortcut.CLAUDE_SETTINGS,
        ),
        Page(
            "🎧", R.string.guide_p4_title, null,
            listOf(
                Row(R.string.floating_lyrics, R.string.guide_listen_floating_body, R.string.guide_where_ko_playback, shortcut = GuideShortcut.LYRICS_SETTINGS),
                Row(R.string.bluetooth_lyrics, R.string.guide_listen_bluetooth_body, R.string.guide_where_ko_playback, shortcut = GuideShortcut.LYRICS_SETTINGS),
                Row(R.string.radio_fresh, R.string.guide_listen_fresh_body, R.string.guide_where_ko_queue, shortcut = GuideShortcut.PLAYBACK_SETTINGS),
                Row(R.string.queue_tidy_auto, R.string.guide_listen_tidy_body, R.string.guide_where_ko_queue, shortcut = GuideShortcut.PLAYBACK_SETTINGS),
            ),
        ),
        Page(
            "🎵", R.string.guide_p5_title, null,
            listOf(
                Row(R.string.guide_charts_name, R.string.guide_charts_body, R.string.guide_where_charts),
                Row(R.string.guide_spotify_play_name, R.string.guide_spotify_play_body, R.string.guide_where_spotify),
                Row(R.string.guide_spotify_pick_name, R.string.guide_spotify_pick_body),
                Row(R.string.guide_spotify_save_name, R.string.guide_spotify_save_body, R.string.guide_where_spotify_save),
            ),
            shortcut = GuideShortcut.SPOTIFY,
        ),
        Page(
            "👥", R.string.listen_together, null,
            listOf(
                Row(R.string.listen_together, R.string.guide_party_body, R.string.guide_where_party),
                Row(R.string.guide_party_link_name, R.string.guide_party_link_body),
            ),
            shortcut = GuideShortcut.LISTEN_TOGETHER,
        ),
        Page(
            "✅", R.string.guide_p7_title, null,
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

internal fun routesFor(shortcut: GuideShortcut): Array<AppRoute> = when (shortcut) {
    GuideShortcut.LYRICS_SETTINGS -> arrayOf(AppRoute.Settings, AppRoute.SettingsSection(SettingsCategory.LYRICS))
    GuideShortcut.CLAUDE_SETTINGS -> arrayOf(AppRoute.Settings, AppRoute.SettingsSection(SettingsCategory.KO_FEATURES))
    GuideShortcut.PLAYBACK_SETTINGS -> arrayOf(AppRoute.Settings, AppRoute.SettingsSection(SettingsCategory.PLAYBACK))
    GuideShortcut.SPOTIFY -> arrayOf(AppRoute.Settings, AppRoute.AccountScrobbling, AppRoute.Spotify)
    GuideShortcut.LISTEN_TOGETHER -> arrayOf(AppRoute.Settings, AppRoute.ListenTogether)
    GuideShortcut.ACCOUNT_INTEGRATIONS -> arrayOf(AppRoute.Settings, AppRoute.AccountScrobbling)
}

internal data class ChecklistSnapshot(
    val signedIn: Boolean,
    val prioritizeSyllable: Boolean,
    val claudeConfigured: Boolean,
    val outsideLyrics: Boolean,
    val spotifyConnected: Boolean,
)

internal data class ChecklistEntry(@param:StringRes val name: Int, val done: Boolean, val shortcut: GuideShortcut)

internal fun checklistItems(snapshot: ChecklistSnapshot): List<ChecklistEntry> = listOf(
    ChecklistEntry(R.string.guide_check_signin, snapshot.signedIn, GuideShortcut.ACCOUNT_INTEGRATIONS),
    ChecklistEntry(R.string.guide_check_syllable, snapshot.prioritizeSyllable, GuideShortcut.LYRICS_SETTINGS),
    ChecklistEntry(R.string.guide_check_claude, snapshot.claudeConfigured, GuideShortcut.CLAUDE_SETTINGS),
    ChecklistEntry(R.string.guide_check_outside, snapshot.outsideLyrics, GuideShortcut.LYRICS_SETTINGS),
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
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp)) {
            Text(
                text = "💡 $title",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.W700),
                color = MaterialTheme.colorScheme.primary,
            )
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
internal fun WelcomeGuideHost(navigator: AppNavigator? = null, signedIn: StateFlow<Boolean>? = null) {
    val context = LocalContext.current
    val onboarded by AppSettings.onboardingComplete.collectAsStateWithLifecycle()
    val state by AppSettings.welcomeGuideState.collectAsStateWithLifecycle()
    LaunchedEffect(onboarded, state) {
        when {
            state == WelcomeGuide.UNDECIDED ->
                AppSettings.setWelcomeGuideState(WelcomeGuide.firstState(onboarded, freshInstall(context)))
            WelcomeGuide.shouldShow(state, onboarded) -> WelcomeGuide.open.value = true
        }
    }
    val open by WelcomeGuide.open.collectAsState()
    if (!open) return
    val replayHint = stringResource(R.string.guide_skipped_notice)
    val close = {
        WelcomeGuide.open.value = false
        AppSettings.setWelcomeGuideState(WelcomeGuide.DONE)
    }
    WelcomeGuideWindow(
        signedIn = signedIn,
        onShortcut = navigator?.let { nav ->
            { shortcut: GuideShortcut ->
                close()
                nav.reset(*routesFor(shortcut))
            }
        },
        onFinish = { skipped ->
            close()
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
    onShortcut: ((GuideShortcut) -> Unit)?,
    onFinish: (skipped: Boolean) -> Unit,
) {
    val pages = WelcomeGuide.pages
    val pagerState = rememberPagerState(pageCount = { pages.size })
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
        onBack = { onFinish(!last) },
        overlay = {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { barHeight = it.height }
                    .background(MaterialTheme.colorScheme.background)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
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
                AlertAction(
                    label = stringResource(if (last) R.string.guide_done else R.string.guide_next),
                    emphasised = true,
                    onClick = { if (last) onFinish(false) else go(1) },
                )
            }
        },
    ) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth().weight(1f)) { number ->
            GuidePage(pages[number], signedIn, onShortcut, bottom)
        }
    }
}

@Composable
private fun GuidePage(
    page: WelcomeGuide.Page,
    signedIn: StateFlow<Boolean>?,
    onShortcut: ((GuideShortcut) -> Unit)?,
    bottom: Dp,
) {
    val title = stringResource(page.title)
    val intro = page.intro?.let { stringResource(it) }
    val whereLabel = stringResource(R.string.guide_where)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom)) {
        item(contentType = "page-title") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
                Text(text = page.mark, style = MaterialTheme.typography.displaySmall)
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.W700),
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        intro?.let { windowText(it) }
        when (page.extra) {
            WelcomeGuide.Extra.FEATURES -> windowCard(rows = listOf(Unit)) { FeatureBadges() }
            WelcomeGuide.Extra.LYRICS_PREVIEW -> windowCard(rows = listOf(Unit)) { LyricsPreview() }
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
                    FilledTonalButton(onClick = { onShortcut(shortcut) }) { Text(stringResource(R.string.guide_go)) }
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
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            chips.forEachIndexed { i, chip ->
                FilterChip(selected = i == mode, onClick = { mode = i }, label = { Text(stringResource(chip)) })
            }
        }
    }
}

@Composable
private fun Checklist(signedIn: StateFlow<Boolean>?, onShortcut: ((GuideShortcut) -> Unit)?) {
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
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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
        items.forEach { entry ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                val state = stringResource(if (entry.done) R.string.guide_check_done else R.string.guide_check_todo)
                Text(
                    text = if (entry.done) "✓" else "○",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (entry.done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(24.dp).semantics { contentDescription = state },
                )
                Text(
                    text = stringResource(entry.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (onShortcut != null) {
                    TextButton(onClick = { onShortcut(entry.shortcut) }) {
                        Text(stringResource(if (entry.done) R.string.guide_check_open else R.string.guide_check_setup))
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideRowView(row: WelcomeGuide.Row, whereLabel: String, onShortcut: ((GuideShortcut) -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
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
        row.where?.let { where ->
            Text(
                text = "$whereLabel ${stringResource(where)}",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        val shortcut = row.shortcut
        if (shortcut != null && onShortcut != null) {
            TextButton(onClick = { onShortcut(shortcut) }, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.guide_go))
            }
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
        onClick = { WelcomeGuide.open.value = true },
    )
}
