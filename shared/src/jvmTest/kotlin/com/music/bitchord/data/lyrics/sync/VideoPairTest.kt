package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsRepository.Result
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoPairTest {

    /** What YouTube's `next` says of the video "mv": its song "atv", 3:20 long, and the stretches they share, from the video's side. */
    private fun paired(vararg videoToSong: Triple<Long, Long, Long>, type: String = "MUSIC_VIDEO_TYPE_ATV"): JsonElement {
        fun row(id: String, title: String, kind: String, length: String) = """{"playlistPanelVideoRenderer":{"videoId":"$id",
            "title":{"runs":[{"text":"$title"}]},"longBylineText":{"runs":[{"text":"Singer"}]},"lengthText":{"runs":[{"text":"$length"}]},
            "navigationEndpoint":{"watchEndpoint":{"videoId":"$id","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"$kind"}}}}}}"""
        val segments = videoToSong.joinToString(",") { (from, to, length) ->
            """{"primaryVideoStartTimeMilliseconds":"$from","counterpartVideoStartTimeMilliseconds":"$to","durationMilliseconds":"$length"}"""
        }
        val map = if (videoToSong.isEmpty()) "" else ""","segmentMap":{"segment":[$segments]}"""
        return Json.parseToJsonElement(
            """{"contents":[{"playlistPanelVideoWrapperRenderer":{"primaryRenderer":${row("mv", "Song (Official Video)", "MUSIC_VIDEO_TYPE_OMV", "3:40")},
            "counterpart":[{"counterpartRenderer":${row("atv", "Song", type, "3:20")}$map}]}}]}""",
        )
    }

    private val unpaired = Json.parseToJsonElement("""{"contents":[]}""")

    /** 12 s of talk, then the whole song. */
    private val talkFirst = paired(Triple(12_000L, 0L, 200_000L))

    private val ofSong = Result(LyricsSource.LRC_RED, listOf(LyricLine(10_000L, "one"), LyricLine(180_000L, "last")))
    private val ofVideo = Result(LyricsSource.LRCLIB, listOf(LyricLine(1_000L, "as before")))

    private val requests = CopyOnWriteArrayList<String>()
    private val asked = CopyOnWriteArrayList<VideoPairLookup.Ask>()

    private fun pairing(
        next: JsonElement = talkFirst,
        signedIn: Boolean = true,
        lookup: suspend (VideoPairLookup.Ask) -> Result? = { if (it.videoId == "atv") ofSong else ofVideo },
    ) = VideoPairLookup({ signedIn }, { requests += it; next }, { asked += it; lookup(it) })

    private fun video(id: String = "mv") = Song(id, "Song (Official Video)", "Singer", null, isVideo = true)

    private suspend fun VideoPairLookup.find(
        id: String = "mv",
        sources: Set<LyricsSource> = LyricsSource.entries.toSet(),
        order: List<LyricsSource> = LyricsSource.entries,
        videoMs: Long = 220_000L,
        syllables: Boolean = false,
        onResult: ((LyricsSource, Result?) -> Unit)? = null,
    ) = lyrics(id, "Song (Official Video)", "Singer", videoMs, null, sources, order, syllables, onSourceResult = onResult)

    private fun starts(result: Result?) = result?.lines?.filterNot { it.isGap }?.map { it.timeMs }

    // ---- When it acts --------------------------------------------------------------

    @Test
    fun `a video with a pair and a map that differs gets the song's words on its own time`() = runBlocking {
        val pair = pairing().apply { playing(video()) { false } }
        assertEquals(listOf(22_000L, 192_000L), starts(pair.find()))
        val ask = asked.single()
        assertEquals(listOf("atv", "Song", "Singer", 200_000L), listOf(ask.videoId, ask.title, ask.artist, ask.durationMs))
        // Asked by the song's id they would answer on the song's time, so those that go by id are left out.
        assertTrue(LyricsSource.YOUTUBE_MUSIC !in ask.sources && LyricsSource.YOUTUBE_TRANSCRIPT !in ask.sources)
    }

    private fun asBefore(pair: VideoPairLookup, requested: Int, videoMs: Long = 220_000L) = runBlocking {
        assertEquals(ofVideo, pair.find(videoMs = videoMs))
        assertEquals("mv", asked.last().videoId)
        assertEquals(LyricsSource.entries.toSet(), asked.last().sources)
        assertEquals(requested, requests.size)
    }

    @Test
    fun `signed out, nothing is asked and nothing changes`() =
        asBefore(pairing(signedIn = false).apply { playing(video()) { false } }, requested = 0)

    @Test
    fun `a video without a pair is looked up as before`() =
        asBefore(pairing(next = unpaired).apply { playing(video()) { false } }, requested = 1)

    @Test
    fun `a pair without a map is looked up as before`() =
        asBefore(pairing(next = paired()).apply { playing(video()) { false } }, requested = 1)

    @Test
    fun `a video that plays the song from start to end is looked up as before`() =
        asBefore(pairing(next = paired(Triple(0L, 0L, 200_000L))).apply { playing(video()) { false } }, requested = 1, videoMs = 201_000L)

    @Test
    fun `a track that is no video costs no request, an official song's row and a converted one included`() {
        asBefore(pairing().apply { playing(video().copy(isVideo = false)) { false } }, requested = 0)
        // What the player menu's switch and the music-only setting leave behind.
        asBefore(pairing().apply { playing(video().copy(isVideo = false, isVideoOrigin = true)) { false } }, requested = 0)
    }

    @Test
    fun `a track the service has not named is looked up as before`() = asBefore(pairing(), requested = 0)

    @Test
    fun `the service may name the track a moment after the screen asks`() = runBlocking {
        val pair = pairing().apply { playing(video("earlier")) { false } }
        val found = async { pair.find() }
        delay(50)
        pair.playing(video()) { false }
        assertEquals(listOf(22_000L, 192_000L), starts(found.await()))
    }

    // ---- The same from start to end ----------------------------------------------------

    private fun unchanged(songMs: Long, videoMs: Long, vararg segments: Triple<Long, Long, Long>) = VideoPairLookup.isUnchanged(
        com.music.bitchord.data.model.VersionTimeMap(segments.map { (from, to, length) -> com.music.bitchord.data.model.VersionTimeMap.Segment(from, to, length) }),
        songMs, videoMs,
    )

    @Test
    fun `held to the longer of the two, so a long outro and a cut ending are both differences`() {
        val whole = Triple(0L, 0L, 200_000L)
        assertTrue(unchanged(200_000L, 200_000L, whole))
        assertTrue(unchanged(200_000L, 203_999L, whole))
        assertFalse(unchanged(200_000L, 204_000L, whole))
        assertFalse(unchanged(200_000L, 230_000L, whole))
        // The video stops at 170 s of a 200 s song.
        assertFalse(unchanged(200_000L, 170_000L, Triple(0L, 0L, 170_000L)))
        assertFalse(unchanged(200_000L, 200_000L, Triple(12_000L, 0L, 188_000L)))
        // A hole in the middle, both sides in step.
        assertFalse(unchanged(200_000L, 200_000L, Triple(0L, 0L, 50_000L), Triple(60_000L, 60_000L, 140_000L)))
    }

    @Test
    fun `a video with only a long outro of its own still finds the song's words`() = runBlocking {
        val pair = pairing(next = paired(Triple(0L, 0L, 200_000L))).apply { playing(video()) { false } }
        assertEquals(listOf(10_000L, 180_000L), starts(pair.find(videoMs = 230_000L)))
        assertEquals("atv", asked.single().videoId)
    }

    // ---- The sound ------------------------------------------------------------------------

    @Test
    fun `another source's copy of the song is on the song's time, so nothing is moved or asked`() =
        asBefore(pairing().apply { playing(video()) { true } }, requested = 0)

    @Test
    fun `nor is anything moved when that copy takes over while the words are being found`() {
        var songAudio = false
        val pair = pairing(lookup = { if (it.videoId == "atv") ofSong.also { songAudio = true } else ofVideo })
        pair.playing(video()) { songAudio }
        asBefore(pair, requested = 1)
    }

    // ---- What is not moved --------------------------------------------------------------------

    @Test
    fun `a source picked by hand that goes by the video's id is asked as before, with no pairing`() = runBlocking {
        val pair = pairing().apply { playing(video()) { false } }
        for (source in listOf(LyricsSource.YOUTUBE_MUSIC, LyricsSource.YOUTUBE_TRANSCRIPT)) {
            assertEquals(ofVideo, pair.find(sources = setOf(source)))
            assertEquals("mv" to setOf(source), asked.last().let { it.videoId to it.sources })
        }
        assertEquals(0, requests.size)
    }

    @Test
    fun `any other source picked by hand is moved`() = runBlocking {
        val pair = pairing().apply { playing(video()) { false } }
        assertEquals(listOf(22_000L, 192_000L), starts(pair.find(sources = setOf(LyricsSource.LRC_RED))))
        assertEquals(setOf(LyricsSource.LRC_RED), asked.single().sources)
    }

    @Test
    fun `doubtful words of the song are not moved`() =
        asBefore(pairing(lookup = { if (it.videoId == "atv") ofSong.copy(timingSuspect = true) else ofVideo }).apply { playing(video()) { false } }, requested = 1)

    @Test
    fun `nor are plain ones, or none at all`() {
        val plain = Result(LyricsSource.GENIUS, listOf(LyricLine(0L, "plain")))
        asBefore(pairing(lookup = { if (it.videoId == "atv") plain else ofVideo }).apply { playing(video()) { false } }, requested = 1)
        requests.clear()
        asBefore(pairing(lookup = { if (it.videoId == "atv") null else ofVideo }).apply { playing(video()) { false } }, requested = 1)
    }

    @Test
    fun `the move is called off when the last line would start after the video ends`() = runBlocking {
        val pair = pairing().apply { playing(video()) { false } }
        assertEquals(listOf(22_000L, 192_000L), starts(pair.find(videoMs = 192_000L)))
        assertEquals(ofVideo, pair.find(videoMs = 191_999L))
    }

    // ---- The listener's own order ------------------------------------------------------------------

    @Test
    fun `timed words by the video's id stay first where the listener put them first`() = runBlocking {
        val captions = Result(LyricsSource.YOUTUBE_TRANSCRIPT, listOf(LyricLine(23_000L, "caption")))
        val order = listOf(LyricsSource.YOUTUBE_TRANSCRIPT) + LyricsSource.entries
        val pair = pairing(lookup = { if (it.videoId == "atv") ofSong else captions }).apply { playing(video()) { false } }
        assertEquals(captions, pair.find(order = order))
        assertEquals(setOf(LyricsSource.YOUTUBE_TRANSCRIPT), asked.last().sources)
        // Below the source that answered, they are not even asked.
        asked.clear()
        assertEquals(LyricsSource.LRC_RED, pair.find()?.source)
        assertEquals(1, asked.size)
    }

    @Test
    fun `word timing asked for first is not given up for them, and their miss changes nothing`() = runBlocking {
        val worded = ofSong.copy(lines = listOf(LyricLine(10_000L, "one", listOf(LyricWord(10_000L, 11_000L, "one")))))
        val order = listOf(LyricsSource.YOUTUBE_TRANSCRIPT) + LyricsSource.entries
        val pair = pairing(lookup = { if (it.videoId == "atv") worded else null }).apply { playing(video()) { false } }
        assertEquals(22_000L, pair.find(order = order, syllables = true)?.lines?.last()?.words?.single()?.startMs)
        assertEquals(1, asked.size)
        assertEquals(LyricsSource.LRC_RED, pair.find(order = order)?.source)
    }

    @Test
    fun `the provider list is told of moved words, and of a doubt where they could not be`() = runBlocking {
        val late = Result(LyricsSource.KUGOU, listOf(LyricLine(10_000L, "one"), LyricLine(199_000L, "last")))
        val plain = Result(LyricsSource.GENIUS, listOf(LyricLine(0L, "plain")))
        val pair = pairing(lookup = {
            for (result in listOf(ofSong, late, plain)) it.onSourceResult?.invoke(result.source, result)
            it.onSourceResult?.invoke(LyricsSource.UNISON, null)
            ofSong
        }).apply { playing(video()) { false } }
        val told = mutableMapOf<LyricsSource, Result?>()
        pair.find(videoMs = 205_000L) { source, result -> told[source] = result }
        assertEquals(listOf(22_000L, 192_000L), starts(told[LyricsSource.LRC_RED]))
        assertEquals(late.copy(timingSuspect = true), told[LyricsSource.KUGOU])
        assertEquals(plain, told[LyricsSource.GENIUS])
        assertTrue(LyricsSource.UNISON in told)
        assertNull(told[LyricsSource.UNISON])
    }

    // ---- One request ------------------------------------------------------------------------------------

    @Test
    fun `the screen and the service asking together make one request, and later lookups none`() = runBlocking {
        val pair = VideoPairLookup({ true }, { requests += it; delay(50); talkFirst }, { ofSong }).apply { playing(video()) { false } }
        val found = listOf(async { pair.find() }, async { pair.find() }).awaitAll()
        assertEquals(found[0], found[1])
        pair.find()
        assertEquals(listOf("mv"), requests)
    }

    @Test
    fun `a video paired with nothing is not asked about again`() = runBlocking {
        val pair = pairing(next = unpaired).apply { playing(video()) { false } }
        repeat(3) { pair.find() }
        assertEquals(1, requests.size)
    }

    @Test
    fun `a request that failed is made again next time, and the lookup goes on without it`() = runBlocking {
        val pair = VideoPairLookup({ true }, { requests += it; if (requests.size == 1) throw IOException("offline") else talkFirst }, { if (it.videoId == "atv") ofSong else ofVideo })
        pair.playing(video()) { false }
        assertEquals(ofVideo, pair.find())
        assertEquals(listOf(22_000L, 192_000L), starts(pair.find()))
        assertEquals(2, requests.size)
    }

    @Test
    fun `nor does a request that failed after the wait for it was over stand in the next one's way`() = runBlocking {
        val failed = CompletableDeferred<Unit>()
        val pair = VideoPairLookup(
            { true },
            { requests += it; if (requests.size == 1) try { delay(100); throw IOException("offline") } finally { failed.complete(Unit) } else talkFirst },
            { if (it.videoId == "atv") ofSong else ofVideo },
            pairTimeoutMs = 20L,
        )
        pair.playing(video()) { false }
        assertEquals(ofVideo, pair.find())
        failed.await()
        delay(100)
        assertEquals(listOf(22_000L, 192_000L), starts(pair.find()))
        assertEquals(2, requests.size)
    }

    // ---- The provider list, when the song's words are not used --------------------------------------------

    @Test
    fun `the provider list hears nothing of a first lookup that came to nothing`() = runBlocking {
        val late = Result(LyricsSource.KUGOU, listOf(LyricLine(10_000L, "one"), LyricLine(300_000L, "last")), timingSuspect = true)
        val pair = pairing(lookup = {
            if (it.videoId == "atv") {
                for (source in listOf(LyricsSource.KUGOU, LyricsSource.LRCLIB)) it.onSourceStarted?.invoke(source)
                it.onSourceResult?.invoke(LyricsSource.KUGOU, late)
                it.onSourceCancelled?.invoke(LyricsSource.LRCLIB)
                late
            } else {
                it.onSourceStarted?.invoke(LyricsSource.LRCLIB)
                it.onSourceResult?.invoke(LyricsSource.LRCLIB, ofVideo)
                ofVideo
            }
        }).apply { playing(video()) { false } }
        val told = mutableListOf<String>()
        val found = pair.lyrics(
            "mv", "Song (Official Video)", "Singer", 220_000L, null, LyricsSource.entries.toSet(), LyricsSource.entries, false,
            onSourceStarted = { told += "started $it" }, onSourceResult = { source, _ -> told += "result $source" }, onSourceCancelled = { told += "cancelled $it" },
        )
        assertEquals(ofVideo, found)
        // KuGou was only asked the first time, so its row goes back to "not fetched" and does not keep an answer nobody uses.
        assertEquals(listOf("started KUGOU", "started LRCLIB", "started LRCLIB", "result LRCLIB", "cancelled KUGOU"), told)
    }

    // ---- The other surfaces -------------------------------------------------------------------------------

    /** [talkFirst] for a video of another id: what is shared is shared by id, with every other test here. */
    private fun talkFirstIn(id: String) = Json.parseToJsonElement(talkFirst.toString().replace("\"mv\"", "\"$id\""))

    @Test
    fun `the lock screen and a paired computer are handed the moved words by the video's id`() = runBlocking {
        val id = "mv-shared-${System.nanoTime()}"
        val answer = CompletableDeferred<Unit>()
        val pair = pairing(next = talkFirstIn(id), lookup = { answer.await(); if (it.videoId == "atv") ofSong else ofVideo }).apply { playing(video(id)) { false } }
        val finding = async { pair.find(id) }
        delay(50)
        // Joined while the lookup is still running, as well as after.
        val joined = LyricsRepository.recent(id)
        answer.complete(Unit)
        assertEquals(listOf(22_000L, 192_000L), starts(finding.await()))
        assertEquals(finding.await(), joined?.await())
        assertEquals(finding.await(), LyricsRepository.recent(id)?.await())
    }

    @Test
    fun `a source picked by hand is not handed to them, and a lookup that was given up leaves nothing`() = runBlocking {
        val id = "mv-picked-${System.nanoTime()}"
        val pair = pairing(next = talkFirstIn(id)).apply { playing(video(id)) { false } }
        pair.find(id, sources = setOf(LyricsSource.LRC_RED))
        assertNull(LyricsRepository.recent(id))
        val stuck = pairing(next = talkFirstIn(id), lookup = { delay(60_000L); null }).apply { playing(video(id)) { false } }
        val finding = async { stuck.find(id) }
        delay(50)
        val joined = LyricsRepository.recent(id)
        finding.cancel()
        finding.join()
        assertTrue(joined!!.isCancelled)
        assertNull(LyricsRepository.recent(id))
    }

    @Test
    fun `once the service has nothing playing, no video is taken for the one that was`() {
        val pair = pairing().apply { playing(video()) { false } }
        pair.stopped()
        asBefore(pair, requested = 0)
    }
}
