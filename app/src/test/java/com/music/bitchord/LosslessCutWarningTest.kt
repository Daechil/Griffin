package com.music.bitchord

import android.content.SharedPreferences
import androidx.compose.runtime.saveable.SaverScope
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.LosslessCutWarningPreference
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.ui.components.LosslessCutGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** The popup that explains the Opus-to-FLAC cut before Tidal or Qobuz is switched on. */
class LosslessCutWarningTest {
    private val stored = mutableMapOf<String, Any?>()

    /** Reads and writes [stored], as the settings file outlives a run of the app. */
    private fun openPrefs(): SharedPreferences {
        lateinit var editor: SharedPreferences.Editor
        editor = proxy { name, args ->
            when {
                name.startsWith("put") -> stored[args[0] as String] = args[1]
                name == "remove" -> stored.remove(args[0])
                name == "clear" -> stored.clear()
            }
            when (name) { "apply" -> null; "commit" -> true; else -> editor }
        }
        return proxy { name, args ->
            when (name) {
                "edit" -> editor
                "getAll" -> stored.toMap()
                "contains" -> args[0] in stored
                else -> if (name.startsWith("get")) stored[args[0]] ?: args[1] else null
            }
        }
    }

    private inline fun <reified T : Any> proxy(crossinline call: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T

    private val applied = mutableListOf<Pair<String, Boolean>>()
    private val apply: (String, Boolean) -> Unit = { id, on -> applied += id to on }

    private fun LosslessCutGate.toggle(kind: SourceKind, on: Boolean) =
        toggle(kind.name, kind, on, LosslessCutWarningPreference.read(openPrefs()), apply)

    private fun LosslessCutGate.answer(confirmed: Boolean, dontShowAgain: Boolean = false) =
        answer(confirmed, dontShowAgain, { LosslessCutWarningPreference.write(openPrefs(), false) }, apply)

    @Test
    fun `Tidal and Qobuz wait for the answer, then switch on once`() {
        listOf(SourceKind.TIDAL, SourceKind.QOBUZ).forEach { kind ->
            applied.clear()
            val gate = LosslessCutGate()
            gate.toggle(kind, on = true)
            assertEquals(kind.name, gate.waiting)
            assertTrue("nothing is switched on or verified yet", applied.isEmpty())

            gate.answer(confirmed = true)
            gate.answer(confirmed = true) // a second tap as the popup closes
            assertEquals(listOf(kind.name to true), applied)
            assertNull(gate.waiting)
        }
        assertTrue("confirming alone doesn't stop the warning", LosslessCutWarningPreference.read(openPrefs()))
    }

    @Test
    fun `cancelling touches nothing, and the next try asks again`() {
        val gate = LosslessCutGate()
        gate.toggle(SourceKind.TIDAL, on = true)
        gate.answer(confirmed = false)
        assertNull(gate.waiting)
        assertTrue(applied.isEmpty())

        gate.toggle(SourceKind.TIDAL, on = true)
        assertEquals(SourceKind.TIDAL.name, gate.waiting)
    }

    @Test
    fun `switching off and sources without the cut never ask`() {
        val gate = LosslessCutGate()
        gate.toggle(SourceKind.TIDAL, on = false)
        gate.toggle(SourceKind.QOBUZ, on = false)
        gate.toggle(SourceKind.ADDON, on = true)
        assertNull(gate.waiting)
        assertEquals(listOf("TIDAL" to false, "QOBUZ" to false, "ADDON" to true), applied)
    }

    @Test
    fun `don't show again outlives a restart once the switch is confirmed`() {
        LosslessCutGate().run {
            toggle(SourceKind.TIDAL, on = true)
            answer(confirmed = true, dontShowAgain = true)
        }
        assertEquals(listOf("TIDAL" to true), applied)
        assertFalse(LosslessCutWarningPreference.read(openPrefs()))

        applied.clear()
        LosslessCutGate().run {
            toggle(SourceKind.QOBUZ, on = true)
            assertNull(waiting)
        }
        assertEquals(listOf("QOBUZ" to true), applied)
        // Renaming the key would bring the popup back for everyone who dismissed it.
        assertEquals(mapOf<String, Any?>("ko_lossless_cut_warning" to false), stored)
    }

    @Test
    fun `cancelling with don't show again ticked keeps the warning`() {
        val gate = LosslessCutGate()
        gate.toggle(SourceKind.TIDAL, on = true)
        gate.answer(confirmed = false, dontShowAgain = true)
        assertTrue(applied.isEmpty())
        assertTrue("nothing is stored", stored.isEmpty())

        gate.toggle(SourceKind.TIDAL, on = true)
        assertEquals("the next try asks again", SourceKind.TIDAL.name, gate.waiting)
    }

    @Test
    fun `a waiting source survives rotation, an answered one does not come back`() {
        fun rotate(gate: LosslessCutGate) =
            with(LosslessCutGate.Saver) { SaverScope { true }.save(gate) }?.let(LosslessCutGate.Saver::restore)

        val gate = LosslessCutGate()
        gate.toggle(SourceKind.QOBUZ, on = true)
        val restored = rotate(gate)!!
        assertEquals("QOBUZ", restored.waiting)
        restored.answer(confirmed = true)
        assertEquals(listOf("QOBUZ" to true), applied)
        assertNull(rotate(restored))
    }

    @Test
    fun `a backup carries the choice and a restore applies it`() {
        AppSettings.attachPrefsForTest(openPrefs(), openPrefs())
        try {
            AppSettings.setLosslessCutWarning(false)
            val backup = AppSettings.exportPrefs()
            assertEquals(false, backup["ko_lossless_cut_warning"])

            AppSettings.importPrefs(emptyMap())
            assertTrue("a backup without it is the default", AppSettings.losslessCutWarning.value)
            AppSettings.importPrefs(backup)
            assertFalse(AppSettings.losslessCutWarning.value)
        } finally {
            AppSettings.importPrefs(emptyMap())
        }
    }
}
