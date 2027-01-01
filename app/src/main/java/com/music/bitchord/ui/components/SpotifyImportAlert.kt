package com.music.bitchord.ui.components

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.SpotifyImportPlaylist
import com.music.bitchord.data.spotify.SpotifyImportTrack
import com.music.bitchord.data.spotify.SpotifyImporter
import com.music.bitchord.data.spotify.SpotifyMatchReport
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// KO: the English value is what the matcher reads; only the label is localised.
private val IMPORT_LANGUAGES = listOf(
    "Tamil" to R.string.spotify_import_lang_tamil,
    "Telugu" to R.string.spotify_import_lang_telugu,
    "Kannada" to R.string.spotify_import_lang_kannada,
    "Malayalam" to R.string.spotify_import_lang_malayalam,
    "Hindi" to R.string.spotify_import_lang_hindi,
    "English" to R.string.spotify_import_lang_english,
    "Multilingual" to R.string.spotify_import_lang_multilingual,
    "No Preference" to R.string.spotify_import_lang_none,
    "Manual / Other" to R.string.spotify_import_lang_manual,
)

/** KO: what the import window does once the searching ends. */
internal enum class SpotifyImportStep { NOTHING_FOUND, SAVE, ASK }

/**
 * Saves at once only when every song has its answer and the whole list was read. A search that
 * failed is no "not on YouTube Music", and a playlist cut short is the listener's to accept.
 */
internal fun spotifyImportStep(report: SpotifyMatchReport, partialList: Boolean): SpotifyImportStep = when {
    report.unsettled.isNotEmpty() -> SpotifyImportStep.ASK
    report.found.isEmpty() -> SpotifyImportStep.NOTHING_FOUND
    partialList -> SpotifyImportStep.ASK
    else -> SpotifyImportStep.SAVE
}

/** KO: a playlist read and searched as far as it got; [report] is null until the searching first ends. */
private class SpotifyImportProgress(
    val playlist: SpotifyImportPlaylist,
    val language: String?,
    val report: SpotifyMatchReport?,
)

/** KO: why the import stopped to ask, in the listener's words. */
private fun spotifyImportNote(context: Context, progress: SpotifyImportProgress): String {
    val report = progress.report
    val stopped = if (report == null || report.unsettled.isEmpty()) null else context.getString(
        when (report.stop) {
            SpotifyMatchReport.Stop.BLOCKED -> R.string.spotify_import_blocked
            SpotifyMatchReport.Stop.OFFLINE -> R.string.spotify_import_offline
            else -> R.string.spotify_import_unsettled
        },
        report.rows.size,
        report.rows.size - report.unsettled.size,
    )
    val cut = if (progress.playlist.partial) {
        context.getString(R.string.spotify_import_partial, progress.playlist.tracks.size)
    } else null
    return listOfNotNull(stopped, cut).joinToString("\n")
}

/**
 * Paste a Spotify playlist link, match its songs on YouTube Music, keep the result.
 *
 * The same frosted card as the addon editor, rather than a Material dialog.
 * The "who can see it" row exists only for [signedIn]: it is a YouTube Music
 * setting, and a playlist kept on this device has no audience to choose.
 * Songs that matched nothing are listed once the playlist is made, instead of
 * being dropped without a word.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun SpotifyImportAlert(
    hazeState: HazeState,
    signedIn: Boolean,
    /** Called once the songs are matched; [privacy] is meaningful only when signed in. */
    onImported: (title: String, privacy: PlaylistPrivacy, songs: List<Song>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var privacy by remember { mutableStateOf(PlaylistPrivacy.PRIVATE) }
    var selectedLanguage by remember { mutableStateOf("No Preference") }
    var customLanguageInput by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var unmatched by remember { mutableStateOf<List<SpotifyImportTrack>?>(null) }
    // KO: an import that stopped short, waiting for "keep looking" or "save only what was found".
    var asking by remember { mutableStateOf<SpotifyImportProgress?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun save(name: String, report: SpotifyMatchReport) {
        onImported(name, privacy, report.found)
        if (report.notFound.isEmpty()) onDismiss() else unmatched = report.notFound
    }

    fun run(read: suspend () -> SpotifyImportProgress) {
        working = true
        failed = false
        job = scope.launch {
            try {
                val from = read()
                val claude = com.music.bitchord.data.settings.AppSettings.spotifyClaudeMatch.value &&
                    com.music.bitchord.data.lyrics.LyricsTranslation.aiKeyUsable
                val report = withContext(Dispatchers.Default) {
                    SpotifyImporter.resolveToSongs(
                        from.playlist.tracks,
                        from.language,
                        useClaude = claude,
                        previous = from.report,
                    ) { done, total ->
                        status = context.getString(R.string.spotify_import_matching, done, total)
                    }
                }
                when (spotifyImportStep(report, from.playlist.partial)) {
                    SpotifyImportStep.NOTHING_FOUND -> {
                        asking = null
                        status = context.getString(R.string.spotify_import_none)
                        failed = true
                    }
                    SpotifyImportStep.SAVE -> save(from.playlist.title, report)
                    SpotifyImportStep.ASK -> {
                        val stopped = SpotifyImportProgress(from.playlist, from.language, report)
                        asking = stopped
                        status = spotifyImportNote(context, stopped)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = context.getString(R.string.spotify_import_failed, spotifyErrorText(context, e))
                failed = true
            }
            working = false
        }
    }

    fun start() {
        val id = SpotifyImporter.extractPlaylistId(link)
        if (id == null) {
            status = context.getString(R.string.spotify_import_invalid)
            failed = true
            return
        }
        val effectiveLanguage = if (selectedLanguage == "Manual / Other") {
            customLanguageInput.trim().ifBlank { null }
        } else {
            selectedLanguage
        }
        status = context.getString(R.string.spotify_import_fetching)
        run { SpotifyImportProgress(SpotifyImporter.fetchPlaylistTracks(id), effectiveLanguage, report = null) }
    }

    // KO: the searches stop here and nothing is saved.
    fun cancel() {
        job?.cancel()
        onDismiss()
    }

    // A tap beside the card never throws away searches: only the button, or back, does.
    AlertScaffold(hazeState = hazeState, onDismiss = { if (!working && asking == null) onDismiss() }, actions = {
        AlertRule()
        val stopped = asking
        val report = stopped?.report
        if (unmatched != null) {
            AlertAction(label = stringResource(R.string.done), emphasised = true, onClick = onDismiss)
        } else if (stopped != null && report != null) {
            if (report.unsettled.isNotEmpty()) {
                AlertAction(
                    label = stringResource(R.string.spotify_import_resume),
                    emphasised = true,
                    onClick = { run { stopped } },
                    enabled = !working,
                )
                AlertRule()
            }
            if (report.found.isNotEmpty()) {
                AlertAction(
                    label = stringResource(R.string.spotify_import_save_found),
                    emphasised = report.unsettled.isEmpty(),
                    onClick = { save(stopped.playlist.title, report) },
                    enabled = !working,
                )
                AlertRule()
            }
            AlertAction(label = stringResource(R.string.cancel), emphasised = false, onClick = ::cancel)
        } else {
            AlertAction(
                label = stringResource(R.string.spotify_import_button),
                emphasised = true,
                onClick = ::start,
                enabled = link.isNotBlank() && !working,
            )
            AlertRule()
            AlertAction(label = stringResource(R.string.cancel), emphasised = false, onClick = ::cancel)
        }
    }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.spotify_import_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            val missed = unmatched
            if (missed != null) {
                Text(
                    text = stringResource(R.string.spotify_import_unmatched, missed.size),
                    modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    missed.forEach { track ->
                        Text(
                            text = if (track.artist.isBlank()) track.title else "${track.title} · ${track.artist}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Text(
                    text = status ?: stringResource(
                        if (signedIn) R.string.spotify_import_description
                        else R.string.spotify_import_description_local,
                    ),
                    modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = when {
                        status == null -> MaterialTheme.colorScheme.onSurface
                        failed -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                    textAlign = TextAlign.Center,
                )
                // KO: an import under way is past choosing a link; only its state is shown.
                if (asking == null) {
                    PillTextField(
                        value = link,
                        onValueChange = {
                            link = it
                            if (failed) {
                                status = null
                                failed = false
                            }
                        },
                        placeholder = stringResource(R.string.spotify_import_hint),
                        enabled = !working,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (link.isNotBlank() && !working) start() }),
                    )
                    Text(
                        text = stringResource(R.string.spotify_import_language_preference),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp, bottom = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        IMPORT_LANGUAGES.forEach { (lang, labelRes) ->
                            val selected = lang == selectedLanguage
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(percent = 50))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceVariant,
                                    )
                                    .clickable(enabled = !working) {
                                        selectedLanguage = lang
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp),
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (selectedLanguage == "Manual / Other") {
                        Spacer(Modifier.height(8.dp))
                        PillTextField(
                            value = customLanguageInput,
                            onValueChange = { customLanguageInput = it },
                            placeholder = stringResource(R.string.spotify_import_language_hint),
                            enabled = !working,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
                        )
                    }
                    if (signedIn) {
                        Text(
                            text = stringResource(R.string.who_can_see_it),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 14.dp, bottom = 6.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            PlaylistPrivacy.entries.forEach { option ->
                                val selected = option == privacy
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 40.dp)
                                        .clip(RoundedCornerShape(percent = 50))
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.surfaceVariant,
                                        )
                                        .clickable(enabled = !working) { privacy = option }
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = stringResource(
                                            when (option) {
                                                PlaylistPrivacy.PRIVATE -> R.string.playlist_privacy_private
                                                PlaylistPrivacy.UNLISTED -> R.string.playlist_privacy_unlisted
                                                PlaylistPrivacy.PUBLIC -> R.string.playlist_privacy_public
                                            },
                                        ),
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                        color = if (selected) MaterialTheme.colorScheme.onPrimary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
