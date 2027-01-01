package com.music.bitchord

import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/**
 * Preferences for plain JVM tests: [values] is the file. Each write is listed in [writes] with the thread
 * that made it, and [onOpen] runs before the first read, where a slow disk would be. A commit holds its
 * caller for [diskMs]; an apply doesn't.
 */
class FakePreferences(
    initial: Map<String, Any?> = emptyMap(),
    private val diskMs: Long = 0L,
    private val onOpen: () -> Unit = {},
) : SharedPreferences {
    class Write(val values: Map<String, Any?>, val thread: Thread)

    val values = ConcurrentHashMap<String, Any>().apply { initial.forEach { (k, v) -> if (v != null) put(k, v) } }
    val writes: MutableList<Write> = java.util.Collections.synchronizedList(mutableListOf())
    private val opened by lazy { onOpen() }

    private inline fun <reified T> read(key: String?, fallback: T): T {
        opened
        return values[key.orEmpty()] as? T ?: fallback
    }

    override fun getAll(): Map<String, *> = HashMap(values).also { opened }
    override fun getString(key: String?, defValue: String?): String? = read(key, defValue)
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = read(key, defValues)
    override fun getInt(key: String?, defValue: Int): Int = read(key, defValue)
    override fun getLong(key: String?, defValue: Long): Long = read(key, defValue)
    override fun getFloat(key: String?, defValue: Float): Float = read(key, defValue)
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = read(key, defValue)
    override fun contains(key: String?): Boolean = values.also { opened }.containsKey(key.orEmpty())
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val changed = HashMap<String, Any?>()
        private var wipe = false
        private fun put(key: String?, value: Any?) = apply { changed[key.orEmpty()] = value }
        override fun putString(key: String?, value: String?) = put(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values)
        override fun putInt(key: String?, value: Int) = put(key, value)
        override fun putLong(key: String?, value: Long) = put(key, value)
        override fun putFloat(key: String?, value: Float) = put(key, value)
        override fun putBoolean(key: String?, value: Boolean) = put(key, value)
        override fun remove(key: String?) = put(key, null)
        override fun clear() = apply { wipe = true }
        override fun commit(): Boolean {
            Thread.sleep(diskMs)
            store()
            return true
        }

        override fun apply() = store()

        private fun store() {
            opened
            if (wipe) values.clear()
            changed.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
            writes += Write(HashMap(changed), Thread.currentThread())
        }
    }
}
