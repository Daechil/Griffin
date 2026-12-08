package com.music.bitchord.ui.components

// KO: collaborative playlists on a playlist page — who added each song, its vote, and a
// bar over the list with the people adding to it and a vote-order switch. The rows come
// from CollabStore, filled as the playlist's pages load.

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.collab.CollabRow
import com.music.bitchord.data.collab.CollabStore
import com.music.bitchord.data.collab.CollabVotes
import com.music.bitchord.data.collab.Contributor
import com.music.bitchord.data.collab.Vote
import com.music.bitchord.data.collab.byVotes
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

object KoCollab {
    /** Playlists shown in vote order, for as long as the app runs. */
    val byVotes = MutableStateFlow<Set<String>>(emptySet())

    /** Votes outlive the page: leaving it mustn't cut one off halfway. */
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    fun toggleVoteOrder(browseId: String) {
        byVotes.update { if (browseId in it) it - browseId else it + browseId }
    }

    fun vote(context: android.content.Context, setVideoId: String, button: Vote) {
        val app = context.applicationContext
        scope.launch {
            if (CollabStore.votes.tap(setVideoId, button) == CollabVotes.Tap.FAILED) {
                Toast.makeText(app, app.getString(R.string.ko_collab_vote_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** The people who added songs on this page, once each, in the order they first appear. */
    fun people(songs: List<Song>, rows: Map<String, CollabRow>): List<Contributor> {
        val seen = HashSet<String>()
        val out = ArrayList<Contributor>()
        for (song in songs) {
            val who = song.setVideoId?.let { rows[it] }?.contributor ?: continue
            val key = who.channelId ?: who.avatarUrl ?: who.name ?: continue
            if (seen.add(key)) out += who
        }
        return out
    }

    fun isCollaborative(songs: List<Song>, rows: Map<String, CollabRow>): Boolean {
        if (rows.isEmpty()) return false
        for (song in songs) if (song.setVideoId?.let { it in rows } == true) return true
        return false
    }
}

/** What a playlist page needs of its collaborative side. */
@Immutable
class CollabView(
    val browseId: String,
    /** The page's songs, in vote order when that is on. */
    val songs: List<Song>,
    val rows: Map<String, CollabRow>,
    val active: Boolean,
    val byVotes: Boolean,
) {
    /** The song's contributor and vote, for the row's trailing slot; null off a collaborative row. */
    fun trailing(song: Song): (@Composable () -> Unit)? {
        val row = song.setVideoId?.let { rows[it] } ?: return null
        return { CollabTrailing(row) }
    }
}

@Composable
fun rememberCollab(browseId: String, songs: List<Song>): CollabView {
    val rows by CollabStore.votes.rows.collectAsStateWithLifecycle()
    val sorted by KoCollab.byVotes.collectAsStateWithLifecycle()
    val active = remember(songs, rows) { KoCollab.isCollaborative(songs, rows) }
    val on = active && browseId in sorted
    // Ordered by the scores as they stood when vote order was switched on or the page
    // loaded — not on every vote, so a row doesn't jump away from under a finger.
    val ordered = remember(songs, on) {
        if (!on) songs else {
            val scores = CollabStore.votes.rows.value
            songs.byVotes { song -> song.setVideoId?.let { scores[it] }?.vote?.score }
        }
    }
    return CollabView(browseId, ordered, rows, active, on)
}

/** Over the list: the faces of the people adding to it, and the vote-order switch. */
@Composable
fun CollabBar(view: CollabView, textColor: Color, modifier: Modifier = Modifier) {
    val people = remember(view.songs, view.rows) { KoCollab.people(view.songs, view.rows) }
    val votable = remember(view.rows) { view.rows.values.any { it.vote != null } }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            people.take(MAX_FACES).forEachIndexed { i, who ->
                Face(
                    who,
                    size = 26,
                    modifier = Modifier
                        .offset(x = (i * 18).dp)
                        .border(1.5.dp, MaterialTheme.colorScheme.background, CircleShape),
                )
            }
        }
        Spacer(Modifier.width((people.take(MAX_FACES).size.coerceAtLeast(1) * 18 + 14).dp))
        Text(
            stringResource(R.string.ko_collab_bar, people.size),
            style = MaterialTheme.typography.labelLarge,
            color = textColor,
            modifier = Modifier.weight(1f),
        )
        if (votable) {
            Surface(
                shape = RoundedCornerShape(50),
                color = if (view.byVotes) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { KoCollab.toggleVoteOrder(view.browseId) },
            ) {
                Text(
                    stringResource(R.string.ko_collab_sort_votes),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (view.byVotes) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private const val MAX_FACES = 5

@Composable
private fun Face(who: Contributor, size: Int, modifier: Modifier = Modifier) {
    val label = who.name?.let { stringResource(R.string.ko_collab_added_by, it) }
        ?: stringResource(R.string.ko_collab_added_by_someone)
    Box(
        modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { contentDescription = label },
    ) {
        if (who.avatarUrl != null) {
            AsyncImage(
                model = who.avatarUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size.dp),
            )
        }
    }
}

/** A row's trailing part: who added it (tap for their name) and its vote. */
@Composable
private fun CollabTrailing(row: CollabRow) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        row.contributor?.let { who ->
            val label = who.name?.let { stringResource(R.string.ko_collab_added_by, it) }
                ?: stringResource(R.string.ko_collab_added_by_someone)
            Face(
                who,
                size = 22,
                // KO: a 48dp hit area around the small face, which stays 22dp to look at.
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(CircleShape)
                    .clickable { Toast.makeText(context, label, Toast.LENGTH_SHORT).show() },
            )
        }
        row.vote?.let { vote ->
            Spacer(Modifier.width(4.dp))
            VoteButton(Vote.UP, lit = vote.mine == Vote.UP) { KoCollab.vote(context, row.setVideoId, Vote.UP) }
            Text(
                vote.score.toString(),
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                color = when (vote.mine) {
                    Vote.UP -> MaterialTheme.colorScheme.primary
                    Vote.DOWN -> MaterialTheme.colorScheme.error
                    Vote.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.widthIn(min = 16.dp),
            )
            VoteButton(Vote.DOWN, lit = vote.mine == Vote.DOWN) { KoCollab.vote(context, row.setVideoId, Vote.DOWN) }
        }
    }
}

@Composable
private fun VoteButton(direction: Vote, lit: Boolean, onClick: () -> Unit) {
    val label = stringResource(if (direction == Vote.UP) R.string.ko_collab_vote_up else R.string.ko_collab_vote_down)
    Box(
        Modifier
            .minimumInteractiveComponentSize()
            .size(30.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (direction == Vote.UP) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = when {
                !lit -> MaterialTheme.colorScheme.onSurfaceVariant
                direction == Vote.UP -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.error
            },
            modifier = Modifier.size(22.dp),
        )
    }
}
