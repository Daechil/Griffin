package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import java.security.MessageDigest

/**
 * KO: names a set of lyrics by when its lines are sung and nothing else: the
 * first 16 hex digits of SHA-256 over every sung line's start, in hundredths of
 * a second, joined with ",". Gaps and blank lines are left out because parsers
 * place them differently; the words never go in. Give it the lines as looked
 * up, before anything reshapes them for display. Null without times. The PC
 * app names the same lyrics the same.
 */
fun lyricsIdOf(lines: List<LyricLine>): String? {
    val sung = lines.filter { it.text.isNotBlank() }
    if (sung.none { it.timeMs > 0L || it.isWordSynced }) return null
    return sha256Hex(sung.joinToString(",") { Math.floorDiv(it.timeMs + 5L, 10L).toString() }).take(16)
}

/** Lower-case hex. */
fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
