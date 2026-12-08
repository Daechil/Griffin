package com.music.bitchord.data.lyrics

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * The lyrics already sitting inside a downloaded file.
 *
 * The read side of what the download path wrote — see `MediaTagger`, and the
 * three taggers under it. A track that was downloaded had its lyrics fetched
 * once, at download time, and written into the file; asking four servers for
 * them again every time it is played is a network round trip to arrive at a
 * string that is already on disk, and it is the reason a downloaded song showed
 * nothing at all with the connection off.
 *
 * Two fields are read, in this order:
 *
 *  - `BITCHORD_LYRICS`, this app's own, holding the "enhanced" A2 form with the
 *    word timings intact — see [toEnhancedLrc].
 *  - the container's standard lyrics field, holding plain `[mm:ss.xx]` LRC.
 *
 * The second is what every other player reads and what older downloads have,
 * so it is the fallback rather than the exception. Preferring the first is what
 * keeps a downloaded song lighting up word by word instead of a line at a time.
 *
 * Never throws. A file that isn't one of the three containers, or is one and
 * has no lyrics in it, is a null — the caller falls back to the network, which
 * is exactly what it did before this existed.
 *
 * ### Offline packages
 *
 * One kind of download has no container to have been written into: an HLS or
 * DASH stream is saved as a directory of fMP4 segments behind a playlist, and
 * its `localUri` points at that playlist. `OfflineHls` and `OfflineDash` write
 * the lyrics beside it as a `lyrics.lrc` sidecar for exactly that reason — so
 * [sidecar] is tried first, and a package's lyrics come back the same shape as
 * a tagged file's. Without it those tracks fetched their lyrics from the
 * network on every play and showed none at all offline, which is the failure
 * this whole object exists to prevent.
 */
object EmbeddedLyrics {

    private const val TAG = "BitChord"

    /**
     * Most bytes worth pulling to find a tag.
     *
     * A cap rather than a size: this reads whatever region of the file holds
     * the metadata, and that region is small in all three containers — but its
     * length is stated *by the file*, so a corrupt or hostile one could claim
     * any number at all. `LyricsTag` caps what it writes at 64k, so anything
     * past this is not a tag this app produced.
     */
    private const val MAX_TAG_BYTES = 8 * 1024 * 1024

    /**
     * Direct `moov` read fallback ceiling when an MP4 has no standard `udta`/`meta`
     * child box under `moov`.
     */
    private const val MP4_MOOV_FALLBACK_BYTES = 512 * 1024

    /** Initial WebM/Matroska tail window: covers tags plus typical embedded artwork. */
    private const val WEBM_TAIL_INITIAL = 512 * 1024

    /** Extended WebM tail window when EOF ends with an attached JPEG/PNG cover. */
    private const val WEBM_TAIL_EXTENDED = 2 * 1024 * 1024

    /** Overlap between initial and extended WebM tail reads so a tag straddling the boundary isn't split. */
    private const val WEBM_TAIL_OVERLAP = 64 * 1024

    /** Prefix checked for Matroska muxers that place `Tags` near the start of the Segment. */
    private const val WEBM_HEAD_BYTES = 64 * 1024

    /** Upper bound on non-seekable stream scanning so a huge or hostile stream cannot spin forever. */
    private const val MAX_STREAM_SCAN_BYTES = 64L * 1024 * 1024

    /** Guards container box/block/frame loops against malformed zero-progress files. */
    private const val MAX_CONTAINER_STEPS = 4_096

    /**
     * The lyrics inside [uriString], or null when it has none worth showing.
     *
     * Touches the filesystem, so it runs on [Dispatchers.IO] regardless of
     * where it is called from.
     */
    suspend fun forUri(context: Context, uriString: String): List<LyricLine>? =
        withContext(Dispatchers.IO) {
            val raw = runCatchingCancellable { read(context, Uri.parse(uriString)) }
                .onFailure { Log.d(TAG, "no embedded lyrics in $uriString: ${it.message}") }
                .getOrNull()
                ?: return@withContext null
            // The same last pass the network sources get, so a downloaded track
            // and a streamed one draw their backing vocals the same way.
            linesOf(raw)?.withBackgroundVocals()
        }

    /**
     * [raw] as lines: LRC where it is stamped, else the words as plain,
     * unsynced lines — which is how most taggers store lyrics, and what an
     * MP3's `USLT` usually holds (#1020). Null when there is nothing to show.
     */
    internal fun linesOf(raw: String): List<LyricLine>? {
        val synced = LrcLib.parseLrc(raw).takeIf { lines -> lines.any { it.text.isNotBlank() } }
        if (synced != null) return synced
        // An LRC header with no stamped lines under it (`[ar:…]`, `[ti:…]`,
        // `[length:…]`) is metadata, not words to sing.
        return raw.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !LRC_ID_TAG.matches(it) }
            .map { LyricLine(0L, it) }.toList().ifEmpty { null }
    }

    /**
     * Whether [lines] carry timing. Only timed lyrics from the file end the
     * lookup; plain ones are a fallback a network source may still beat with
     * synced lines, as every MP3 got before its `USLT` was read.
     */
    fun isSynced(lines: List<LyricLine>): Boolean = lines.any { it.timeMs > 0L }

    /** The raw LRC text for the file, preferring this app's word-timed field. */
    private fun read(context: Context, uri: Uri): String? {
        sidecar(uri.path.takeIf { uri.scheme == "file" })?.let { return it }
        if (uri.scheme == "file") {
            val file = uri.path?.let(::File)?.takeIf(File::isFile) ?: return null
            return fromFile(file)
        }
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            pfd.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { fis ->
                    val channel = fis.channel
                    val size = runCatching { channel.size() }.getOrNull()
                    if (size != null && size > 0L && runCatching { channel.position(0L) }.isSuccess) {
                        return fromChannel(channel, size)
                    }
                }
            }
        }
        return context.contentResolver.openInputStream(uri)?.use { fromStream(it) }
    }

    /**
     * The `lyrics.lrc` written next to the offline package playlist at [path].
     *
     * Recognised by the playlist rather than by the directory it sits in: the
     * package lives under a path this module has no business knowing, and a
     * local `.m3u8` is only ever one of these packages — nothing else in the
     * app saves a playlist to disk. What the sidecar holds is the enhanced A2
     * form where the download found one, which is why it is preferred over a
     * container search rather than used as a fallback to it.
     *
     * Takes the path rather than the `Uri` it came out of so the pairing with
     * the writers can be tested on a real directory, without a device.
     */
    internal fun sidecar(path: String?): String? {
        val playlist = path?.let(::File)?.takeIf { it.name.endsWith(".m3u8", ignoreCase = true) }
            ?: return null
        val file = File(playlist.parentFile ?: return null, "lyrics.lrc")
        // Bounded for the same reason [MAX_TAG_BYTES] is: this is read into a
        // string, and the size on disk is the only thing that says how big one.
        if (!file.isFile || file.length() !in 1..MAX_TAG_BYTES.toLong()) return null
        return runCatching { file.readText() }
            .onFailure { Log.d(TAG, "could not read $file: ${it.message}") }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    /**
     * The raw LRC text in [head], whichever of the three containers it is.
     *
     * Split from [read] so the parsing can be tested against bytes a tagger
     * just produced, without a device or a `Context` in the way — the round
     * trip is the only thing that proves a reader and a writer agree.
     */
    internal fun fromBytes(head: ByteArray): String? {
        val found = when {
            head.startsWith(FLAC_MAGIC) -> flac(head)
            head.startsWith(MATROSKA_MAGIC) -> matroska(head)
            head.isMp4() -> mp4(head)
            head.startsWith(ID3_MAGIC) -> id3(head)
            else -> null
        }
        return found?.takeIf { it.isNotBlank() }
    }

    /** Reads only the container metadata/tail region from [file] via random access. */
    internal fun fromFile(file: File): String? {
        if (!file.isFile) return null
        return RandomAccessFile(file, "r").use { raf ->
            fromChannel(raf.channel, raf.length())
        }
    }

    /** Reads only the format-specific header or tail slice from a seekable [channel]. */
    internal fun fromChannel(channel: FileChannel, fileSize: Long = channel.size()): String? {
        if (fileSize < 4L) return null
        val probeLen = minOf(fileSize, 16L).toInt()
        val head = readAt(channel, 0L, probeLen) ?: return null
        val found = when {
            head.startsWith(FLAC_MAGIC) -> flacChannel(channel, fileSize)
            head.startsWith(MATROSKA_MAGIC) -> matroskaChannel(channel, fileSize)
            head.isMp4() -> mp4Channel(channel, fileSize)
            head.startsWith(ID3_MAGIC) -> id3Channel(channel, fileSize, head)
            else -> null
        }
        return found?.takeIf { it.isNotBlank() }
    }

    /** Stream-only fallback for non-seekable URIs: parses headers incrementally without an 8MB buffer. */
    internal fun fromStream(input: InputStream): String? {
        val probe = readUpTo(input, 16)
        if (probe.size < 4) return null
        val combined = SequenceInputStream(ByteArrayInputStream(probe), input)
        val found = when {
            probe.startsWith(FLAC_MAGIC) -> flacStream(combined)
            probe.startsWith(MATROSKA_MAGIC) -> matroskaStream(combined)
            probe.isMp4() -> mp4Stream(combined)
            probe.startsWith(ID3_MAGIC) -> id3Stream(combined)
            else -> null
        }
        return found?.takeIf { it.isNotBlank() }
    }

    // ---- MP4 / M4A ----------------------------------------------------------

    /**
     * The `©lyr` atom's text, or this app's freeform one where it is present.
     *
     * Both live under `moov/udta/meta/ilst`, and the search is scoped to `moov`
     * rather than run over the file: a four-byte pattern turns up in audio data
     * often enough that scanning the whole thing would eventually read a frame
     * as a tag. Inside `moov` the same pattern is a tag or it is nothing.
     */
    private fun mp4(bytes: ByteArray): String? {
        val moov = topLevelBox(bytes, "moov") ?: return null
        // Exclusive, and deliberately so: the lyrics are the last item written
        // into `ilst`, so their value ends exactly on `moov`'s own end — an
        // inclusive bound here rejects the one atom this is looking for.
        val end = moov.last + 1
        return ilstText(bytes, moov.first, end, freeform = true)
            ?: ilstText(bytes, moov.first, end, freeform = false)
    }

    /**
     * Walks top-level MP4 boxes via seeks so faststart files only touch `moov`
     * and non-faststart (>8MB) files jump straight past `mdat` to the trailing `moov`.
     */
    private fun mp4Channel(channel: FileChannel, fileSize: Long): String? {
        var pos = 0L
        var steps = 0
        while (pos + 8L <= fileSize && steps++ < MAX_CONTAINER_STEPS) {
            val header = readBoxHeader(channel, pos, fileSize) ?: return null
            val boxEnd = if (header.size > fileSize - pos) fileSize else pos + header.size
            if (header.type == "moov") {
                return mp4MoovChannel(channel, pos + header.headerLen, boxEnd)
            }
            if (header.toEof) return null
            pos = boxEnd
        }
        return null
    }

    private fun mp4MoovChannel(channel: FileChannel, moovContentStart: Long, moovEnd: Long): String? {
        var pos = moovContentStart
        var steps = 0
        var foundMetaBox = false
        while (pos + 8L <= moovEnd && steps++ < MAX_CONTAINER_STEPS) {
            val header = readBoxHeader(channel, pos, moovEnd) ?: break
            val childEnd = if (header.size > moovEnd - pos) moovEnd else pos + header.size
            if (header.type == "udta" || header.type == "meta") {
                foundMetaBox = true
                val len = (childEnd - pos).coerceAtMost(MAX_TAG_BYTES.toLong()).toInt()
                if (len > 0) {
                    val bytes = readAt(channel, pos, len)
                    if (bytes != null) {
                        val text = ilstText(bytes, 0, bytes.size, freeform = true)
                            ?: ilstText(bytes, 0, bytes.size, freeform = false)
                        if (text != null) return text
                    }
                }
            }
            if (header.toEof) break
            pos = childEnd
        }
        val moovLen = moovEnd - moovContentStart
        if (!foundMetaBox && moovLen in 1L..MP4_MOOV_FALLBACK_BYTES.toLong()) {
            val bytes = readAt(channel, moovContentStart, moovLen.toInt()) ?: return null
            return ilstText(bytes, 0, bytes.size, freeform = true)
                ?: ilstText(bytes, 0, bytes.size, freeform = false)
        }
        return null
    }

    private fun mp4Stream(stream: InputStream): String? {
        var scanned = 0L
        var steps = 0
        val scratch = ByteArray(16 * 1024)
        while (steps++ < MAX_CONTAINER_STEPS && scanned < MAX_STREAM_SCAN_BYTES) {
            val hdr = readExact(stream, 8) ?: return null
            val declared = readU32(hdr, 0)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            val headerLen: Int
            val size: Long
            val toEof = declared == 0L
            if (declared == 1L) {
                val ext = readExact(stream, 8) ?: return null
                size = readU64(ext, 0)
                headerLen = 16
            } else {
                size = declared
                headerLen = 8
            }
            if (!toEof && size < headerLen) return null
            if (type == "moov") {
                val bytes = if (toEof) {
                    stream.readAtMost(MAX_TAG_BYTES)
                } else {
                    val payloadLen = (size - headerLen).coerceAtMost(MAX_TAG_BYTES.toLong()).toInt()
                    readUpTo(stream, payloadLen)
                }
                return ilstText(bytes, 0, bytes.size, freeform = true)
                    ?: ilstText(bytes, 0, bytes.size, freeform = false)
            }
            if (toEof) return null
            val payload = size - headerLen
            if (scanned + size > MAX_STREAM_SCAN_BYTES) return null
            if (!skipFully(stream, payload, scratch)) return null
            scanned += size
        }
        return null
    }

    private class BoxHeader(val type: String, val size: Long, val headerLen: Int, val toEof: Boolean)

    private fun readBoxHeader(channel: FileChannel, pos: Long, limit: Long): BoxHeader? {
        if (pos + 8L > limit) return null
        val hdr = readAt(channel, pos, 8) ?: return null
        val declared = readU32(hdr, 0)
        val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
        val headerLen: Int
        val size: Long
        val toEof = declared == 0L
        if (declared == 1L) {
            if (pos + 16L > limit) return null
            val ext = readAt(channel, pos + 8L, 8) ?: return null
            size = readU64(ext, 0)
            headerLen = 16
        } else if (toEof) {
            size = limit - pos
            headerLen = 8
        } else {
            size = declared
            headerLen = 8
        }
        if (size < headerLen) return null
        return BoxHeader(type, size, headerLen, toEof)
    }

    /**
     * The bounds of a top-level box, without walking into it.
     *
     * `moov` is not required to come before the audio — a file written without
     * the faststart pass puts it after `mdat` — so this steps box to box rather
     * than assuming a position.
     */
    private fun topLevelBox(bytes: ByteArray, type: String): IntRange? {
        var pos = 0
        while (pos + 8 <= bytes.size) {
            val declared = readU32(bytes, pos)
            var headerLen = 8
            var size = declared
            if (declared == 1L) {
                if (pos + 16 > bytes.size) return null
                size = readU64(bytes, pos + 8)
                headerLen = 16
            } else if (declared == 0L) {
                size = (bytes.size - pos).toLong()
            }
            if (size < headerLen || size > Int.MAX_VALUE) return null
            val end = (pos + size).toInt().coerceAtMost(bytes.size)
            if (String(bytes, pos + 4, 4, Charsets.ISO_8859_1) == type) return pos until end
            pos += size.toInt()
        }
        return null
    }

    /**
     * The text of the lyrics item inside [within].
     *
     * [freeform] picks which of the two: this app's `----` item, whose name is
     * carried in a `name` box beside the value, or the standard `©lyr`, whose
     * four-byte type *is* the name. They are stored differently enough that one
     * search cannot find both.
     */
    private fun ilstText(bytes: ByteArray, from: Int, endExclusive: Int, freeform: Boolean): String? {
        val marker = if (freeform) WORD_LYRICS_FIELD.toByteArray(Charsets.UTF_8) else LYR_ATOM
        var at = from
        while (true) {
            val found = bytes.indexOf(marker, at, endExclusive) ?: return null
            // The value is the first `data` box after the name, in both layouts:
            // a freeform item is mean/name/data, a standard one is type/data.
            val data = bytes.indexOf(DATA_ATOM, found, endExclusive) ?: return null
            dataText(bytes, data, endExclusive)?.let { return it }
            at = found + marker.size
        }
    }

    /**
     * An iTunes `data` box's payload as text.
     *
     * The box is version/flags(4) + locale(4) + the value, and the length in
     * front of it is what says where the value stops — a lyric sheet has
     * newlines in it and nothing else terminates it.
     */
    private fun dataText(bytes: ByteArray, dataAt: Int, endExclusive: Int): String? {
        val start = dataAt - 4
        if (start < 0 || dataAt + 12 > endExclusive) return null
        val size = readU32(bytes, start).toInt()
        if (size <= 16 || start + size > endExclusive) return null
        // Type indicator 1 is UTF-8 text; a cover's 13/14 is the other thing a
        // `data` box holds, and decoding a JPEG as a string is not a lyric.
        if (readU32(bytes, dataAt + 4).toInt() != 1) return null
        return String(bytes, dataAt + 12, start + size - (dataAt + 12), Charsets.UTF_8)
    }

    // ---- FLAC ---------------------------------------------------------------

    /**
     * The `LYRICS` (or [WORD_LYRICS_FIELD]) comment out of the `VORBIS_COMMENT` block.
     *
     * Every length in the block is **little-endian** — it reuses Ogg Vorbis'
     * layout, which is the one part of FLAC that isn't big-endian.
     */
    private fun flac(bytes: ByteArray): String? {
        var pos = FLAC_MAGIC.size
        while (pos + 4 <= bytes.size) {
            val flags = bytes[pos].toInt() and 0xFF
            val length = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            val start = pos + 4
            if (start + length > bytes.size) return null
            if (flags and 0x7F == FLAC_VORBIS_COMMENT) {
                return vorbisComment(bytes, start, start + length)
            }
            if (flags and 0x80 != 0) return null
            pos = start + length
        }
        return null
    }

    private fun flacChannel(channel: FileChannel, fileSize: Long): String? {
        var pos = FLAC_MAGIC.size.toLong()
        var steps = 0
        while (pos + 4L <= fileSize && steps++ < MAX_CONTAINER_STEPS) {
            val hdr = readAt(channel, pos, 4) ?: return null
            val flags = hdr[0].toInt() and 0xFF
            val length = ((hdr[1].toInt() and 0xFF) shl 16) or
                ((hdr[2].toInt() and 0xFF) shl 8) or
                (hdr[3].toInt() and 0xFF)
            val start = pos + 4L
            if (start + length > fileSize) return null
            if (flags and 0x7F == FLAC_VORBIS_COMMENT) {
                if (length > MAX_TAG_BYTES) return null
                val block = readAt(channel, start, length) ?: return null
                return vorbisComment(block, 0, block.size)
            }
            if (flags and 0x80 != 0) return null
            pos = start + length
        }
        return null
    }

    private fun flacStream(stream: InputStream): String? {
        val scratch = ByteArray(16 * 1024)
        if (!skipFully(stream, FLAC_MAGIC.size.toLong(), scratch)) return null
        var steps = 0
        var scanned = FLAC_MAGIC.size.toLong()
        while (steps++ < MAX_CONTAINER_STEPS && scanned < MAX_STREAM_SCAN_BYTES) {
            val hdr = readExact(stream, 4) ?: return null
            val flags = hdr[0].toInt() and 0xFF
            val length = ((hdr[1].toInt() and 0xFF) shl 16) or
                ((hdr[2].toInt() and 0xFF) shl 8) or
                (hdr[3].toInt() and 0xFF)
            if (flags and 0x7F == FLAC_VORBIS_COMMENT) {
                if (length > MAX_TAG_BYTES) return null
                val block = readExact(stream, length) ?: return null
                return vorbisComment(block, 0, block.size)
            }
            if (flags and 0x80 != 0) return null
            if (!skipFully(stream, length.toLong(), scratch)) return null
            scanned += 4L + length
        }
        return null
    }

    private fun vorbisComment(bytes: ByteArray, start: Int, end: Int): String? {
        var pos = start
        fun u32(): Int? {
            if (pos + 4 > end) return null
            val v = (bytes[pos].toInt() and 0xFF) or ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 16) or ((bytes[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return v
        }
        val vendor = u32() ?: return null
        pos += vendor
        val count = u32() ?: return null
        var plain: String? = null
        repeat(count.coerceAtMost(4_096)) {
            val length = u32() ?: return plain
            if (length < 0 || pos + length > end) return plain
            val entry = String(bytes, pos, length, Charsets.UTF_8)
            pos += length
            val name = entry.substringBefore('=').uppercase()
            val value = entry.substringAfter('=', "")
            // This app's own field wins outright; the standard one is held in
            // case it turns out to be the only one there.
            if (name == WORD_LYRICS_FIELD && value.isNotBlank()) return value
            if (name == "LYRICS" && plain == null && value.isNotBlank()) plain = value
        }
        return plain
    }

    // ---- Matroska / WebM ----------------------------------------------------

    /**
     * The `LYRICS` SimpleTag's string.
     *
     * Scanned for rather than walked down to: the tags a download writes are
     * appended after everything else (see `WebmTagger`), so reaching them
     * properly would mean parsing the whole Segment — every cluster of audio —
     * to arrive at the last few hundred bytes. The name is matched inside a
     * `TagName` element and the value read out of the `TagString` that follows,
     * so this is looking at tag structure rather than guessing at loose bytes.
     */
    private fun matroska(bytes: ByteArray): String? {
        var plain: String? = null
        for (name in listOf(WORD_LYRICS_FIELD, "LYRICS")) {
            val needle = name.toByteArray(Charsets.US_ASCII)
            var from = 0
            while (true) {
                val at = bytes.indexOf(needle, from, bytes.size) ?: break
                from = at + needle.size
                // The name element's own header sits immediately in front of it:
                // id(2) + a one-byte length for a name this short.
                if (at < 3 || bytes[at - 3] != ID_TAGNAME[0] || bytes[at - 2] != ID_TAGNAME[1]) continue
                if ((bytes[at - 1].toInt() and 0x7F) != needle.size) continue
                val string = bytes.indexOf(ID_TAGSTRING, from, bytes.size) ?: continue
                val size = readVint(bytes, string + 2) ?: continue
                val valueAt = string + 2 + size.width
                if (size.value <= 0 || valueAt + size.value > bytes.size) continue
                val value = String(bytes, valueAt, size.value.toInt(), Charsets.UTF_8)
                if (value.isBlank()) continue
                if (name == WORD_LYRICS_FIELD) return value
                if (plain == null) plain = value
            }
        }
        return plain
    }

    /**
     * Reads WebM/Matroska tags directly from the file tail so >8MB tracks work
     * without reading audio clusters, expanding the tail only when EOF ends in an
     * attached cover image, plus a small head probe for front-tagged MKVs.
     */
    private fun matroskaChannel(channel: FileChannel, fileSize: Long): String? {
        val tailLen = minOf(fileSize, WEBM_TAIL_INITIAL.toLong()).toInt()
        val tailStart = fileSize - tailLen
        val tail = readAt(channel, tailStart, tailLen) ?: return null
        matroska(tail)?.let { return it }
        if (tailStart == 0L) return null

        val headLen = minOf(fileSize, WEBM_HEAD_BYTES.toLong()).toInt()
        readAt(channel, 0L, headLen)?.let { matroska(it) }?.let { return it }

        if (endsWithImageAttachment(tail)) {
            val extStart = (fileSize - WEBM_TAIL_EXTENDED.toLong()).coerceAtLeast(0L)
            val extEnd = minOf(fileSize, tailStart + WEBM_TAIL_OVERLAP.toLong())
            val extLen = (extEnd - extStart).toInt()
            if (extLen > 0) {
                readAt(channel, extStart, extLen)?.let { matroska(it) }?.let { return it }
            }
        }
        return null
    }

    private fun matroskaStream(stream: InputStream): String? {
        val head = readUpTo(stream, WEBM_HEAD_BYTES)
        if (head.isEmpty()) return null
        matroska(head)?.let { return it }
        if (head.size < WEBM_HEAD_BYTES) return null

        val ring = ByteArray(WEBM_TAIL_INITIAL)
        head.copyInto(ring, 0, 0, head.size)
        var writePos = head.size % ring.size
        var totalRead = head.size.toLong()
        val buf = ByteArray(16 * 1024)
        while (totalRead < MAX_STREAM_SCAN_BYTES) {
            val want = minOf(buf.size.toLong(), MAX_STREAM_SCAN_BYTES - totalRead).toInt()
            val n = stream.read(buf, 0, want)
            if (n <= 0) break
            var off = 0
            while (off < n) {
                val copy = minOf(n - off, ring.size - writePos)
                buf.copyInto(ring, writePos, off, off + copy)
                writePos = (writePos + copy) % ring.size
                off += copy
            }
            totalRead += n
        }
        val tail = if (totalRead <= ring.size) {
            ring.copyOf(totalRead.toInt())
        } else {
            val out = ByteArray(ring.size)
            val first = ring.size - writePos
            ring.copyInto(out, 0, writePos, ring.size)
            ring.copyInto(out, first, 0, writePos)
            out
        }
        return matroska(tail)
    }

    private fun endsWithImageAttachment(tail: ByteArray): Boolean {
        if (tail.size >= 2 && tail[tail.size - 2] == 0xFF.toByte() && tail[tail.size - 1] == 0xD9.toByte()) {
            return true
        }
        if (tail.size >= PNG_IEND.size) {
            val base = tail.size - PNG_IEND.size
            if (PNG_IEND.indices.all { tail[base + it] == PNG_IEND[it] }) return true
        }
        return false
    }

    private class Vint(val value: Long, val width: Int)

    /**
     * An EBML variable-length integer: the highest set bit of the first byte
     * gives the width, and the bits after it are the value.
     */
    private fun readVint(bytes: ByteArray, offset: Int): Vint? {
        if (offset >= bytes.size) return null
        val first = bytes[offset].toInt() and 0xFF
        if (first == 0) return null
        var width = 1
        var mask = 0x80
        while (first and mask == 0) {
            mask = mask shr 1
            width++
        }
        if (offset + width > bytes.size) return null
        var value = (first and mask.inv() and 0xFF).toLong()
        for (i in 1 until width) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return Vint(value, width)
    }

    // ---- Bytes --------------------------------------------------------------

    /** Reads up to [max] bytes, bounded for streaming fallbacks without blind 8MB prefixes. */
    private fun InputStream.readAtMost(max: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(max, 1 shl 14))
        val buffer = ByteArray(1 shl 14)
        var total = 0
        while (total < max) {
            val read = read(buffer, 0, minOf(buffer.size, max - total))
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun readAt(channel: FileChannel, offset: Long, length: Int): ByteArray? {
        if (length <= 0) return ByteArray(0)
        val out = ByteArray(length)
        val buf = ByteBuffer.wrap(out)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n <= 0) break
            pos += n
        }
        val read = buf.position()
        return when {
            read == 0 -> null
            read == length -> out
            else -> out.copyOf(read)
        }
    }

    private fun readUpTo(stream: InputStream, max: Int): ByteArray {
        if (max <= 0) return ByteArray(0)
        val out = ByteArray(max)
        var total = 0
        while (total < max) {
            val n = stream.read(out, total, max - total)
            if (n <= 0) break
            total += n
        }
        return if (total == max) out else out.copyOf(total)
    }

    private fun readExact(stream: InputStream, count: Int): ByteArray? {
        val bytes = readUpTo(stream, count)
        return if (bytes.size == count) bytes else null
    }

    private fun skipFully(stream: InputStream, count: Long, scratch: ByteArray): Boolean {
        var left = count
        while (left > 0L) {
            val skipped = stream.skip(left)
            if (skipped > 0L) {
                left -= skipped
                continue
            }
            val n = stream.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (n <= 0) return false
            left -= n
        }
        return true
    }

    // ---- MP3 (ID3v2) ---------------------------------------------------------

    /**
     * The first `USLT` frame's text (`ULT` in ID3v2.2): the lyrics field every
     * MP3 tagger writes, and the one other players read (#1020).
     *
     * ponytail: v2.4's per-frame unsynchronisation and compression flags are
     * not undone; such a frame reads as no lyrics, as every MP3 did before.
     */
    private fun id3(head: ByteArray): String? {
        if (head.size < 10) return null
        val major = head[3].toInt()
        if (major !in 2..4) return null
        val flags = head[5].toInt()
        val tagEnd = minOf(head.size, 10 + syncsafe(head, 6))
        // v2.2 and v2.3 may unsynchronise the whole tag: FF 00 stands for FF.
        val bytes = if (flags and 0x80 != 0 && major < 4) deUnsync(head, 10, tagEnd) else head.copyOfRange(10, tagEnd)
        var at = 0
        if (flags and 0x40 != 0 && major >= 3 && bytes.size >= 4) {
            at += if (major == 4) syncsafe(bytes, 0) else readU32(bytes, 0).toInt() + 4
        }
        val idLength = if (major == 2) 3 else 4
        val headerLength = if (major == 2) 6 else 10
        val wanted = if (major == 2) "ULT" else "USLT"
        while (at in 0..bytes.size - headerLength) {
            if (bytes[at] == 0.toByte()) break // padding
            val id = String(bytes, at, idLength, Charsets.ISO_8859_1)
            val size = when (major) {
                2 -> ((bytes[at + 3].toInt() and 0xFF) shl 16) or ((bytes[at + 4].toInt() and 0xFF) shl 8) or
                    (bytes[at + 5].toInt() and 0xFF)
                4 -> syncsafe(bytes, at + 4)
                else -> readU32(bytes, at + 4).toInt()
            }
            val body = at + headerLength
            if (size <= 0 || body + size > bytes.size) break
            if (id == wanted) usltText(bytes, body, body + size)?.let { return it }
            at = body + size
        }
        return null
    }

    /** Walks ID3v2 frame headers on [channel], reading only the `USLT`/`ULT` frame body. */
    private fun id3Channel(channel: FileChannel, fileSize: Long, header: ByteArray): String? {
        if (header.size < 10) return null
        val major = header[3].toInt()
        if (major !in 2..4) return null
        val flags = header[5].toInt()
        val tagSize = syncsafe(header, 6)
        if (tagSize <= 0) return null
        val tagEnd = minOf(fileSize, 10L + tagSize.toLong())
        if (flags and 0x80 != 0 && major < 4) {
            val len = minOf(tagEnd, 10L + MAX_TAG_BYTES).toInt()
            val full = readAt(channel, 0L, len) ?: return null
            return id3(full)
        }
        var pos = 10L
        if (flags and 0x40 != 0 && major >= 3 && pos + 4L <= tagEnd) {
            val ext = readAt(channel, pos, 4) ?: return null
            val extSize = if (major == 4) syncsafe(ext, 0).toLong() else readU32(ext, 0) + 4L
            if (extSize < 0L) return null
            pos += extSize
        }
        val idLength = if (major == 2) 3 else 4
        val headerLength = if (major == 2) 6 else 10
        val wanted = if (major == 2) "ULT" else "USLT"
        var steps = 0
        while (pos in 10L..(tagEnd - headerLength) && steps++ < MAX_CONTAINER_STEPS) {
            val fh = readAt(channel, pos, headerLength) ?: break
            if (fh.size < headerLength || fh[0] == 0.toByte()) break
            val id = String(fh, 0, idLength, Charsets.ISO_8859_1)
            val size = when (major) {
                2 -> ((fh[3].toInt() and 0xFF) shl 16) or ((fh[4].toInt() and 0xFF) shl 8) or
                    (fh[5].toInt() and 0xFF)
                4 -> syncsafe(fh, 4)
                else -> readU32(fh, 4).toInt()
            }
            val bodyPos = pos + headerLength
            if (size <= 0 || bodyPos + size > tagEnd) break
            if (id == wanted && size <= MAX_TAG_BYTES) {
                val body = readAt(channel, bodyPos, size) ?: break
                if (body.size == size) {
                    usltText(body, 0, body.size)?.let { return it }
                }
            }
            pos = bodyPos + size
        }
        return null
    }

    private fun id3Stream(stream: InputStream): String? {
        val header = readExact(stream, 10) ?: return null
        val major = header[3].toInt()
        if (major !in 2..4) return null
        val tagSize = syncsafe(header, 6)
        if (tagSize <= 0) return null
        val bodyLen = minOf(tagSize, MAX_TAG_BYTES)
        val body = readUpTo(stream, bodyLen)
        val full = ByteArray(10 + body.size)
        header.copyInto(full, 0)
        body.copyInto(full, 10)
        return id3(full)
    }

    /** encoding, three-letter language, a terminated description, then the lyrics. */
    private fun usltText(bytes: ByteArray, from: Int, until: Int): String? {
        if (until - from < 5) return null
        val charset = when (bytes[from].toInt()) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> return null
        }
        val wide = charset == Charsets.UTF_16 || charset == Charsets.UTF_16BE
        var at = from + 4
        // Skip the description up to and past its terminator.
        while (at < until) {
            if (!wide && bytes[at] == 0.toByte()) { at += 1; break }
            if (wide && at + 1 < until && bytes[at] == 0.toByte() && bytes[at + 1] == 0.toByte()) { at += 2; break }
            at += if (wide) 2 else 1
        }
        if (at >= until) return null
        return String(bytes, at, until - at, charset).trimEnd('\u0000').takeIf { it.isNotBlank() }
    }

    private fun syncsafe(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0x7F) shl 21) or ((b[off + 1].toInt() and 0x7F) shl 14) or
            ((b[off + 2].toInt() and 0x7F) shl 7) or (b[off + 3].toInt() and 0x7F)

    private fun deUnsync(b: ByteArray, from: Int, until: Int): ByteArray {
        val out = ByteArrayOutputStream(until - from)
        var i = from
        while (i < until) {
            out.write(b[i].toInt())
            i += if (b[i] == 0xFF.toByte() && i + 1 < until && b[i + 1] == 0.toByte()) 2 else 1
        }
        return out.toByteArray()
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        return prefix.indices.all { this[it] == prefix[it] }
    }

    /** `ftyp` at offset 4 is what says "this is an MP4" — there is no leading magic. */
    private fun ByteArray.isMp4(): Boolean =
        size > 12 && this[4] == 'f'.code.toByte() && this[5] == 't'.code.toByte() &&
            this[6] == 'y'.code.toByte() && this[7] == 'p'.code.toByte()

    private fun ByteArray.indexOf(needle: ByteArray, from: Int, until: Int): Int? {
        if (needle.isEmpty()) return null
        val last = minOf(until, size) - needle.size
        var i = from.coerceAtLeast(0)
        outer@ while (i <= last) {
            for (j in needle.indices) {
                if (this[i + j] != needle[j]) {
                    i++
                    continue@outer
                }
            }
            return i
        }
        return null
    }

    private fun readU32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)

    private fun readU64(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
        return v
    }

    private const val FLAC_VORBIS_COMMENT = 4
    private val FLAC_MAGIC = "fLaC".toByteArray(Charsets.US_ASCII)
    private val ID3_MAGIC = "ID3".toByteArray(Charsets.US_ASCII)
    private val LRC_ID_TAG = Regex("""\[[A-Za-z#]+:[^\]]*]""")
    private val MATROSKA_MAGIC = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
    private val DATA_ATOM = "data".toByteArray(Charsets.ISO_8859_1)
    private val LYR_ATOM = byteArrayOf(0xA9.toByte()) + "lyr".toByteArray(Charsets.ISO_8859_1)
    private val ID_TAGNAME = byteArrayOf(0x45, 0xA3.toByte())
    private val ID_TAGSTRING = byteArrayOf(0x44, 0x87.toByte())
    private val PNG_IEND = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
}
