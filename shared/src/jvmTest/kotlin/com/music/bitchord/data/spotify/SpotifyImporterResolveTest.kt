package com.music.bitchord.data.spotify

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.SpotifyMatchReport.Stop
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** KO: a public playlist link's songs looked up: failed searches are not missing songs. */
class SpotifyImporterResolveTest {

    private fun track(n: Int) = SpotifyImportTrack("Title$n", "Artist$n")
    private fun song(track: SpotifyImportTrack) =
        Song(videoId = "v${track.title}", title = track.title, artist = track.artist, thumbnailUrl = null)
    private fun query(track: SpotifyImportTrack) = "${track.title} ${track.artist}"
    private val blocked = IllegalStateException("Client request invalid: 403 Forbidden. Text: \"<html><title>Sorry...</title></html>\"")

    /** Time that only moves when the importer waits, so the spacing is exact. */
    private class FakeTime {
        var nowMs = 0L
        val clock = { nowMs * 1_000_000 }
        val wait: suspend (Long) -> Unit = { ms -> nowMs += ms; yield() }
    }

    private suspend fun resolve(
        tracks: List<SpotifyImportTrack>,
        previous: SpotifyMatchReport? = null,
        time: FakeTime = FakeTime(),
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        search: suspend (String) -> List<Song>,
    ) = SpotifyImporter.resolveToSongs(
        tracks, previous = previous, search = search, isSignedIn = { false },
        nanoTime = time.clock, pause = time.wait, onProgress = onProgress,
    )

    @Test
    fun `a 403 on the third of five leaves two found and three unsettled`() = runBlocking {
        val tracks = (1..5).map(::track)
        val searched = mutableListOf<String>()
        val report = resolve(tracks) { q ->
            searched += q
            if (q == query(tracks[2])) throw blocked
            tracks.filter { query(it) == q }.map(::song)
        }
        assertEquals(tracks.take(2).map(::song), report.found)
        assertEquals(emptyList(), report.notFound)
        assertEquals(tracks.drop(2), report.unsettled)
        assertEquals(Stop.BLOCKED, report.stop)
        // No search goes out after the first refusal.
        assertEquals(tracks.take(3).map(::query), searched)
    }

    @Test
    fun `a 429 stops the searches too`() = runBlocking {
        val tracks = (1..4).map(::track)
        var searches = 0
        val report = resolve(tracks) { searches++; throw IllegalStateException("HTTP 429 Too Many Requests") }
        assertEquals(1, searches)
        assertEquals(tracks, report.unsettled)
        assertEquals(Stop.BLOCKED, report.stop)
    }

    @Test
    fun `the status is read from the client's own exception`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(403).body("<html><title>Sorry...</title></html>").build())
            HttpClient(OkHttp) { expectSuccess = true }.use { client ->
                val url = server.url("/youtubei/v1/search").toString()
                val report = resolve(listOf(track(1))) { client.get(url); emptyList() }
                assertEquals(Stop.BLOCKED, report.stop)
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun `an empty answer is not found and a dropped connection is unsettled`() = runBlocking {
        val tracks = (1..3).map(::track)
        val report = resolve(tracks) { q ->
            when (q) {
                query(tracks[0]) -> emptyList()
                query(tracks[1]) -> throw IOException("Unable to resolve host")
                else -> listOf(song(tracks[2]))
            }
        }
        assertEquals(listOf(tracks[0]), report.notFound)
        assertEquals(listOf(tracks[1]), report.unsettled)
        // One dropped search does not end the import.
        assertEquals(listOf(song(tracks[2])), report.found)
        assertEquals(Stop.OFFLINE, report.stop)
    }

    @Test
    fun `a connection that stays down stops the searches`() = runBlocking {
        val tracks = (1..20).map(::track)
        var searches = 0
        val report = resolve(tracks) { searches++; throw IOException("Unable to resolve host") }
        assertTrue(searches <= 4, "$searches searches with no connection")
        assertEquals(20, report.unsettled.size)
        assertEquals(Stop.OFFLINE, report.stop)
    }

    @Test
    fun `any other failed search is unsettled as well`() = runBlocking {
        val report = resolve(listOf(track(1))) { error("HTTP 500") }
        assertEquals(listOf(track(1)), report.unsettled)
        assertEquals(emptyList(), report.notFound)
        assertEquals(Stop.OTHER, report.stop)
    }

    @Test
    fun `resuming searches only the unsettled and keeps the playlist's order`() = runBlocking {
        val tracks = (1..5).map(::track)
        val first = resolve(tracks) { q ->
            when (q) {
                query(tracks[0]) -> emptyList()
                query(tracks[2]) -> throw blocked
                else -> tracks.filter { query(it) == q }.map(::song)
            }
        }
        assertEquals(tracks.drop(2), first.unsettled)

        val searched = mutableListOf<String>()
        val progress = mutableListOf<Pair<Int, Int>>()
        val second = resolve(tracks, previous = first, onProgress = { done, total -> progress += done to total }) { q ->
            searched += q
            tracks.filter { query(it) == q }.map(::song)
        }
        assertEquals(tracks.drop(2).map(::query), searched)
        assertEquals(tracks.drop(1).map(::song), second.found)
        assertEquals(listOf(tracks[0]), second.notFound)
        assertEquals(emptyList(), second.unsettled)
        assertEquals(Stop.NONE, second.stop)
        // Counted on from where it stopped.
        assertEquals(listOf(2 to 5, 3 to 5, 4 to 5, 5 to 5), progress)
    }

    @Test
    fun `progress is told before the first search answers`() = runBlocking {
        val tracks = (1..3).map(::track)
        val first = resolve(tracks) { q -> if (q == query(tracks[1])) throw blocked else listOf(song(tracks[0])) }
        val progress = mutableListOf<Pair<Int, Int>>()
        var atFirstSearch: List<Pair<Int, Int>>? = null
        // Turned away again at once: the listener still sees that it was tried.
        resolve(tracks, previous = first, onProgress = { done, total -> progress += done to total }) {
            if (atFirstSearch == null) atFirstSearch = progress.toList()
            throw blocked
        }
        assertEquals(listOf(1 to 3), atFirstSearch)
        assertEquals(listOf(1 to 3), progress)
    }

    @Test
    fun `progress never goes back with two searches at once`() = runBlocking {
        val tracks = (1..8).map(::track)
        val told = CopyOnWriteArrayList<Int>()
        withContext(Dispatchers.Default) {
            resolve(tracks, onProgress = { done, _ ->
                // An odd count dawdles, so a later one would get in first if it could.
                if (done % 2 == 1) Thread.sleep(150)
                told += done
            }) { emptyList() }
        }
        assertEquals((0..8).toList(), told.toList())
    }

    @Test
    fun `a track listed twice is there twice after resuming`() = runBlocking {
        val (a, b, c) = (1..3).map(::track)
        val tracks = listOf(a, b, a, c, b)
        var refuse = true
        val search: suspend (String) -> List<Song> = { q ->
            if (refuse && q == query(b)) throw blocked
            tracks.distinct().filter { query(it) == q }.map(::song)
        }
        val first = resolve(tracks, search = search)
        assertEquals(listOf(song(a)), first.found)
        assertEquals(listOf(b, a, c, b), first.unsettled)
        refuse = false
        assertEquals(tracks.map(::song), resolve(tracks, previous = first, search = search).found)
    }

    @Test
    fun `searches start half a second apart`() = runBlocking {
        val tracks = (1..6).map(::track)
        val time = FakeTime()
        val starts = mutableListOf<Long>()
        resolve(tracks, time = time) { starts += time.nowMs; emptyList() }
        assertEquals(6, starts.size)
        assertTrue(starts.zipWithNext().all { (a, b) -> b - a >= 500 }, "starts at $starts")
    }

    @Test
    fun `never more than two searches at once`() = runBlocking {
        val tracks = (1..8).map(::track)
        var running = 0
        var most = 0
        resolve(tracks) {
            running++
            most = maxOf(most, running)
            delay(20)
            running--
            emptyList()
        }
        assertEquals(2, most)
    }

    @Test
    fun `cancelling drops the searches under way and starts no more`() = runBlocking {
        val tracks = (1..10).map(::track)
        val underWay = CompletableDeferred<Unit>()
        var started = 0
        var dropped = 0
        var finished = false
        val job = launch {
            resolve(tracks) {
                started++
                if (started == 2) underWay.complete(Unit)
                try { awaitCancellation() } finally { dropped++ }
            }
            finished = true
        }
        underWay.await()
        job.cancelAndJoin()
        assertEquals(2, started)
        assertEquals(2, dropped)
        assertFalse(finished)
    }

    // ---- Only other songs come back ----

    private fun other(title: String, artist: String) =
        Song(videoId = "other-$title", title = title, artist = artist, thumbnailUrl = null)

    /** Spotify's track, and the search's first row that an import once saved in its place. */
    private val onceMistaken = listOf(
        SpotifyImportTrack("Now or Never", "CRAVITY") to other("Gravity", "Chase Atlantic"),
        SpotifyImportTrack("UNDEAD", "YOASOBI") to other("群青", "YOASOBI"),
        SpotifyImportTrack("Rockstar", "LISA") to other("Sweat", "LISA"),
        SpotifyImportTrack("海の幽霊", "Kenshi Yonezu") to other("馬と鹿", "Kenshi Yonezu"),
    )

    @Test
    fun `a search that brings back only other songs is not found`() = runBlocking {
        val report = resolve(onceMistaken.map { it.first }) { q ->
            onceMistaken.filter { query(it.first) == q }.map { it.second }
        }
        assertEquals(emptyList(), report.found)
        assertEquals(onceMistaken.map { it.first }, report.notFound)
        assertEquals(Stop.NONE, report.stop)
    }

    @Test
    fun `a song below another one is still found, in the playlist's order`() = runBlocking {
        val tracks = onceMistaken.map { it.first }
        val report = resolve(tracks) { q ->
            onceMistaken.filter { query(it.first) == q }.flatMap { (track, mistaken) -> listOf(mistaken, song(track)) }
        }
        assertEquals(tracks.map(::song), report.found)
        assertEquals(emptyList(), report.notFound)
    }

    @Test
    fun `with a language asked for, another song is not found either`() = runBlocking {
        val track = SpotifyImportTrack("Rockstar", "LISA")
        val report = SpotifyImporter.resolveToSongs(
            listOf(track), language = "English", search = { listOf(other("Sweat", "LISA")) },
            isSignedIn = { false }, pause = {}, onProgress = { _, _ -> },
        )
        assertEquals(emptyList(), report.found)
        assertEquals(listOf(track), report.notFound)
    }

    // ---- With Claude choosing ----

    private suspend fun resolveWithClaude(
        tracks: List<SpotifyImportTrack>,
        time: FakeTime = FakeTime(),
        answer: SpotifyClaudeMatch.Answer?,
        search: suspend (String) -> List<Song>,
    ) = SpotifyImporter.resolveToSongs(
        tracks, useClaude = true, search = search, isSignedIn = { false }, nanoTime = time.clock, pause = time.wait,
        claudeMatch = { track, lookUp ->
            SpotifyClaudeMatch.match(track, useClaude = true, search = lookUp, askClaude = { _, _, _ -> answer })
        },
        onProgress = { _, _ -> },
    )

    private val none = SpotifyClaudeMatch.Answer()

    @Test
    fun `with Claude a refused search is unsettled and stops the rest`() = runBlocking {
        val tracks = (1..3).map(::track)
        var searches = 0
        val report = resolveWithClaude(tracks, answer = none) { searches++; throw blocked }
        assertEquals(1, searches)
        assertEquals(tracks, report.unsettled)
        assertEquals(emptyList(), report.notFound)
        assertEquals(Stop.BLOCKED, report.stop)
    }

    @Test
    fun `with Claude a failed second look is unsettled though Claude said none`() = runBlocking {
        val track = SpotifyImportTrack("Karma - Remastered", "Someone")
        val other = Song(videoId = "other", title = "Else", artist = "Nobody", thumbnailUrl = null)
        val report = resolveWithClaude(listOf(track), answer = none) { q ->
            if (q == "Karma") throw IOException("reset") else listOf(other)
        }
        assertEquals(listOf(track), report.unsettled)
        assertEquals(Stop.OFFLINE, report.stop)
    }

    @Test
    fun `with Claude a track it looked for and did not find is not found`() = runBlocking {
        val report = resolveWithClaude(listOf(track(1)), answer = none) { emptyList() }
        assertEquals(listOf(track(1)), report.notFound)
        assertEquals(Stop.NONE, report.stop)
    }

    @Test
    fun `Claude's own searches keep the spacing`() = runBlocking {
        val time = FakeTime()
        val starts = mutableListOf<Long>()
        val other = Song(videoId = "other", title = "Else", artist = "Nobody", thumbnailUrl = null)
        val answer = SpotifyClaudeMatch.Answer(searches = listOf("one", "two"))
        resolveWithClaude((1..2).map(::track), time, answer) { starts += time.nowMs; listOf(other) }
        assertEquals(8, starts.size)
        assertTrue(starts.zipWithNext().all { (a, b) -> b - a >= 500 }, "starts at $starts")
    }

    // ---- Signed out finds nothing (Korea), signed in does ----

    /** YouTube Music as an import sees it, each search noted with its start. */
    private inner class Music(
        val signedIn: Boolean = true,
        val time: FakeTime = FakeTime(),
        val signedOut: suspend (String) -> List<Song> = { emptyList() },
        val withAccount: suspend (String) -> List<Song>,
    ) {
        val anonymous = mutableListOf<String>()
        val account = mutableListOf<String>()
        val starts = mutableListOf<Long>()
        var running = 0
        var most = 0

        private suspend fun noted(log: MutableList<String>, query: String, answer: suspend (String) -> List<Song>): List<Song> {
            log += query
            starts += time.nowMs
            most = maxOf(most, ++running)
            try { return answer(query) } finally { running-- }
        }

        suspend fun import(
            tracks: List<SpotifyImportTrack>,
            previous: SpotifyMatchReport? = null,
            claude: SpotifyClaudeMatch.Answer? = null,
        ) = SpotifyImporter.resolveToSongs(
            tracks, previous = previous, useClaude = claude != null,
            search = { noted(anonymous, it, signedOut) },
            searchSignedIn = { noted(account, it, withAccount) },
            isSignedIn = { signedIn },
            claudeMatch = { track, lookUp ->
                SpotifyClaudeMatch.match(track, useClaude = true, search = lookUp, askClaude = { _, _, _ -> claude })
            },
            nanoTime = time.clock, pause = time.wait, onProgress = { _, _ -> },
        )
    }

    private fun songsOf(tracks: List<SpotifyImportTrack>): suspend (String) -> List<Song> =
        { q -> tracks.distinct().filter { query(it) == q }.map(::song) }

    private fun assertSpaced(starts: List<Long>) =
        assertTrue(starts.zipWithNext().all { (a, b) -> b - a >= 500 }, "starts at $starts")

    @Test
    fun `nothing found signed out is looked for signed in, and so are the rest`() = runBlocking {
        val tracks = (1..5).map(::track)
        val music = Music(withAccount = songsOf(tracks))
        val report = music.import(tracks)
        assertEquals(tracks.map(::song), report.found)
        assertEquals(Stop.NONE, report.stop)
        // Six searches for five tracks, not ten.
        assertEquals(listOf(query(tracks[0])), music.anonymous)
        assertEquals(tracks.map(::query), music.account)
        assertSpaced(music.starts)
    }

    @Test
    fun `sixty-one tracks take sixty-two searches`() = runBlocking {
        val tracks = (1..61).map(::track)
        val music = Music(withAccount = songsOf(tracks))
        assertEquals(tracks.map(::song), music.import(tracks).found)
        assertEquals(1 to 61, music.anonymous.size to music.account.size)
    }

    @Test
    fun `slow answers cost one more search at most, and never three at once`() = runBlocking {
        val tracks = (1..12).map(::track)
        val find = songsOf(tracks)
        val music = Music(signedOut = { delay(20); emptyList() }, withAccount = { delay(20); find(it) })
        assertEquals(tracks.map(::song), music.import(tracks).found)
        // Two are under way before the first has shown that the account is needed.
        assertEquals(2 to 12, music.anonymous.size to music.account.size)
        assertEquals(2, music.most)
        assertSpaced(music.starts)
    }

    @Test
    fun `found signed out, the account is never asked`() = runBlocking {
        val tracks = (1..5).map(::track)
        val music = Music(signedOut = songsOf(tracks), withAccount = { error("not asked") })
        assertEquals(tracks.map(::song), music.import(tracks).found)
        assertEquals(5 to 0, music.anonymous.size to music.account.size)
    }

    @Test
    fun `without a sign-in nothing found stays not found`() = runBlocking {
        val tracks = (1..5).map(::track)
        val music = Music(signedIn = false, withAccount = { error("not asked") })
        val report = music.import(tracks)
        assertEquals(tracks, report.notFound)
        assertEquals(Stop.NONE, report.stop)
        assertEquals(5 to 0, music.anonymous.size to music.account.size)
    }

    @Test
    fun `a track neither finds is not found and does not settle how to ask`() = runBlocking {
        val tracks = (1..3).map(::track)
        val music = Music(signedOut = songsOf(tracks.drop(1)), withAccount = { emptyList() })
        val report = music.import(tracks)
        assertEquals(listOf(tracks[0]), report.notFound)
        assertEquals(tracks.drop(1).map(::song), report.found)
        assertEquals(3 to 1, music.anonymous.size to music.account.size)
    }

    @Test
    fun `turned away signed in stops the searches and nothing is called missing`() = runBlocking {
        val tracks = (1..5).map(::track)
        for (refusal in listOf(blocked, IllegalStateException("HTTP 429 Too Many Requests"))) {
            val first = Music(withAccount = { throw refusal })
            val none = first.import(tracks)
            assertEquals(1 to 1, first.anonymous.size to first.account.size)
            assertEquals(tracks, none.unsettled)
            assertEquals(emptyList(), none.notFound)
            assertEquals(Stop.BLOCKED, none.stop)

            // And later on, once the account is what is asked.
            val find = songsOf(tracks)
            val later = Music(withAccount = { q -> if (q == query(tracks[2])) throw refusal else find(q) })
            val some = later.import(tracks)
            assertEquals(1 to 3, later.anonymous.size to later.account.size)
            assertEquals(tracks.take(2).map(::song), some.found)
            assertEquals(tracks.drop(2), some.unsettled)
            assertEquals(emptyList(), some.notFound)
            assertEquals(Stop.BLOCKED, some.stop)
        }
    }

    @Test
    fun `a sign-in YouTube no longer takes is tried once, and nothing is called missing`() = runBlocking {
        val tracks = (1..5).map(::track)
        val music = Music(
            signedOut = songsOf(tracks.takeLast(1)),
            withAccount = { throw IllegalStateException("Client request invalid: 401 Unauthorized.") },
        )
        val report = music.import(tracks)
        assertEquals(5 to 1, music.anonymous.size to music.account.size)
        assertEquals(listOf(song(tracks[4])), report.found)
        assertEquals(tracks.dropLast(1), report.unsettled)
        assertEquals(Stop.OTHER, report.stop)
    }

    @Test
    fun `resuming signed in looks only for the rest, in the playlist's order`() = runBlocking {
        val (a, b, c) = (1..3).map(::track)
        val tracks = listOf(a, b, a, c, b)
        val find = songsOf(tracks)
        val first = Music(withAccount = { q -> if (q == query(b)) throw blocked else find(q) }).import(tracks)
        assertEquals(listOf(b, a, c, b), first.unsettled)
        val music = Music(withAccount = find)
        assertEquals(tracks.map(::song), music.import(tracks, previous = first).found)
        assertEquals(listOf(query(b)), music.anonymous)
        assertEquals(listOf(b, a, c, b).map(::query), music.account)
        assertSpaced(music.starts)
    }

    @Test
    fun `cancelling drops the signed-in searches and starts no more`() = runBlocking {
        val underWay = CompletableDeferred<Unit>()
        var dropped = 0
        lateinit var music: Music
        music = Music(withAccount = {
            if (music.running == 2) underWay.complete(Unit)
            try { awaitCancellation() } finally { dropped++ }
        })
        val job = launch { music.import((1..10).map(::track)) }
        // Without the account there would be nothing to wait for.
        withTimeout(10_000) { underWay.await() }
        val asked = music.starts.size
        job.cancelAndJoin()
        assertEquals(asked, music.starts.size)
        assertEquals(music.account.size, dropped)
        assertEquals(0, music.running)
    }

    @Test
    fun `Claude's searches move to the account too`() = runBlocking {
        val tracks = (1..3).map(::track)
        val other = Song(videoId = "other", title = "Else", artist = "Nobody", thumbnailUrl = null)
        val music = Music(withAccount = { listOf(other) })
        val report = music.import(tracks, claude = SpotifyClaudeMatch.Answer(searches = listOf("one", "two")))
        assertEquals(tracks, report.notFound)
        // Four searches a track, and one more for the whole import.
        assertEquals(1 to 12, music.anonymous.size to music.account.size)
        assertSpaced(music.starts)
    }
}
