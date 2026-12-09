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
}
