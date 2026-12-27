package com.music.bitchord.data.lyrics.sync

/** What a benchmark song's lyrics really have to be moved by. Positive: words come later. */
data class ExpectedOffset(
    val globalMs: Int,
    val songMs: Int,
    /** [globalMs] + [songMs]. */
    val expectedMs: Int,
)

/**
 * KO: the right answer for one benchmark song, from what was set by hand. It
 * holds for the sound and the lyrics it was set on. The automatic value is
 * never part of it, since it is what the answer is to judge. The PC app's
 * exportExpected.ts gives the same.
 *
 * [floatingMs], the floating lyrics window's own extra, is named here to be
 * left out: it says nothing about the song.
 */
fun exportExpected(
    globalMs: Int,
    record: SongSyncRecord?,
    carry: CarriedOver? = null,
    @Suppress("UNUSED_PARAMETER") floatingMs: Int = 0,
): ExpectedOffset {
    val manual = record?.manual?.let { SongSyncRecord(trackKey = record.trackKey, manual = it) }
    // No sound and no lyrics named: the value as it was set, with no difference claimed.
    val songMs = SyncOffsets.songOffset(manual, SyncNow(carry = carry)).songMs
    val global = SyncOffsets.appliedMs(globalMs = globalMs, songMs = 0)
    return ExpectedOffset(globalMs = global, songMs = songMs, expectedMs = global + songMs)
}
