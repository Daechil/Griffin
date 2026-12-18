package com.music.bitchord.ui.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure layout & badge rules for the player controls, lyrics toolbar, and queue
 * section heading actions.
 */
class PlayerUiLayoutRulesTest {

    // ── U3: Queue badge single-priority selection (all 12 combinations) ──────

    @Test
    fun `selectQueueBadge covers every combination with RepeatOne over Shuffle over RepeatAll over Autoplay`() {
        val repeatModes = listOf(RepeatModes.OFF, RepeatModes.ONE, RepeatModes.ALL)
        val booleans = listOf(false, true)
        var checked = 0
        for (repeat in repeatModes) {
            for (shuffle in booleans) {
                for (autoplay in booleans) {
                    checked++
                    val expected = when {
                        repeat == RepeatModes.ONE -> QueueBadgeKind.REPEAT_ONE
                        shuffle -> QueueBadgeKind.SHUFFLE
                        repeat == RepeatModes.ALL -> QueueBadgeKind.REPEAT_ALL
                        autoplay -> QueueBadgeKind.AUTOPLAY
                        else -> null
                    }
                    assertEquals(
                        expected,
                        selectQueueBadge(repeat, shuffle, autoplay),
                        "repeat=$repeat shuffle=$shuffle autoplay=$autoplay",
                    )
                }
            }
        }
        assertEquals(12, checked)
    }

    @Test
    fun `selectQueueBadge returns null only when all modes are off`() {
        assertNull(selectQueueBadge(RepeatModes.OFF, shuffleEnabled = false, autoplayEnabled = false))
        assertEquals(
            QueueBadgeKind.AUTOPLAY,
            selectQueueBadge(RepeatModes.OFF, shuffleEnabled = false, autoplayEnabled = true),
        )
        assertEquals(
            QueueBadgeKind.SHUFFLE,
            selectQueueBadge(RepeatModes.ALL, shuffleEnabled = true, autoplayEnabled = true),
        )
        assertEquals(
            QueueBadgeKind.REPEAT_ONE,
            selectQueueBadge(RepeatModes.ONE, shuffleEnabled = true, autoplayEnabled = true),
        )
    }

    // ── U1: LyricsBarRow responsive 1-row / 2-row branching ──────────────────

    @Test
    fun `lyricsBarUsesSingleRow keeps one row when status has at least minStatusWidth`() {
        // Portrait 360dp (inner 300dp): 2 toggles (42 + 42) + 150 = 234 <= 300 -> 1 row
        assertTrue(lyricsBarUsesSingleRow(maxWidthPx = 300, leftWidthPx = 42, rightWidthPx = 42, minStatusWidthPx = 150))
        // Portrait 412dp (inner 352dp): 4 toggles (84 + 84) + 150 = 318 <= 352 -> 1 row
        assertTrue(lyricsBarUsesSingleRow(maxWidthPx = 352, leftWidthPx = 84, rightWidthPx = 84, minStatusWidthPx = 150))
        // Landscape 914dp / tablet (inner 400dp): 5 toggles (126 + 84) + 150 = 360 <= 400 -> 1 row
        assertTrue(lyricsBarUsesSingleRow(maxWidthPx = 400, leftWidthPx = 126, rightWidthPx = 84, minStatusWidthPx = 150))
        // Exact boundary -> 1 row
        assertTrue(lyricsBarUsesSingleRow(maxWidthPx = 360, leftWidthPx = 126, rightWidthPx = 84, minStatusWidthPx = 150))
        // Empty sides always stay single row
        assertTrue(lyricsBarUsesSingleRow(maxWidthPx = 120, leftWidthPx = 0, rightWidthPx = 0, minStatusWidthPx = 150))
    }

    @Test
    fun `lyricsBarUsesSingleRow splits into two rows when 5 toggles crowd narrow widths`() {
        // Portrait 360dp (inner 300dp): 5 toggles (126 + 84) + 150 = 360 > 300 -> 2 rows
        assertFalse(lyricsBarUsesSingleRow(maxWidthPx = 300, leftWidthPx = 126, rightWidthPx = 84, minStatusWidthPx = 150))
        // Portrait 412dp (inner 352dp): 5 toggles (126 + 84) + 150 = 360 > 352 -> 2 rows
        assertFalse(lyricsBarUsesSingleRow(maxWidthPx = 352, leftWidthPx = 126, rightWidthPx = 84, minStatusWidthPx = 150))
        // Landscape 560dp (inner 220dp): 5 toggles -> 2 rows
        assertFalse(lyricsBarUsesSingleRow(maxWidthPx = 220, leftWidthPx = 126, rightWidthPx = 84, minStatusWidthPx = 150))
        // One pixel below boundary -> 2 rows
        assertFalse(lyricsBarUsesSingleRow(maxWidthPx = 359, leftWidthPx = 126, rightWidthPx = 84, minStatusWidthPx = 150))
    }

    // ── B3: Queue heading tidy button compaction ─────────────────────────────

    @Test
    fun `selectQueueTidyStyle protects queue title on narrow and crowded headers`() {
        // 560dp landscape with 3-4 actions -> compact icon button
        assertEquals(QueueTidyStyle.ICON, selectQueueTidyStyle(visibleActionCount = 4, availableWidthDp = 220f))
        assertEquals(QueueTidyStyle.ICON, selectQueueTidyStyle(visibleActionCount = 3, availableWidthDp = 260f))
        // 360dp and 412dp portrait with 3-4 actions -> short label ("정리")
        assertEquals(QueueTidyStyle.SHORT_LABEL, selectQueueTidyStyle(visibleActionCount = 4, availableWidthDp = 300f))
        assertEquals(QueueTidyStyle.SHORT_LABEL, selectQueueTidyStyle(visibleActionCount = 4, availableWidthDp = 352f))
        // Narrow portrait even with 2 actions -> short label
        assertEquals(QueueTidyStyle.SHORT_LABEL, selectQueueTidyStyle(visibleActionCount = 2, availableWidthDp = 300f))
        // Spacious width with 1-2 actions -> full label ("겹친 곡 정리")
        assertEquals(QueueTidyStyle.FULL_LABEL, selectQueueTidyStyle(visibleActionCount = 2, availableWidthDp = 360f))
        assertEquals(QueueTidyStyle.FULL_LABEL, selectQueueTidyStyle(visibleActionCount = 1, availableWidthDp = 420f))
    }
}
