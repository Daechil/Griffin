package com.music.bitchord.ui.components

// KO: Settings › 홈 화면 섹션 — the editor for [HomeLayoutPreferences], drawn as one of this
// app's windows, with up/down buttons for the order.

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.spotify.SpotifyLibrary
import com.music.bitchord.ui.screens.HomeLayoutPreferences
import com.music.bitchord.ui.screens.HomePlaylist
import com.music.bitchord.ui.screens.HomeSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** KO: whether the home layout editor is open; hosted with the other KO windows. */
object KoHomeLayout {
    val open = MutableStateFlow(false)
}

/** The row in Settings that opens the editor. */
@Composable
fun HomeSectionsRow(title: String) {
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Tune,
        title = title,
        subtitle = stringResource(R.string.ko_home_sections_subtitle),
        onClick = { KoHomeLayout.open.value = true },
    )
}

@Composable
internal fun HomeLayoutHost() {
    val open by KoHomeLayout.open.collectAsStateWithLifecycle()
    if (open) HomeLayoutWindow(onDismiss = { KoHomeLayout.open.value = false })
}

@Composable
private fun HomeLayoutWindow(onDismiss: () -> Unit) {
    val layout by HomeLayoutPreferences.layout.collectAsStateWithLifecycle()
    val feed by HomeLayoutPreferences.lastFeed.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        PlaylistPickerWindow(onDismiss = { picking = false })
        return
    }
    val order = remember(layout, feed) { layout.editorOrder(feed) }
    val titles = remember(feed) { feed.associate { HomeSection.idFor(it) to it.title } }
    val korean = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language == "ko"
    val myPlaylists = stringResource(R.string.ko_home_my_playlists)
    val podcastLabels = HomeSection.PODCASTS.associate { it.id to HomeLayoutPreferences.sectionTitle(it) }
    fun label(id: String): String = when {
        id == HomeSection.MY_PLAYLIST.id -> myPlaylists
        id in podcastLabels -> podcastLabels.getValue(id)
        titles[id] != null -> titles.getValue(id)
        else -> HomeSection.of(id)?.let { if (korean) it.korean else it.english } ?: id.removePrefix("feed:")
    }
    val moveUp = stringResource(R.string.ko_home_move_up)
    val moveDown = stringResource(R.string.ko_home_move_down)
    fun move(id: String, by: Int) {
        val list = order.toMutableList()
        val from = list.indexOf(id)
        val to = from + by
        if (from < 0 || to !in list.indices) return
        list.removeAt(from)
        list.add(to, id)
        HomeLayoutPreferences.setOrder(list)
    }
    val addLabel = stringResource(R.string.ko_home_playlist_add)
    val resetLabel = stringResource(R.string.ko_home_reset)
    val sectionsHeader = stringResource(R.string.ko_home_sections_header)
    val sectionsFooter = stringResource(R.string.ko_home_sections_footer)
    val playlistsFooter = stringResource(R.string.ko_home_my_playlists_footer)

    KoWindow(title = stringResource(R.string.ko_home_sections), onBack = onDismiss) {
        windowCard(
            rows = order,
            header = sectionsHeader,
            footer = sectionsFooter,
            key = { it },
        ) { id ->
            val name = label(id)
            val index = order.indexOf(id)
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(start = 16.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IosSwitch(
                    checked = id !in layout.hidden,
                    onCheckedChange = { HomeLayoutPreferences.setVisible(id, it) },
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                val upEnabled = index > 0
                val downEnabled = index < order.lastIndex
                IconButton(onClick = { move(id, -1) }, enabled = upEnabled) {
                    Icon(
                        Icons.Rounded.KeyboardArrowUp,
                        contentDescription = moveUp.format(name),
                        tint = MaterialTheme.colorScheme.onBackground.copy(alpha = if (upEnabled) 1f else 0.38f),
                    )
                }
                IconButton(onClick = { move(id, 1) }, enabled = downEnabled) {
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = moveDown.format(name),
                        tint = MaterialTheme.colorScheme.onBackground.copy(alpha = if (downEnabled) 1f else 0.38f),
                    )
                }
            }
        }
        windowCard(
            rows = layout.playlists,
            header = myPlaylists,
            footer = playlistsFooter,
            key = { it.id },
        ) { playlist ->
            WindowLine(title = playlist.title, detail = playlist.subtitle, mark = "✓") {
                HomeLayoutPreferences.setPlaylists(layout.playlists - playlist)
            }
        }
        windowActions(
            listOf(
                WindowButton(label = addLabel) { picking = true },
                WindowButton(label = resetLabel, enabled = layout.order.isNotEmpty() || layout.hidden.isNotEmpty()) {
                    HomeLayoutPreferences.resetSections()
                },
            ),
        )
    }
}

/** Where a picker group stands: still loading, failed (with why), or its playlists. */
private sealed interface Group {
    data object Loading : Group
    data object Unavailable : Group
    data class Ready(val playlists: List<HomePlaylist>) : Group
}

@Composable
private fun PlaylistPickerWindow(onDismiss: () -> Unit) {
    val layout by HomeLayoutPreferences.layout.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var youtube by remember { mutableStateOf<Group>(Group.Loading) }
    var spotify by remember { mutableStateOf<Group>(Group.Loading) }
    var link by remember { mutableStateOf("") }
    var linkMessage by remember { mutableStateOf<Int?>(null) }
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val signedIn = com.music.bitchord.data.innertube.Innertube.cookie?.let(com.music.bitchord.auth.AuthStore::hasApiSid) == true
        youtube = if (!signedIn) {
            Group.Unavailable
        } else {
            YtMusicRepository.allLibraryPlaylists().fold(
                onSuccess = { cards -> Group.Ready(cards.mapNotNull(HomePlaylist::fromCard).distinctBy { it.id }) },
                onFailure = { Group.Unavailable },
            )
        }
    }
    LaunchedEffect(Unit) {
        spotify = try {
            Group.Ready(SpotifyLibrary.playlists().map(HomePlaylist::fromSpotify).distinctBy { it.id })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            Group.Unavailable
        }
    }
    val pinned = layout.playlists.map { it.id }.toSet()
    fun toggle(playlist: HomePlaylist) {
        val current = layout.playlists
        HomeLayoutPreferences.setPlaylists(
            if (playlist.id in pinned) current.filterNot { it.id == playlist.id } else current + playlist,
        )
    }
    fun addLink() {
        val text = link.trim()
        if (text.isEmpty() || adding) return
        adding = true
        scope.launch {
            linkMessage = try {
                val found = HomePlaylist.fromLink(text)
                if (found == null) {
                    R.string.ko_home_playlist_link_invalid
                } else {
                    HomeLayoutPreferences.setPlaylists(HomeLayoutPreferences.layout.value.playlists + found)
                    link = ""
                    R.string.ko_home_playlist_added
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                R.string.ko_home_playlist_link_failed
            }
            adding = false
        }
    }
    val none = stringResource(R.string.ko_home_playlist_none)
    val signIn = stringResource(R.string.ko_home_playlist_signin)
    val connect = stringResource(R.string.ko_home_playlist_spotify_connect)
    val hint = stringResource(R.string.ko_home_playlist_link_hint)
    val addLabel = stringResource(R.string.ko_home_playlist_add)
    val message = linkMessage?.let { stringResource(it) }
    val linkHeader = stringResource(R.string.ko_home_playlist_link)
    val youtubeHeader = stringResource(R.string.ko_home_playlist_youtube)
    val spotifyHeader = stringResource(R.string.ko_home_playlist_spotify)

    KoWindow(title = stringResource(R.string.ko_home_playlist_add), onBack = onDismiss) {
        windowCard(rows = listOf(Unit), header = linkHeader) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .background(MaterialTheme.colorScheme.background, RoundedCornerShape(11.dp))
                        .padding(12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (link.isEmpty()) {
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = link,
                        onValueChange = { link = it; linkMessage = null },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onBackground),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (message != null) {
                        Text(
                            text = message,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (linkMessage == R.string.ko_home_playlist_added) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.error,
                        )
                    }
                    TextButton(onClick = ::addLink, enabled = link.isNotBlank() && !adding) { Text(addLabel) }
                }
            }
        }
        playlistGroup(youtubeHeader, youtube, signIn, none, pinned, ::toggle)
        playlistGroup(spotifyHeader, spotify, connect, none, pinned, ::toggle)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.playlistGroup(
    header: String,
    group: Group,
    unavailable: String,
    none: String,
    pinned: Set<String>,
    onToggle: (HomePlaylist) -> Unit,
) {
    when (group) {
        Group.Loading -> windowText("…", header = header)
        Group.Unavailable -> windowText(unavailable, header = header)
        is Group.Ready -> if (group.playlists.isEmpty()) {
            windowText(none, header = header)
        } else {
            windowCard(rows = group.playlists, header = header, key = { "$header:${it.id}" }) { playlist ->
                WindowChoice(label = playlist.title, detail = playlist.subtitle, checked = playlist.id in pinned) {
                    onToggle(playlist)
                }
            }
        }
    }
}
