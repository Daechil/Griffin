package com.music.bitchord

import android.content.SharedPreferences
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
            if (name == "putBoolean") stored[args[0] as String] = args[1]
            if (name == "apply") null else editor
        }
        return proxy { name, args -> if (name == "getBoolean") stored[args[0]] ?: args[1] else editor }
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
    fun `don't show again outlives a restart, whichever button closed it`() {
        listOf(true, false).forEach { confirmed ->
            stored.clear()
            applied.clear()
            LosslessCutGate().run {
                toggle(SourceKind.TIDAL, on = true)
                answer(confirmed, dontShowAgain = true)
            }
            assertEquals(confirmed, applied.isNotEmpty())
            assertFalse(LosslessCutWarningPreference.read(openPrefs()))

            applied.clear()
            LosslessCutGate().run {
                toggle(SourceKind.QOBUZ, on = true)
                assertNull(waiting)
            }
            assertEquals(listOf("QOBUZ" to true), applied)
        }
        // Renaming the key would bring the popup back for everyone who dismissed it.
        assertEquals(mapOf<String, Any?>("ko_lossless_cut_warning" to false), stored)
    }
}
