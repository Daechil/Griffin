package com.music.bitchord.data.settings

import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** The lyrics' sync line on the player: a setting of its own beside Stats for nerds, off for whoever never touched it. */
class LyricsSyncStatsSettingTest {

    @After
    fun tearDown() = AppSettings.attachPrefsForTest(prefs())

    @Test
    fun `off until it is turned on, also for whoever has Stats for nerds on`() {
        AppSettings.attachPrefsForTest(prefs("show_nerd_stats" to true))
        assertTrue(AppSettings.showNerdStats.value)
        assertFalse(AppSettings.showLyricsSyncStats.value)
    }

    @Test
    fun `on and off are kept, under a name that stays, and leave Stats for nerds alone`() {
        val kept = mutableMapOf<String, Any?>("show_nerd_stats" to true)
        AppSettings.attachPrefsForTest(prefs(kept))
        for (on in listOf(true, false)) {
            AppSettings.setShowLyricsSyncStats(on)
            assertEquals(on, AppSettings.showLyricsSyncStats.value)
            assertEquals(on, kept["ko_show_lyrics_sync_stats"])
            AppSettings.attachPrefsForTest(prefs(HashMap(kept)))
            assertEquals("after a restart", on, AppSettings.showLyricsSyncStats.value)
            assertTrue(AppSettings.showNerdStats.value)
            AppSettings.attachPrefsForTest(prefs(kept))
        }
    }

    private fun prefs(vararg values: Pair<String, Any?>) = prefs(mutableMapOf(*values))

    /** [SharedPreferences] over [values], as far as loading and saving a setting goes. */
    private fun prefs(values: MutableMap<String, Any?>): SharedPreferences {
        lateinit var editor: SharedPreferences.Editor
        editor = proxy { name, args ->
            when (name) {
                "apply", "commit" -> true.takeIf { name == "commit" }
                "remove" -> editor.also { values.remove(args[0]) }
                "clear" -> editor.also { values.clear() }
                else -> editor.also { values[args[0] as String] = args[1] }
            }
        }
        return proxy { name, args ->
            when (name) {
                "edit" -> editor
                "contains" -> args[0] in values
                "getAll" -> HashMap(values)
                "registerOnSharedPreferenceChangeListener", "unregisterOnSharedPreferenceChangeListener" -> null
                else -> if (args[0] in values) values[args[0]] else args[1]
            }
        }
    }

    private inline fun <reified T> proxy(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> answer(method.name, args ?: emptyArray()) } as T
}
