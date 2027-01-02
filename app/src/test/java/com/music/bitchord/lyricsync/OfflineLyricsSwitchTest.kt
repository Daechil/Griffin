package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.Genius
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.lockscreen.NowPlayingLyrics
import com.music.bitchord.ui.LyricsProviderState
import com.music.bitchord.ui.MainViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** KO: a song's lyrics still waited for with no internet, when the player has moved on by the time there is some. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineLyricsSwitchTest {

    private val song = "waiting-${System.nanoTime()}"
    private val main = Executors.newSingleThreadExecutor()
    private val mainDispatcher: CoroutineDispatcher = main.asCoroutineDispatcher()

    /** Each is built once and kept, so the built one is what is swapped. */
    private val clients = listOf(
        lazyOf(Class.forName("com.music.bitchord.data.lyrics.LyricsHttpKt"), "client\$delegate", null),
        lazyOf(Genius::class.java, "httpClient\$delegate", Genius),
    ).map { it to it.value }

    private val onlineBefore = AppSettings.online.value
    private val syncedBefore = AppSettings.syncedLyrics.value
    private val sourcesBefore = AppSettings.lyricsSources.value
    private val orderBefore = AppSettings.lyricsSourceOrder.value

    private fun lazyOf(owner: Class<*>, field: String, of: Any?) =
        owner.getDeclaredField(field).apply { isAccessible = true }.get(of) as Lazy<*>

    private fun put(lazy: Lazy<*>, client: Any?) =
        lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }.set(lazy, client)

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val web = OkHttpClient.Builder().addInterceptor(
            Interceptor { chain ->
                if (!AppSettings.online.value) throw IOException("no internet")
                val found = chain.request().url.host == "unison.boidu.dev"
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (found) 200 else 404).message("fake")
                    .body(
                        (if (found) """{"success":true,"data":{"lyrics":"[00:10.00] ten\n[01:00.00] sixty","format":"lrc","syncType":"linesync"}}""" else "")
                            .toResponseBody("text/plain".toMediaType()),
                    ).build()
            },
        ).build()
        clients.forEach { (lazy, _) -> put(lazy, web) }
        AppSettings.syncedLyrics.value = true
        AppSettings.lyricsSources.value = setOf(LyricsSource.UNISON, LyricsSource.GENIUS)
        AppSettings.lyricsSourceOrder.value = listOf(LyricsSource.UNISON, LyricsSource.GENIUS)
        AppSettings.online.value = false
    }

    @After
    fun tearDown() {
        clients.forEach { (lazy, real) -> put(lazy, real) }
        AppSettings.online.value = onlineBefore
        AppSettings.syncedLyrics.value = syncedBefore
        AppSettings.lyricsSources.value = sourcesBefore
        AppSettings.lyricsSourceOrder.value = orderBefore
        NowPlayingLyrics.playingNow(null)
        NowPlayingLyrics.publish(null, null)
        Dispatchers.resetMain()
        main.shutdown()
    }

    private fun field(name: String) = MainViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    /** The view model without its constructor, which needs a running app: only what the lyrics touch. */
    private val model = run {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val model = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, MainViewModel::class.java) as MainViewModel
        field("_lyrics").set(model, MutableStateFlow<List<LyricLine>?>(null))
        field("_lyricsSource").set(model, MutableStateFlow<LyricsSource?>(null))
        field("_lyricsChecked").set(model, MutableStateFlow(false))
        field("manualLyricsJobs").set(model, mutableMapOf<LyricsSource, Job>())
        field("_lyricsProviderStates").set(model, MutableStateFlow(untouched))
        field("lyricsProviderResults").set(model, ConcurrentHashMap<LyricsSource, LyricsRepository.Result>())
        model
    }

    private val untouched get() = LyricsSource.entries.associateWith { LyricsProviderState.NOT_FETCHED }

    @Suppress("UNCHECKED_CAST")
    private fun <T> shown(name: String): T = (field(name).get(model) as MutableStateFlow<T>).value

    private val states: Map<LyricsSource, LyricsProviderState> get() = shown("_lyricsProviderStates")

    /** [song] looked up with no internet, and left waiting for some; its job. */
    private suspend fun waiting(): Job {
        withContext(mainDispatcher) { model.loadLyrics(song, "Song", "Singer", 200_000L) }
        withTimeout(5_000) { while (!shown<Boolean>("_lyricsChecked")) delay(5) }
        assertNull(shown("_lyrics"))
        return (field("lyricsJob").get(model) as Job).also { assertFalse(it.isCompleted) }
    }

    private suspend fun backOnline(job: Job) {
        AppSettings.online.value = true
        withTimeout(5_000) { job.join() }
    }

    private fun assertNothingOfIt() {
        assertNull(shown("_lyrics"))
        assertNull(shown("_lyricsSource"))
        assertFalse(shown("_lyricsChecked"))
        assertEquals(untouched, states)
        assertNull(NowPlayingLyrics.current.value)
    }

    @Test
    fun `the next song, its length not known yet, doesn't get the last one's lyrics`() = runBlocking {
        val job = waiting()
        withContext(mainDispatcher) { model.loadLyrics("next-$song", "Next", "Singer", 0L) }
        backOnline(job)
        assertNothingOfIt()
    }

    @Test
    fun `a queue emptied meanwhile gets no lyrics`() = runBlocking {
        val job = waiting()
        withContext(mainDispatcher) { model.forgetLyrics() }
        backOnline(job)
        assertNothingOfIt()
    }

    @Test
    fun `a song come back to is looked up again`() = runBlocking {
        waiting()
        withContext(mainDispatcher) { model.loadLyrics("next-$song", "Next", "Singer", 0L) }
        AppSettings.online.value = true
        withContext(mainDispatcher) { model.loadLyrics(song, "Song", "Singer", 200_000L) }
        withTimeout(5_000) { (field("lyricsJob").get(model) as Job).join() }
        assertNotNull(shown("_lyrics"))
    }

    @Test
    fun `a source not asked again once there is internet can be picked by hand`() = runBlocking {
        val job = waiting()
        assertEquals(LyricsProviderState.NOT_FOUND, states[LyricsSource.GENIUS])
        backOnline(job)
        assertEquals(LyricsSource.UNISON, shown("_lyricsSource"))
        assertEquals(LyricsProviderState.FOUND, states[LyricsSource.UNISON])
        assertEquals(LyricsProviderState.NOT_FETCHED, states[LyricsSource.GENIUS])
    }
}
