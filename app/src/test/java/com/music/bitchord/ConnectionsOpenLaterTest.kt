package com.music.bitchord

import com.music.bitchord.connect.ConnectStore
import com.music.bitchord.connect.LanConnect
import com.music.bitchord.data.listentogether.ListenTogether
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Listening together and the computer's link open their stores behind the launch. */
class ConnectionsOpenLaterTest {

    private fun tookMs(block: () -> Unit): Long {
        val from = System.nanoTime()
        block()
        return (System.nanoTime() - from) / 1_000_000
    }

    @Test
    fun `listening together opens without reading anything first`() {
        val prefs = FakePreferences(mapOf("party_nickname" to "Me")) { Thread.sleep(SLOW_MS) }
        assertTrue(tookMs { ListenTogether.open { prefs } } < SLOW_MS / 4)
        assertEquals("waits rather than answer without it", "Me", ListenTogether.nickname())
    }

    @Test
    fun `the store itself can take two seconds to open`() {
        assertTrue(tookMs { ListenTogether.open { Thread.sleep(SLOW_MS); FakePreferences() } } < SLOW_MS / 4)
        assertEquals("", ListenTogether.nickname())
    }

    @Test
    fun `a party is entered only once the last one's leftovers are gone`() = runBlocking {
        val prefs = FakePreferences(mapOf("party_code" to "OLDOLD")) { Thread.sleep(SLOW_MS) }
        ListenTogether.open { prefs }
        // No account here, so the join itself fails; what counts is when it got to try.
        var failure: Throwable? = null
        val took = tookMs { runBlocking { failure = ListenTogether.joinParty("NEWNEW").exceptionOrNull() } }
        assertTrue("tried after $took ms", took >= SLOW_MS * 9 / 10)
        assertTrue(failure != null)
        assertFalse("the clean-up is over, so it can't take a new party with it", prefs.values.containsKey("party_code"))
        prefs.edit().putString("party_code", "NEWNEW").apply()
        Thread.sleep(200)
        assertEquals("NEWNEW", prefs.values["party_code"])
    }

    @Test
    fun `leaving waits for it too`() = runBlocking {
        val prefs = FakePreferences(mapOf("party_code" to "OLDOLD")) { Thread.sleep(SLOW_MS) }
        ListenTogether.open { prefs }
        assertTrue(tookMs { runBlocking { ListenTogether.leaveParty() } } >= SLOW_MS * 9 / 10)
        assertFalse(prefs.values.containsKey("party_code"))
    }

    @Test
    fun `the computer's link opens without holding up the launch, with nothing paired until then`() {
        val plain = FakePreferences(mapOf("device_id" to "me", "name" to "My phone", "enabled" to false))
        val secure = FakePreferences(
            mapOf("paired" to """[{"id":"pc","name":"PC","platform":"windows","form":"desktop","key":"AA==","pairedAt":1}]"""),
        ) { Thread.sleep(SLOW_MS) }
        assertTrue(tookMs { LanConnect.open { ConnectStore(plain, secure) } } < SLOW_MS / 4)
        assertEquals(emptyList<Any>(), LanConnect.paired.value)
        assertFalse(LanConnect.enabled.value)
        val until = System.currentTimeMillis() + 5_000
        while (LanConnect.paired.value.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(listOf("pc"), LanConnect.paired.value.map { it.id })
        assertEquals("My phone", LanConnect.name.value)
        assertFalse("switched off stays off", LanConnect.enabled.value)
    }

    /**
     * Every encrypted store shares one Keystore key, made by whichever is opened first. Two threads making it
     * at once on a first launch could leave the login wrapped by the key that lost, and signed out the next time.
     */
    @Test
    fun `nothing opens an encrypted store in the background before the login store is open`() {
        val path = "src/main/java/com/music/bitchord/BitChordApplication.kt"
        val launch = listOf(java.io.File(path), java.io.File("app/$path")).first { it.exists() }.readText()
        val login = launch.indexOf("authStore = AuthStore(this)")
        assertTrue(login > 0)
        for (background in listOf("LanConnect.init(this)", "ListenTogether.init(this)", "thread(name = \"startup-init\")")) {
            assertTrue(background, launch.indexOf(background) > login)
        }
    }

    private companion object {
        const val SLOW_MS = 2_000L
    }
}
