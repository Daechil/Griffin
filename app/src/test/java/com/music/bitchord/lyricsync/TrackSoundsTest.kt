package com.music.bitchord.lyricsync

import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.playback.PlaybackFallback
import com.music.bitchord.playback.QualityUpgrade
import com.music.bitchord.playback.StreamContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every way a track's sound can change, by the addresses the service really gives its items. */
class TrackSoundsTest {

    private val song = "aaaaaaaaaaa"
    private val plain = "bitchord://watch?v=$song&n=Title&a=Singer"
    private val original = "$plain&direct_youtube=1&q=original"
    private val upgraded = QualityUpgrade.upgradedUri(plain)
    private val yt = "yt:$song"

    private fun stream(track: String?, config: String? = "one") = SourceStream("https://example.invalid/x", sourceConfigId = config, sourceTrackId = track)

    /** What the resolver says as it opens [uri]; no [from] is YouTube's own. */
    private fun TrackSounds.opens(uri: String, from: SourceStream?) = served(song, uri, TrackSounds.audioKeyOf(song, from))

    /** What the service says as it puts [uri] in place of the item playing. */
    private fun TrackSounds.puts(uri: String, forced: SourceStream? = null, chosen: SourceStream? = null, substitute: Boolean = false, held: Boolean = false) =
        installed(song, uri, TrackSounds.keyOfRendition(song, uri, forced, chosen, substitute) { held })

    @Test
    fun `a sound goes by its source and the source's own number for it`() {
        assertEquals("addon:one:42", TrackSounds.audioKeyOf(song, stream("42")))
        assertEquals("YouTube's own", yt, TrackSounds.audioKeyOf(song, null))
        assertNull("no number", TrackSounds.audioKeyOf(song, stream(null)))
        assertNull("no source", TrackSounds.audioKeyOf(song, stream("42", config = null)))
        assertNull("not a YouTube song", TrackSounds.audioKeyOf("source:one:42", null))
    }

    @Test
    fun `the first open says it, from a source or from YouTube`() {
        assertNull(TrackSounds().of(song))
        assertEquals(yt, TrackSounds().opens(plain, null).of(song))
        assertEquals("addon:one:42", TrackSounds().opens(plain, stream("42")).of(song))
        assertNull("another song", TrackSounds().opens(plain, null).of("bbbbbbbbbbb"))
    }

    @Test
    fun `a swap, the second one after it, and going back each change it`() {
        val started = TrackSounds().opens(plain, null)
        val lossy = started.puts(upgraded, forced = stream("lossy"))
        assertEquals("addon:one:lossy", lossy.of(song))
        val second = QualityUpgrade.upgradedUri(upgraded)
        val lossless = lossy.puts(second, forced = stream("7", config = "two"))
        assertEquals("addon:two:7", lossless.of(song))
        assertEquals("the listener's own way back", yt, lossless.puts(original).of(song))
        assertEquals("a swap that proved wrong", yt, started.puts(upgraded, forced = stream("42")).puts(plain, chosen = SourceStream("x")).of(song))
        assertEquals("back to a source", "addon:one:9", lossless.puts(plain, chosen = stream("9"), substitute = true).of(song))
        assertEquals("back to a cached YouTube copy", yt, lossless.puts(plain, held = true).of(song))
    }

    @Test
    fun `recovering onto YouTube is YouTube's sound, and a source's own song has none there`() {
        assertEquals(yt, TrackSounds().opens(plain, stream("42")).puts(original).of(song))
        val source = "bitchord://source?s=one&t=42"
        val key = TrackSounds.keyOfRendition("source:one:42", PlaybackFallback.directYouTubeSourceUri(source), null, null, false) { false }
        assertNull(key)
    }

    @Test
    fun `the cache is asked only about a YouTube song that is streamed`() {
        fun key(trackKey: String, uri: String, forced: SourceStream? = null) =
            TrackSounds.keyOfRendition(trackKey, uri, forced, chosen = null, substitute = false) { error("asked for $uri") }
        assertNull("a file", key(song, "file:///music/a.flac"))
        assertNull("a file of another app", key(song, "content://media/external/audio/1"))
        assertNull("a source's own song", key("source:one:42", "bitchord://source?s=one&t=42"))
        assertEquals("what is known without it still counts", "addon:one:42", key("source:one:42", "bitchord://source?s=one&t=42", stream("42")))
    }

    @Test
    fun `recovering onto whatever comes next is not known until it has come`() {
        val broken = TrackSounds().opens(plain, stream("42"))
        val waiting = broken.puts(plain)
        assertNull(waiting.of(song))
        assertEquals("addon:two:7", waiting.opens(plain, stream("7", config = "two")).of(song))
        assertEquals(yt, waiting.opens(plain, null).of(song))
        assertNull("a missing file, streamed instead", TrackSounds().puts(plain).of(song))
    }

    @Test
    fun `the same sound reopened as a manifest keeps its name`() {
        val dash = "application/dash+xml"
        val reopened = StreamContainer.markedForManifestReopen(plain, dash)
        assertEquals("addon:one:42", TrackSounds().opens(plain, stream("42")).puts(reopened).of(song))
        val swapped = TrackSounds().opens(plain, null).puts(upgraded, forced = stream("7"))
        assertEquals("addon:one:7", swapped.puts(StreamContainer.markedForManifestReopen(upgraded, dash), forced = stream("7")).of(song))
        assertEquals("addon:one:7", swapped.puts(StreamContainer.markedForManifestReopen(upgraded, dash)).of(song))
        assertNull("the marker alone keeps nothing for another rendition", swapped.puts(reopened).of(song))
    }

    @Test
    fun `a late open of the rendition left behind is never taken for the one playing`() {
        val swapped = TrackSounds().opens(plain, null).puts(upgraded, forced = stream("7"))
        val late = swapped.opens(plain, null)
        assertNull(late.of(song))
        assertEquals("addon:one:7", late.opens(upgraded, stream("7")).of(song))
    }

    @Test
    fun `a song left behind is forgotten, and only so many are kept`() {
        assertNull(TrackSounds().opens(plain, null).without(song).of(song))
        val many = (0 until 200).fold(TrackSounds()) { sounds, i -> sounds.served("song$i", plain, "addon:one:$i") }
        assertNull(many.of("song0"))
        assertEquals("addon:one:199", many.of("song199"))
    }

    /** What a source answers with has to say it, or its sound has no name at all. */
    @Test
    fun `every source hands its own number on with the stream`() {
        for (source in listOf("AddonSource", "ModuleSource", "LosslessSource")) {
            val answers = File("src/main/java/com/music/bitchord/data/sources/$source.kt").readText().split("SourceStream(").drop(1)
            assertTrue(source, answers.isNotEmpty() && answers.all { "sourceTrackId = trackId" in it.substringBefore("\n    }") })
        }
    }

    @Test
    fun `the service says it on every route, through one function each`() {
        val service = File("src/main/java/com/music/bitchord/playback/PlaybackService.kt").readLines()
        val resolver = service.dropWhile { "Resolver { dataSpec" !in it }.takeWhile { "this.streamResolver = streamResolver" !in it }
        assertTrue("found", resolver.size > 100)
        assertEquals("a source's own song, the way back, an upgrade, a choice made before, YouTube twice, the race", 7, resolver.count { "servedBy(" in it })
        assertTrue("nothing goes around it", resolver.none { "lastServedSource" in it })
        // An audition is not what plays, and Automix's own reads never are.
        assertTrue(resolver[resolver.indexOfFirst { "if (!proving)" in it } + 1].contains("servedBy("))
        // Every swap, way back and recovery ends here, and the sound is named before anything opens.
        assertEquals(1, service.count { "replaceCurrentRendition(" in it })
        val swap = service.dropWhile { "private fun applyRendition(" !in it }.takeWhile { "return changed" !in it }
        assertTrue(swap.indexOfFirst { "LyricsSync.renditionChanged(" in it } in 1 until swap.indexOfFirst { "prepareHere(" in it })
        // Every start ends here too, with the item: its address tells the song anew from the song on repeat.
        val start = service.dropWhile { "private fun loadLyricsForCurrentTrack(" !in it }.takeWhile { "serviceLyricsJob = " !in it }
        assertEquals(1, start.count { "LyricsSync::trackStarted" in it })
        assertEquals("only where nothing plays", service.count { "LyricsSync.trackChanged(" in it }, service.count { "LyricsSync.trackChanged(null)" in it })
    }
}
