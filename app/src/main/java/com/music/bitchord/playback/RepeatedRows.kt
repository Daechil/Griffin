package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.playingRowMatcher

/**
 * KO: a song listed more than once: which copy was pressed, and which one is playing.
 *
 * A YouTube playlist tells its copies apart by [Song.setVideoId]. An album, a
 * folder or an imported list has none, so every lookup by [contextEntryKey]
 * landed on the first copy, and every copy lit as the one playing. The queue
 * those start gets a stand-in slot on each copy after the first ([marked]); it
 * travels with the queue item, and says which row it is when the list is drawn.
 */
object RepeatedRows {
    private const val STAND_IN = "repeat:"

    private val Song.ownSlot: String? get() = setVideoId?.takeIf { it.isNotBlank() && !it.startsWith(STAND_IN) }

    /** [songs] as a queue starts from them: each further copy with a stand-in slot, rows with one of their own untouched. */
    fun marked(songs: List<Song>): List<Song> {
        val copies = HashMap<String, Int>()
        return songs.map { song ->
            if (song.ownSlot != null) return@map song
            val copy = copies.merge(song.videoId, 1, Int::plus)!!
            val slot = if (copy == 1) null else "$STAND_IN$copy"
            if (song.setVideoId == slot) song else song.copy(setVideoId = slot)
        }
    }

    /** Where in [page] the row at [index] of [shown] is, [shown] being the page as it is or searched down. */
    fun indexIn(page: List<Song>, shown: List<Song>, index: Int): Int {
        val key = shown.getOrNull(index)?.contextEntryKey() ?: return index
        val copy = (0 until index).count { shown[it].contextEntryKey() == key }
        val copies = page.indices.filter { page[it].contextEntryKey() == key }
        return copies.getOrNull(copy) ?: copies.firstOrNull() ?: index
    }

    /** The [songs] a queue holds that [page] doesn't list yet. */
    fun notOn(page: List<Song>, songs: List<Song>): List<Song> {
        val known = marked(page).mapTo(HashSet()) { it.contextEntryKey() }
        return songs.filter { known.add(it.contextEntryKey()) }
    }

    /**
     * [playingRowMatcher] by place in [rows]: of several copies without a slot,
     * only the one playing, or the first when the song was started elsewhere.
     */
    fun playing(rows: List<Song>, current: Song?): (Int) -> Boolean {
        val matches = playingRowMatcher(rows, current)
        val lit = rows.indices.filter { matches(rows[it]) }
        if (lit.size < 2 || lit.any { rows[it].ownSlot != null }) return { it in lit }
        val copy = current?.setVideoId?.takeIf { it.startsWith(STAND_IN) }?.removePrefix(STAND_IN)?.toIntOrNull() ?: 1
        val row = lit.getOrNull(copy - 1) ?: lit.first()
        return { it == row }
    }
}
