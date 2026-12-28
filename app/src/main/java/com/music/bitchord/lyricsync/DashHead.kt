package com.music.bitchord.lyricsync

import android.media.MediaDataSource
import androidx.media3.common.MimeTypes
import com.music.bitchord.data.Http
import com.music.bitchord.data.runCatchingCancellable
import com.music.bitchord.data.sources.lossless.LosslessManifests
import com.music.bitchord.playback.StreamContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.ceil
import kotlin.math.min

/**
 * KO: the beginning of a sound that comes in pieces, as Tidal's does: the
 * initialisation and the first segments behind it, joined into what a decoder
 * reads as one file. Fetched apart from playback and kept in memory only. What
 * cannot be followed, or does not come whole, is null and not guessed at.
 */
internal object DashHead {
    /** [source] states its size, without which a FLAC is not unpacked. [lengthMs] is the whole song's. */
    class Sound(val source: MediaDataSource, val lengthMs: Long?)

    /** What more would be fetched beside the beginning grows with each. */
    private const val AT_ONCE = 3
    private const val MAX_SEGMENTS = 10_000
    private const val MAX_MANIFEST_BYTES = 1024L * 1024

    /** Of the file as a whole, or of a segment on its own: neither is true of the pieces joined. */
    private val INDEXES = setOf("styp", "sidx", "ssix")

    /** Whether [url] is a manifest this follows. An HLS playlist is not. */
    fun reads(url: String): Boolean = StreamContainer.manifestMimeOf(url) == MimeTypes.APPLICATION_MPD

    /**
     * The first [EnvelopeAlign.HEAD_SEC] of the sound [url] describes, or as many
     * whole segments of it as [most] bytes hold. Cancelling breaks the requests off;
     * once it is not [wanted] no further one is made.
     */
    suspend fun fetch(url: String, headers: Map<String, String>, most: Long, wanted: () -> Boolean, client: OkHttpClient = Http.transportClient): Sound? =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                if (!wanted()) return@runCatchingCancellable null
                fun request(to: HttpUrl) = Request.Builder().url(to).apply { headers.forEach { (name, value) -> header(name, value) } }.build()
                val plan = if (url.startsWith("file:")) {
                    planOf(LosslessManifests.read(url), null)
                } else {
                    client.answered(request(url.toHttpUrlOrNull() ?: return@runCatchingCancellable null)) { response ->
                        planOf(response.read(MAX_MANIFEST_BYTES)?.decodeToString() ?: throw IOException("manifest too long"), response.request.url)
                    }
                }
                if (!wanted()) return@runCatchingCancellable null
                val init = client.answered(request(plan.initialization)) { it.read(most) } ?: return@runCatchingCancellable null
                val segments = segments(plan.media, most - init.size, wanted) { to, use -> client.answered(request(to), use) }
                if (segments.isEmpty() || !wanted()) return@runCatchingCancellable null
                Sound(Joined(listOf(joinable(init, "moov")) + segments), plan.lengthMs)
            }.getOrNull()
        }

    /**
     * The first of [urls] that fit in [most] bytes together. Each is let in behind the
     * one before it, once its size is known, so that however they arrive the bytes go
     * to the beginning; what does not fit is broken off unread.
     */
    private suspend fun segments(
        urls: List<HttpUrl>,
        most: Long,
        wanted: () -> Boolean,
        answered: suspend (HttpUrl, suspend (Response) -> ByteArray?) -> ByteArray?,
    ): List<ByteArray> = coroutineScope {
        val free = Semaphore(AT_ONCE)
        // The bytes taken up to and with each segment, or FULL.
        val upTo = List(urls.size) { CompletableDeferred<Long>() }
        val coming = mutableListOf<Deferred<ByteArray?>>()
        for ((at, url) in urls.withIndex()) {
            free.acquire()
            if (!wanted() || !roomForAnother(upTo.take(at), most)) break
            coming += async {
                try {
                    answered(url) { response ->
                        val before = if (at == 0) 0L else upTo[at - 1].await()
                        val size = response.body.contentLength()
                        val bytes = if (before == FULL || before + size > most) {
                            null
                        } else {
                            if (size >= 0) upTo[at].complete(before + size)
                            response.read(most - before)
                        }
                        upTo[at].complete(if (bytes == null) FULL else before + bytes.size)
                        bytes?.let { joinable(it, "moof", "mdat") }
                    }
                } finally {
                    free.release()
                }
            }
        }
        coming.awaitAll().takeWhile { it != null }.filterNotNull()
    }

    private const val FULL = -1L

    /** Whether one more segment is likely to fit, by the largest so far. The first few are asked for without knowing. */
    private fun roomForAnother(upTo: List<Deferred<Long>>, most: Long): Boolean {
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        val known = upTo.takeWhile { it.isCompleted }.map { it.getCompleted() }
        if (known.isEmpty()) return true
        if (FULL in known) return false
        val largest = (listOf(0L) + known).zipWithNext { before, after -> after - before }.max()
        return known.last() + largest * (upTo.size - known.size + 1) <= most
    }

    /** [use]s the answer to [request], which must be a success. The request ends with whoever asked. */
    private suspend fun <T> OkHttpClient.answered(request: Request, use: suspend (Response) -> T): T = coroutineScope {
        val call = newCall(request)
        val watch = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { if (it.isSuccessful) use(it) else throw IOException("HTTP ${it.code}") }
        } finally {
            watch.cancel()
        }
    }

    /** The whole body, or null if it is longer than [most]. One that breaks off is an error. */
    private fun Response.read(most: Long): ByteArray? {
        if (body.contentLength() > most) return null
        val source = body.source()
        return if (source.request(most + 1)) null else source.readByteArray()
    }

    /** [bytes] without their indexes; an error unless they are whole boxes with all of [needed] among them. */
    private fun joinable(bytes: ByteArray, vararg needed: String): ByteArray {
        val from = Buffer().write(bytes)
        val kept = Buffer()
        val found = mutableSetOf<String>()
        while (!from.exhausted()) {
            if (from.size < 8) throw IOException("not a segment")
            var length = from.peek().readInt().toLong() and 0xffffffffL
            val type = from.peek().run { skip(4); readString(4, Charsets.ISO_8859_1) }
            if (length == 1L && from.size >= 16) length = from.peek().run { skip(8); readLong() }
            if (length < 8 || length > from.size) throw IOException("not a segment")
            found += type
            if (type in INDEXES) from.skip(length) else kept.write(from, length)
        }
        if (!found.containsAll(needed.toList())) throw IOException("not a segment")
        return kept.readByteArray()
    }

    private class Joined(private val pieces: List<ByteArray>) : MediaDataSource() {
        private val starts = pieces.runningFold(0L) { sum, piece -> sum + piece.size }
        override fun getSize(): Long = starts.last()
        override fun close() = Unit
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (position !in 0 until starts.last()) return -1
            var at = starts.binarySearch(position).let { if (it >= 0) it else -it - 2 }
            var read = 0
            while (read < size && at < pieces.size) {
                val from = (position + read - starts[at]).toInt()
                val length = min(size - read, pieces[at].size - from)
                pieces[at].copyInto(buffer, offset + read, from, from + length)
                read += length
                at++
            }
            return read
        }
    }

    // ---- The manifest --------------------------------------------------------------

    /** The segments that begin within the time compared, and the song's length. */
    private class Plan(val initialization: HttpUrl, val media: List<HttpUrl>, val lengthMs: Long?)

    /**
     * Follows the two ways of naming segments, SegmentTemplate and SegmentList, of one
     * unencrypted recording. Of several qualities the lossless one, as the player does,
     * then the best. Everything else is an error.
     */
    private fun planOf(manifest: String, address: HttpUrl?): Plan {
        // No manifest has one, and with one a small text can unfold without end.
        require("<!DOCTYPE" !in manifest) { "a document type" }
        val mpd = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(manifest))).documentElement
        require(mpd.name == "MPD" && mpd["type"] in listOf(null, "static")) { "not a finished recording" }
        require(mpd.everything().none { it.name == "ContentProtection" }) { "encrypted" }
        val period = mpd.all("Period").single()
        val (set, best) = period.all("AdaptationSet").flatMap { set -> set.all("Representation").map { set to it } }
            .filter { (set, of) -> (of["mimeType"] ?: set["mimeType"] ?: set["contentType"])?.startsWith("audio") == true }
            .maxWith(compareBy({ (set, of) -> codec(set, of) == "flac" }, { (_, of) -> of["bandwidth"]?.toLongOrNull() ?: 0L }))
        require(codec(set, best) != "alac") { "not unpacked here" }

        val levels = listOf(best, set, period)
        val base = (listOf(mpd) + levels.reversed()).mapNotNull { it.all("BaseURL").firstOrNull()?.textContent?.trim() }
            .fold(address) { from, to -> resolved(from, to) }
        // What a level does not say, the one around it does.
        val kind = levels.firstNotNullOf { level -> listOf("SegmentTemplate", "SegmentList").firstOrNull { level.all(it).isNotEmpty() } }
        val said = levels.flatMap { it.all(kind) }
        fun attribute(name: String) = said.firstNotNullOfOrNull { it[name] }
        fun child(name: String) = said.firstNotNullOfOrNull { it.all(name).firstOrNull() }

        val listed = said.firstNotNullOfOrNull { list -> list.all("SegmentURL").ifEmpty { null } }
        val timescale = attribute("timescale")?.toLong() ?: 1L
        require(timescale > 0) { "no time" }
        val statedSec = (period["duration"] ?: mpd["mediaPresentationDuration"])?.let(::seconds)
        val timeline = child("SegmentTimeline")
        val statedTicks = statedSec?.let { it * timescale }
        val times = if (timeline != null) timed(timeline, statedTicks?.toLong()) else evenly(attribute("duration")!!.toLong(), listed?.size, statedTicks)
        val lengthSec = if (timeline != null) (times.last().end - times.first().start).toDouble() / timescale else statedSec
        // A range of one file would be all of that file here, once a segment.
        fun whole(element: Element?, name: String) = element?.takeIf { it["range"] == null && it["mediaRange"] == null }?.get(name)

        val firstNumber = attribute("startNumber")?.toLong() ?: 1L
        fun filled(template: String, number: Long?, time: Long?) = VARIABLE.replace(template) { match ->
            val value = when (match.groupValues[1]) {
                "" -> return@replace "$"
                "RepresentationID" -> best["id"]
                "Bandwidth" -> best["bandwidth"]
                "Number" -> number?.toString()
                "Time" -> time?.toString()
                else -> null
            }
            requireNotNull(value) { "a name this does not know" }.padStart(match.groupValues[2].toIntOrNull() ?: 0, '0')
        }
        val heard = times.takeWhile { it.start - times.first().start < EnvelopeAlign.HEAD_SEC * timescale }
        val media = heard.indices.map { at ->
            if (listed != null) whole(listed.getOrNull(at), "media")!! else filled(attribute("media")!!, firstNumber + at, heard[at].start)
        }
        val initialization = child("Initialization")?.let { whole(it, "sourceURL")!! } ?: filled(attribute("initialization")!!, null, null)
        return Plan(resolved(base, initialization), media.map { resolved(base, it) }, lengthSec?.let { (it * 1_000).toLong() })
    }

    private fun codec(set: Element, of: Element): String? = (of["codecs"] ?: set["codecs"])?.substringBefore('.')?.trim()?.lowercase(Locale.ROOT)

    private class Span(val start: Long, val end: Long)

    /** Each segment a timeline states, `r` being how often one comes again: to the next one's start, or [end], where it is negative. */
    private fun timed(timeline: Element, end: Long?): List<Span> {
        val spans = mutableListOf<Span>()
        val stated = timeline.all("S")
        for ((at, one) in stated.withIndex()) {
            var start = one["t"]?.toLong() ?: spans.lastOrNull()?.end ?: 0L
            val length = one["d"]!!.toLong()
            val again = one["r"]?.toLong() ?: 0L
            require(length > 0) { "no time" }
            val count = if (again >= 0) again + 1 else ceil(((stated.getOrNull(at + 1)?.get("t")?.toLong() ?: end!!) - start) / length.toDouble()).toLong()
            require(count in 1..MAX_SEGMENTS - spans.size) { "too many segments" }
            for (n in 0 until count) spans += Span(start, start + length).also { start += length }
        }
        require(spans.isNotEmpty()) { "no segments" }
        return spans
    }

    /** Segments all [length] long: as many as are [listed], or as the song's [whole] length takes. */
    private fun evenly(length: Long, listed: Int?, whole: Double?): List<Span> {
        require(length > 0) { "no time" }
        val count = listed?.toLong() ?: ceil(whole!! / length - 0.001).toLong()
        require(count in 1..MAX_SEGMENTS) { "too many segments" }
        return List(count.toInt()) { Span(it * length, (it + 1) * length) }
    }

    private fun resolved(base: HttpUrl?, to: String): HttpUrl =
        requireNotNull(if (base == null) to.toHttpUrlOrNull() else base.resolve(to)) { "no address" }

    /** `PT3M50.461S`. */
    private fun seconds(stated: String): Double? = LENGTH.matchEntire(stated.trim())?.destructured?.let { (d, h, m, s) ->
        listOf(d to 86_400, h to 3_600, m to 60, s to 1).sumOf { (count, each) -> (count.toDoubleOrNull() ?: 0.0) * each }.takeIf { it > 0 }
    }

    private val LENGTH = Regex("""P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?""")
    private val VARIABLE = Regex("""\$(\w*)(?:%0(\d{1,2})d)?\$""")

    /** Without its prefix, if it is written with one. */
    private val Element.name: String get() = tagName.substringAfter(':')
    private operator fun Element.get(attribute: String): String? = if (hasAttribute(attribute)) getAttribute(attribute) else null
    private fun Element.children(): List<Element> = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun Element.all(name: String): List<Element> = children().filter { it.name == name }
    private fun Element.everything(): List<Element> = listOf(this) + children().flatMap { it.everything() }
}
