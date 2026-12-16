package com.music.bitchord

import com.music.bitchord.data.lyrics.OriginalNames
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.LosslessSource
import com.music.bitchord.data.sources.MusicSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.sources.lossless.LosslessProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** A catalogue that files a Korean song under its English name only. */
class SourceResolverFallbackTest {

    private val original = SourceResolver.otherNames
    private var namesAsked = 0
    private var claudeAllowed: Boolean? = null

    @Before
    fun stubNames() {
        SourceResolver.otherNames = { _, allowClaude, onCandidate ->
            namesAsked++
            claudeAllowed = allowClaude
            onCandidate(OriginalNames.Name("Through the Night", "IU"))
        }
    }

    @After
    fun restore() {
        SourceResolver.otherNames = original
    }

    private class Catalogue(
        private val row: Song,
        private val broken: Boolean = false,
        private val streams: Boolean = true,
    ) : MusicSource {
        var searches = 0
            private set
        override val displayName = "Catalogue"
        override val configId = displayName
        override val kind = SourceKind.TIDAL

        override suspend fun health() = SourceHealth.Ok()

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> {
            searches++
            if (broken) error("server down")
            return listOf(row)
        }

        override suspend fun stream(trackId: String, request: StreamRequest) =
            SourceStream(url = "https://catalogue/$trackId", format = StreamFormat(codec = "flac"))
                .takeIf { streams }
    }

    private val target = TrackMatcher.Target("밤편지", "아이유(IU)", durationSec = 253)

    private fun row(artist: String, length: String) =
        Song(videoId = "1", title = "Through the Night", artist = artist, thumbnailUrl = null, durationText = length)

    @Test
    fun rejectsMrAndMissingCreditsOnFirstPass() {
        val asked = TrackMatcher.Target("썸 탈꺼야", "BOL4", 181)
        val mr = row("MR 팩토리", "3:02").copy(title = "썸 탈꺼야 (MR)")
        assertNull(ask(Catalogue(mr), strict = false, asked = asked))
        assertNull(ask(Catalogue(mr.copy(title = asked.title, artist = "")), strict = false, asked = asked))
        val film = TrackMatcher.Target("Jhak Maar Ke", "Pritam", 233, "Desi Boyz")
        val singer = row("Neeraj Shridhar", "3:53").copy(title = film.title, albumName = film.album)
        assertNull(ask(Catalogue(singer), strict = false, asked = film))
    }

    @Test
    fun unnamedRequestNeverSearchesExternalSources() {
        val original = row("Eve", "3:58").copy(title = "Dramaturgy")
        val catalogue = Catalogue(original)
        for (artist in listOf("", "Unknown", " Unknown Artist ", "UNKNOWN ARTIST(S)")) {
            val request = TrackMatcher.Target("Dramaturgy", artist, 238)
            assertNull(ask(catalogue, asked = request))
            assertNull(ask(catalogue, strict = false, asked = request))
            assertEquals(0, catalogue.searches)
            assertEquals(0, namesAsked)
        }
        val known = TrackMatcher.targetOf(original)
        assertNull(ask(Catalogue(original.copy(artist = "")), asked = known))
        assertNull(ask(Catalogue(original.copy(artist = "Unknown Artist")), asked = known))
    }

    private fun ask(
        source: MusicSource,
        strict: Boolean = true,
        asked: TrackMatcher.Target = target,
        allowClaude: Boolean = true,
    ): SourceStream? = runBlocking {
        SourceResolver.bestAcross(
            listOf(source),
            asked,
            StreamRequest.Lossless,
            strictLength = strict,
            requireSharedArtist = strict,
            allowClaude = allowClaude,
        )?.second
    }

    @Test
    fun `a live-playback lookup tells the name walk to leave Claude out`() {
        assertNotNull(ask(Catalogue(row("IU", "4:13")), allowClaude = false))
        assertEquals(false, claudeAllowed)
        assertNotNull(ask(Catalogue(row("IU", "4:13"))))
        assertEquals(true, claudeAllowed)
    }

    @Test
    fun `without a length the renamed row has to share the artist`() {
        val untimed = target.copy(durationSec = null)
        assertNull(ask(Catalogue(row("", "4:13")), strict = false, asked = untimed))
        assertNotNull(ask(Catalogue(row("IU", "4:13")), strict = false, asked = untimed))
    }

    @Test
    fun `an unverified Tidal is not asked under another name`() {
        LosslessProvider.Tidal.session.forget()
        assertNull(ask(LosslessSource(SourceConfig(kind = SourceKind.TIDAL))))
        assertEquals(0, namesAsked)
    }

    @Test
    fun `a miss under the Korean name is retried under the English one`() {
        assertNotNull(ask(Catalogue(row("IU", "4:13"))))
        assertEquals(1, namesAsked)
    }

    @Test
    fun `the retry keeps the length and artist bars`() {
        assertNull(ask(Catalogue(row("IU", "4:30"))))
        assertNull(ask(Catalogue(row("Somebody", "4:13"))))
    }

    /** The shape of [SourceResolver.substituteForYouTube]'s search, which asks for no length check. */
    @Test
    fun `a retry is length-checked even when the first search was not`() {
        assertNotNull(ask(Catalogue(row("IU", "4:15")), strict = false))
        assertNull(ask(Catalogue(row("IU", "4:20")), strict = false))
    }

    @Test
    fun `a recording found but not streamable is not asked under another name`() {
        val korean = row("IU", "4:13").copy(title = "밤편지")
        assertNull(ask(Catalogue(korean, streams = false)))
        assertEquals(0, namesAsked)
    }

    @Test
    fun `the playback URI carries the video id`() {
        val params = mapOf("n" to "밤편지", "v" to "dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", SourceResolver.targetFromParams(params::get).videoId)
        assertNull(SourceResolver.targetFromParams(mapOf("v" to " ")::get).videoId)
    }

    @Test
    fun `a source that threw is not asked under another name`() {
        assertNull(ask(Catalogue(row("IU", "4:13"), broken = true)))
        assertEquals(0, namesAsked)
    }

    @Test
    fun `hangul artist skips unrelated same-length row on first pass and retries with english name`() = runBlocking {
        SourceResolver.otherNames = { _, _, onCandidate ->
            namesAsked++
            onCandidate(OriginalNames.Name("ROBOT", "Lee Young Ji"))
        }
        val catalogue = object : MusicSource {
            override val displayName = "Tidal"
            override val configId = "tidal"
            override val kind = SourceKind.TIDAL
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
                target: TrackMatcher.Target?,
            ): List<Song> = when (query.lowercase()) {
                "robot" -> listOf(Song("wrong-1", "Robot", "Trip Lee", null, durationText = "3:30"))
                "robot lee young ji" -> listOf(Song("right-1", "ROBOT", "Lee Young Ji", null, durationText = "3:30"))
                else -> emptyList()
            }

            override suspend fun stream(trackId: String, request: StreamRequest) =
                SourceStream(url = "https://tidal/$trackId", format = StreamFormat(codec = "flac"))
        }

        val robotTarget = TrackMatcher.Target("ROBOT", "이영지", durationSec = 210)
        val picked = SourceResolver.bestAcross(
            listOf(catalogue),
            robotTarget,
            StreamRequest.Lossless,
            strictLength = false,
            requireSharedArtist = false,
            allowClaude = false,
        )?.second

        assertEquals("https://tidal/right-1", picked?.url)
        assertEquals(1, namesAsked)
    }

    @Test
    fun `unspaced romanised english name matches spaced catalogue artist`() = runBlocking {
        SourceResolver.otherNames = { _, _, onCandidate ->
            namesAsked++
            onCandidate(OriginalNames.Name("ROBOT", "LEE YOUNGJI"))
        }
        val catalogue = object : MusicSource {
            override val displayName = "Tidal"
            override val configId = "tidal"
            override val kind = SourceKind.TIDAL
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
                target: TrackMatcher.Target?,
            ): List<Song> = when (query.lowercase()) {
                "robot" -> listOf(Song("wrong-1", "Robot", "Space 92", null, durationText = "3:30"))
                "robot lee youngji" -> listOf(
                    Song("wrong-2", "Robot", "Trip Lee", null, durationText = "3:30"),
                    Song("right-2", "ROBOT", "Lee Young Ji", null, durationText = "3:30"),
                )
                else -> emptyList()
            }

            override suspend fun stream(trackId: String, request: StreamRequest) =
                SourceStream(url = "https://tidal/$trackId", format = StreamFormat(codec = "flac"))
        }

        val robotTarget = TrackMatcher.Target("ROBOT", "이영지", durationSec = 210)
        val picked = SourceResolver.bestAcross(
            listOf(catalogue),
            robotTarget,
            StreamRequest.Lossless,
            strictLength = false,
            requireSharedArtist = false,
            allowClaude = false,
        )?.second

        assertEquals("https://tidal/right-2", picked?.url)
    }

    @Test
    fun `unrelated exact-length track never wins retry when catalogue lacks artist`() = runBlocking {
        SourceResolver.otherNames = { _, _, onCandidate ->
            namesAsked++
            onCandidate(OriginalNames.Name("ROBOT", "Lee Young Ji"))
        }
        val wrongCatalogue = object : MusicSource {
            override val displayName = "Qobuz"
            override val configId = "qobuz"
            override val kind = SourceKind.QOBUZ
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
                target: TrackMatcher.Target?,
            ): List<Song> = when (query.lowercase()) {
                "robot" -> listOf(Song("wrong-1", "Robot", "Unrelated Artist", null, durationText = "3:30"))
                else -> emptyList()
            }

            override suspend fun stream(trackId: String, request: StreamRequest) =
                SourceStream(url = "https://qobuz/$trackId", format = StreamFormat(codec = "flac"))
        }

        val robotTarget = TrackMatcher.Target("ROBOT", "이영지", durationSec = 210)
        val picked = SourceResolver.bestAcross(
            listOf(wrongCatalogue),
            robotTarget,
            StreamRequest.Lossless,
            strictLength = false,
            requireSharedArtist = false,
            allowClaude = false,
        )

        assertNull(picked)
    }
}
