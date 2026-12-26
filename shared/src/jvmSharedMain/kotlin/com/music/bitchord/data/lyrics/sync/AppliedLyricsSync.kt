package com.music.bitchord.data.lyrics.sync

/**
 * KO: the sync value in force, tied to the song and the lyrics it is for, so
 * nothing can put it on others: a song's own value must not touch the next
 * song's first frame, nor end up in the value for all songs.
 */
data class AppliedLyricsSync(
    /** The song playing; null when nothing is. */
    val trackKey: String? = null,
    /** The listener's value for every song. */
    val globalMs: Int = 0,
    /** The song's own values, if it has any. */
    val record: SongSyncRecord? = null,
    /** What [record] is read against: the sound playing and the lyrics shown. */
    val now: SyncNow = SyncNow(),
) {
    val lyricsId: String? get() = now.lyricsId

    /** The song's own part, and where it comes from. */
    val song: SongOffset = SyncOffsets.songOffset(record, now)

    /** What the words are moved by: positive shows them later. */
    val appliedMs: Int = SyncOffsets.appliedMs(globalMs = globalMs, songMs = song.songMs)

    /**
     * The value for a surface drawing [trackKey] with the lyrics [lyricsId], or
     * with the ones shown here when it has none of its own to name. Another
     * song than the one this is for gets the global value alone.
     */
    fun offsetMsFor(trackKey: String?, lyricsId: String? = null): Int = when {
        trackKey != this.trackKey -> SyncOffsets.appliedMs(globalMs = globalMs, songMs = 0)
        lyricsId == null || lyricsId == this.lyricsId -> appliedMs
        else -> copy(now = now.copy(lyricsId = lyricsId)).appliedMs
    }
}
