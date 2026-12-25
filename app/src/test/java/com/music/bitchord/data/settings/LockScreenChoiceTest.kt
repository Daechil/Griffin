package com.music.bitchord.data.settings

import android.content.SharedPreferences
import com.music.bitchord.data.settings.LockScreenChoice.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** KO: the lock screen player and the lock screen lyrics are off by default and never on together. */
class LockScreenChoiceTest {

    private val prefs = FakeSharedPreferences()

    @Test
    fun `both are off until one is turned on`() {
        assertEquals(State(player = false, lyrics = false), LockScreenChoice.read(prefs))
    }

    @Test
    fun `turning one on turns the other off in what is returned and what is stored`() {
        assertEquals(State(player = false, lyrics = true), LockScreenChoice.setLyrics(prefs, true))
        assertEquals(State(player = true, lyrics = false), LockScreenChoice.setPlayer(prefs, true))
        assertEquals(State(player = true, lyrics = false), LockScreenChoice.read(prefs))
        assertEquals(State(player = false, lyrics = true), LockScreenChoice.setLyrics(prefs, true))
        assertEquals(State(player = false, lyrics = true), LockScreenChoice.read(prefs))
    }

    @Test
    fun `turning one off leaves the other alone`() {
        LockScreenChoice.setLyrics(prefs, true)
        assertEquals(State(player = false, lyrics = true), LockScreenChoice.setPlayer(prefs, false))
        LockScreenChoice.setPlayer(prefs, true)
        assertEquals(State(player = true, lyrics = false), LockScreenChoice.setLyrics(prefs, false))
    }

    @Test
    fun `a file holding both on is read as the lyrics alone`() {
        prefs.edit()
            .putBoolean(LockScreenChoice.KEY_PLAYER, true)
            .putBoolean(LockScreenChoice.KEY_LYRICS, true)
            .apply()
        val read = LockScreenChoice.read(prefs)
        assertEquals(State(player = false, lyrics = true), read)
        assertFalse(read.player && read.lyrics)
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = HashMap(data)

        override fun getString(key: String?, defValue: String?): String? =
            data[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? =
            data[key] as? Set<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (data[key] as? Number)?.toInt() ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (data[key] as? Number)?.toLong() ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (data[key] as? Number)?.toFloat() ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            data[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = Editor(this)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        private class Editor(private val prefs: FakeSharedPreferences) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor =
                apply { if (key != null) pending[key] = value }

            override fun putStringSet(key: String?, values: Set<String>?): SharedPreferences.Editor =
                apply { if (key != null) pending[key] = values }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor =
                apply { if (key != null) pending[key] = value }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor =
                apply { if (key != null) pending[key] = value }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor =
                apply { if (key != null) pending[key] = value }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor =
                apply { if (key != null) pending[key] = value }

            override fun remove(key: String?): SharedPreferences.Editor =
                apply { if (key != null) removed += key }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) prefs.data.clear()
                removed.forEach { prefs.data.remove(it) }
                prefs.data.putAll(pending)
            }
        }
    }
}
