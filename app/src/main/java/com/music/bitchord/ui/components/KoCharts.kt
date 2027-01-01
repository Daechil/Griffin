package com.music.bitchord.ui.components

// KO: YouTube Music's charts at the top of Explore, for a country the listener picks
// (South Korea until they pick another; the choice is kept).

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.ui.tips.ScreenTip
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.ChartCountry
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.ui.screens.KoShelf
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

/** Where the charts stand: the country shown, its shelves, and the countries on offer. */
object KoCharts {
    const val PREFS = "bitchord_settings"
    const val KEY_COUNTRY = "ko_chart_country"
    const val DEFAULT_COUNTRY = "KR"
    const val WORLD = "ZZ"

    sealed interface State {
        data object Loading : State
        data class Failed(val message: String) : State
        data class Ready(val shelves: List<HomeShelf>) : State
    }

    val country = MutableStateFlow<String?>(null)
    val state = MutableStateFlow<State>(State.Loading)
    val countries = MutableStateFlow<List<ChartCountry>>(emptyList())
    val pickerOpen = MutableStateFlow(false)
    private var loaded: String? = null

    fun stored(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_COUNTRY, null) ?: DEFAULT_COUNTRY

    fun choose(context: Context, code: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_COUNTRY, code).apply()
        country.value = code
        pickerOpen.value = false
    }

    suspend fun load(code: String, force: Boolean = false) {
        if (!force && loaded == code && state.value is State.Ready) return
        // Fetching again the country already shown keeps its charts up meanwhile, and
        // through a failure: stale charts beat a blank and a retry button.
        val keep = loaded == code && state.value is State.Ready
        if (!keep) state.value = State.Loading
        val result = YtMusicRepository.charts(code)
        // Another country picked while this was on its way: that one's load owns the screen.
        if (country.value != null && country.value != code) return
        result.fold(
            onSuccess = { page ->
                if (page.countries.isNotEmpty()) countries.value = page.countries
                state.value = State.Ready(page.shelves)
                loaded = code
            },
            onFailure = { if (!keep) state.value = State.Failed(it.message.orEmpty()) },
        )
    }

    /** Explore's pull to refresh: the charts shown, fetched again in place. */
    suspend fun refresh() {
        country.value?.let { load(it, force = true) }
    }

    private fun displayCountry(code: String, locale: Locale): String =
        runCatching { Locale.Builder().setLanguage("").setRegion(code).build().getDisplayCountry(locale) }
            .getOrDefault("")

    /** The country's name: as YouTube's menu wrote it, else as this phone names it. */
    fun name(code: String, world: String, locale: Locale): String {
        if (code == WORLD) return world
        countries.value.firstOrNull { it.code == code }?.name?.let { return it }
        return displayCountry(code, locale).ifBlank { code }
    }

    /**
     * Whether [code] answers a search for [query]: its name as shown (spaces aside, or by
     * its initial consonants: ㅁㄱ finds 미국), in English, the code, or a name people say
     * for it that isn't its official one (한국 for 대한민국).
     */
    fun matches(code: String, query: String, world: String, locale: Locale): Boolean {
        val q = query.filterNot { it.isWhitespace() }
        if (q.isEmpty()) return true
        val shown = name(code, world, locale).filterNot { it.isWhitespace() }
        return shown.contains(q, ignoreCase = true) ||
            (q.all { it in CHOSEONG } && initials(shown).contains(q)) ||
            (code != WORLD && displayCountry(code, Locale.ENGLISH).filterNot { it.isWhitespace() }.contains(q, ignoreCase = true)) ||
            code.equals(q, ignoreCase = true) ||
            ALIASES[code].orEmpty().any { it.startsWith(q, ignoreCase = true) }
    }

    /** Hangul's initial consonants, in the order syllables are numbered. */
    private const val CHOSEONG = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"

    /** [text] with each Hangul syllable as its initial consonant; anything else stays. */
    private fun initials(text: String): String = buildString {
        text.forEach { c -> append(if (c in '가'..'힣') CHOSEONG[(c - '가') / 588] else c) }
    }

    /** Everyday names that the official ones don't contain. */
    private val ALIASES = mapOf(
        "KR" to listOf("한국", "남한", "Korea"),
        "US" to listOf("USA", "America"),
        "GB" to listOf("UK", "England"),
        "AE" to listOf("UAE"),
    )
}

/** Explore's rows for the charts: a heading with the country, then the chart shelves. */
fun chartRows(onItemClick: (ShelfItem) -> Unit): LazyListScope.() -> Unit = {
    item(key = "ko-charts-head") { ChartsHeading() }
    item(key = "ko-charts-tip") {
        GuideTipBanner(ScreenTip.CHART, stringResource(R.string.guide_tip_chart_title), stringResource(R.string.guide_tip_chart_body))
    }
    item(key = "ko-charts-body") { ChartsBody(onItemClick) }
}

@Composable
private fun ChartsHeading() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val country by KoCharts.country.collectAsStateWithLifecycle()
    // The saved country is read from SharedPreferences off the main thread and published once,
    // from an effect: writing the shared flow while composing re-entered every collector
    // mid-composition. Until it lands the heading shows the default and nothing is fetched.
    LaunchedEffect(country == null) {
        if (KoCharts.country.value == null) {
            val saved = withContext(Dispatchers.IO) { KoCharts.stored(context) }
            if (KoCharts.country.value == null) KoCharts.country.value = saved
        }
    }
    val code = country ?: KoCharts.DEFAULT_COUNTRY
    val countries by KoCharts.countries.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val world = stringResource(R.string.ko_charts_world)
    val label = remember(code, countries, locale, world) { KoCharts.name(code, world, locale) }
    LaunchedEffect(country) { country?.let { KoCharts.load(it) } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.ko_charts),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.clickable { KoCharts.pickerOpen.value = true },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.ko_charts_pick_country),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ChartsBody(onItemClick: (ShelfItem) -> Unit) {
    val state by KoCharts.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    when (val current = state) {
        KoCharts.State.Loading -> Text(
            text = "…",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 24.dp),
        )
        is KoCharts.State.Failed -> MessageState(
            stringResource(R.string.ko_charts_failed),
            actionLabel = stringResource(R.string.ko_charts_retry),
            onAction = { KoCharts.country.value?.let { code -> scope.launch { KoCharts.load(code, force = true) } } },
        )
        is KoCharts.State.Ready -> androidx.compose.foundation.layout.Column {
            current.shelves.forEach { shelf -> KoShelf(shelf = shelf, onItemClick = onItemClick) }
        }
    }
}

/** The country picker, hosted with the other KO windows. */
@Composable
internal fun ChartsCountryHost() {
    val open by KoCharts.pickerOpen.collectAsStateWithLifecycle()
    if (!open) return
    val context = androidx.compose.ui.platform.LocalContext.current
    val current by KoCharts.country.collectAsStateWithLifecycle()
    val countries by KoCharts.countries.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val world = stringResource(R.string.ko_charts_world)
    // Korea and the world first, then the rest by name as this phone sorts it.
    val codes = remember(countries, locale) {
        val names = countries.map { it.code }.ifEmpty { listOf(KoCharts.DEFAULT_COUNTRY, KoCharts.WORLD) }
        val first = listOf(KoCharts.DEFAULT_COUNTRY, KoCharts.WORLD).filter { it in names }
        val collator = java.text.Collator.getInstance(locale)
        first + names.filterNot { it in first }.sortedWith(compareBy(collator) { KoCharts.name(it, world, locale) })
    }
    var query by remember { mutableStateOf("") }
    val shown = remember(codes, query, world, locale) { codes.filter { KoCharts.matches(it, query, world, locale) } }
    val hint = stringResource(R.string.ko_charts_search)
    val none = stringResource(R.string.ko_charts_no_match)
    KoWindow(title = stringResource(R.string.ko_charts_pick_country), onBack = { KoCharts.pickerOpen.value = false }) {
        // Some sixty countries: a name typed finds one faster than scrolling.
        windowCard(rows = listOf(Unit), key = { "search" }) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                if (query.isEmpty()) {
                    Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (shown.isEmpty()) {
            windowCard(rows = listOf(Unit), key = { "none" }) {
                Text(
                    none,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
            }
        } else {
            windowCard(rows = shown, key = { it }) { code ->
                WindowChoice(label = KoCharts.name(code, world, locale), checked = code == current) {
                    KoCharts.choose(context, code)
                }
            }
        }
    }
}
