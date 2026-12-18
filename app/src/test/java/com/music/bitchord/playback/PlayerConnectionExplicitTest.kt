package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.TrackMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that `PlayerConnection.kt`'s Bundle serialization/deserialization preserves
 * 3-state `isExplicit: Boolean?` (`null` = unknown, `true` = explicit, `false` = clean),
 * matching Android `Bundle` / `bundleOf` semantics without coercing `null` into `false`.
 */
class PlayerConnectionExplicitTest {

    /**
     * Simulates Android's `androidx.core.os.bundleOf` + `BaseBundle.getBoolean(key, default)`:
     * - Putting `key to null` stores a null entry so `containsKey(key)` is `true`!
     * - `getBoolean(key, default)` returns `default` when the entry is absent OR `null`/non-Boolean.
     */
    private class AndroidBundleSimulator(entries: List<Pair<String, Any?>>) {
        private val map = LinkedHashMap<String, Any?>()

        init {
            for ((k, v) in entries) {
                map[k] = v
            }
        }

        fun containsKey(key: String): Boolean = map.containsKey(key)

        fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            (map[key] as? Boolean) ?: defaultValue
    }

    private fun songWithExplicit(explicit: Boolean?) = Song(
        videoId = "yt123",
        title = "For A Reason",
        artist = "Karan Aujla",
        thumbnailUrl = null,
        durationText = "3:00",
        isExplicit = explicit,
    )

    @Test
    fun songBundleRoundTripPreservesNullTrueAndFalse() {
        for (expected in listOf(null, true, false)) {
            val entries = songBundleEntries(songWithExplicit(expected))
            val sim = AndroidBundleSimulator(entries)
            if (expected == null) {
                assertFalse("null isExplicit must be omitted from Song bundle", sim.containsKey("isExplicit"))
            } else {
                assertTrue(sim.containsKey("isExplicit"))
            }
            val decoded = readExplicitFlag(sim::containsKey, sim::getBoolean, "isExplicit")
            assertEquals("songBundle round-trip failed for $expected", expected, decoded)
        }
    }

    @Test
    fun mediaItemExtrasRoundTripPreservesNullTrueAndFalse() {
        for (expected in listOf(null, true, false)) {
            val entries = mediaItemExtraEntries(songWithExplicit(expected), offlineUri = null)
            val sim = AndroidBundleSimulator(entries)
            if (expected == null) {
                assertFalse("null isExplicit must be omitted from MediaItem extras", sim.containsKey(EXTRA_EXPLICIT))
            } else {
                assertTrue(sim.containsKey(EXTRA_EXPLICIT))
            }
            val decoded = readExplicitFlag(sim::containsKey, sim::getBoolean, EXTRA_EXPLICIT)
            assertEquals("MediaItem extras round-trip failed for $expected", expected, decoded)
        }
    }

    @Test
    fun legacyNullBundleEntryStillDecodesAsNullRatherThanFalse() {
        // Reproduces the old `bundleOf(EXTRA_EXPLICIT to null)` layout where containsKey is true but value is null.
        val legacySim = AndroidBundleSimulator(listOf(EXTRA_EXPLICIT to null))
        assertTrue(legacySim.containsKey(EXTRA_EXPLICIT))
        assertNull(readExplicitFlag(legacySim::containsKey, legacySim::getBoolean, EXTRA_EXPLICIT))
    }

    @Test
    fun roundTrippedUnknownSongStillMatchesExplicitLosslessRecording() {
        val original = songWithExplicit(null)
        val sim = AndroidBundleSimulator(mediaItemExtraEntries(original, offlineUri = null))
        val roundTripped = original.copy(
            isExplicit = readExplicitFlag(sim::containsKey, sim::getBoolean, EXTRA_EXPLICIT),
        )
        assertNull(roundTripped.isExplicit)

        val explicitLossless = Song(
            videoId = "tidal-1",
            title = "For A Reason",
            artist = "Karan Aujla",
            thumbnailUrl = null,
            durationText = "3:00",
            sourceQuality = "LOSSLESS",
            isExplicit = true,
        )
        assertNotNull(
            "unknown explicit song must still match explicit lossless recording after bundle round-trip",
            TrackMatcher.best(listOf(explicitLossless), TrackMatcher.targetOf(roundTripped)),
        )
    }
}
