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

    // ── P2-02: LyricsBarRow narrow-width stacked groups (LTR & RTL safe) ─────

    @Test
    fun `selectLyricsBarLayoutMode stacks button groups when width is smaller than left plus right`() {
        // L5 review example: inner width 180, left 126, right 84 -> 180 < 210 -> STACKED_GROUPS
        assertEquals(
            LyricsBarLayoutMode.STACKED_GROUPS,
            selectLyricsBarLayoutMode(maxWidthPx = 180, leftWidthPx = 126, rightWidthPx = 84, minStatusWidthPx = 150),
        )
        // Exact sum (210) fits both groups on one button row above status -> TWO_ROWS
        assertEquals(
            LyricsBarLayoutMode.TWO_ROWS,
            selectLyricsBarLayoutMode(maxWidthPx = 210, leftWidthPx = 126, rightWidthPx = 84, minStatusWidthPx = 150),
        )
        // Single-sided group never needs stacking even when narrower than status threshold
        assertEquals(
            LyricsBarLayoutMode.TWO_ROWS,
            selectLyricsBarLayoutMode(maxWidthPx = 140, leftWidthPx = 0, rightWidthPx = 84, minStatusWidthPx = 150),
        )
        // Spacious width -> SINGLE_ROW
        assertEquals(
            LyricsBarLayoutMode.SINGLE_ROW,
            selectLyricsBarLayoutMode(maxWidthPx = 360, leftWidthPx = 126, rightWidthPx = 84, minStatusWidthPx = 150),
        )
    }

    // ── P1-02 & P2-01: Karaoke popup placement and fold-state session rule ───

    @Test
    fun `computeKaraokePopupPlacement picks roomier side and caps height on short landscape windows`() {
        // L5 review example: window 260, anchor 194..228, gap 10, popup 210
        // Above has 184, below has 22 -> must stay above and cap availableHeightPx to 184 (never off-screen below)
        val tightAbove = computeKaraokePopupPlacement(
            anchorTop = 194,
            anchorBottom = 228,
            windowHeight = 260,
            popupHeight = 210,
            preferredHeightPx = 210,
            gap = 10,
        )
        assertTrue(tightAbove.placeAbove)
        assertEquals(184, tightAbove.availableHeightPx)
        assertEquals(0, tightAbove.y)

        // Anchor near top of short window: above 20, below 186 -> picks below and caps to 186
        val tightBelow = computeKaraokePopupPlacement(
            anchorTop = 30,
            anchorBottom = 64,
            windowHeight = 260,
            popupHeight = 210,
            preferredHeightPx = 210,
            gap = 10,
        )
        assertFalse(tightBelow.placeAbove)
        assertEquals(186, tightBelow.availableHeightPx)
        assertEquals(74, tightBelow.y)

        // Above fits preferred height -> prefers above
        val normalAbove = computeKaraokePopupPlacement(
            anchorTop = 600,
            anchorBottom = 634,
            windowHeight = 900,
            popupHeight = 210,
            preferredHeightPx = 210,
            gap = 10,
        )
        assertTrue(normalAbove.placeAbove)
        assertEquals(590, normalAbove.availableHeightPx)
        assertEquals(380, normalAbove.y)

        // Only below fits preferred height -> flips below even if constrained popupHeight was smaller
        val roomierBelow = computeKaraokePopupPlacement(
            anchorTop = 100,
            anchorBottom = 134,
            windowHeight = 400,
            popupHeight = 80,
            preferredHeightPx = 210,
            gap = 10,
        )
        assertFalse(roomierBelow.placeAbove)
        assertEquals(256, roomierBelow.availableHeightPx)
        assertEquals(144, roomierBelow.y)
    }

    @Test
    fun `nextKaraokeStemsExpanded resets to expanded only on false to true transition`() {
        // Off -> On always expands
        assertTrue(nextKaraokeStemsExpanded(currentExpanded = false, previousOn = false, currentOn = true))
        // Staying On preserves collapsed state (e.g. after 5s deck hide or rotation)
        assertFalse(nextKaraokeStemsExpanded(currentExpanded = false, previousOn = true, currentOn = true))
        // Staying On preserves expanded state
        assertTrue(nextKaraokeStemsExpanded(currentExpanded = true, previousOn = true, currentOn = true))
        // Turning Off does not unexpectedly flip fold state before next turn-on
        assertFalse(nextKaraokeStemsExpanded(currentExpanded = false, previousOn = true, currentOn = false))
    }

    // ── P2-05: Cast blank-name consistency between output icon and caption ───

    @Test
    fun `blank Cast connectedName keeps Cast priority and falls back to Cast label`() {
        val blankCast = CastUi(supported = true, connectedName = "   ")
        val watch = WatchOutputUi(available = true, name = "Galaxy Watch", active = true)

        assertTrue(isCastOutputConnected(blankCast))
        assertEquals(DEFAULT_CAST_OUTPUT_NAME, castOutputDisplayName(blankCast))
        assertEquals(
            ActiveOutputSource.CAST,
            selectActiveOutputSource(cast = blankCast, watch = watch, hasActiveConnect = true),
        )
        assertEquals(
            DEFAULT_CAST_OUTPUT_NAME,
            resolveActiveOutputCaption(
                cast = blankCast,
                watch = watch,
                activeConnectName = "Living Room PC",
                localLabel = "This phone",
            ),
        )
    }

    @Test
    fun `output source resolution trims named Cast and falls through when Cast is null`() {
        val namedCast = CastUi(supported = true, connectedName = "  Living Room TV  ")
        val noCast = CastUi(supported = true, connectedName = null)
        val activeWatch = WatchOutputUi(available = true, name = "  ", active = true)
        val inactiveWatch = WatchOutputUi(available = true, name = "Watch", active = false)

        assertEquals("Living Room TV", castOutputDisplayName(namedCast))
        assertFalse(isCastOutputConnected(noCast))
        assertNull(castOutputDisplayName(noCast))

        assertEquals(
            ActiveOutputSource.WATCH,
            selectActiveOutputSource(cast = noCast, watch = activeWatch, hasActiveConnect = true),
        )
        assertEquals(
            "Watch",
            resolveActiveOutputCaption(
                cast = noCast,
                watch = activeWatch,
                activeConnectName = "Desktop",
                localLabel = "This phone",
                defaultWatchName = "Watch",
            ),
        )
        assertEquals(
            ActiveOutputSource.CONNECT,
            selectActiveOutputSource(cast = noCast, watch = inactiveWatch, hasActiveConnect = true),
        )
        assertEquals(
            "Desktop",
            resolveActiveOutputCaption(
                cast = noCast,
                watch = inactiveWatch,
                activeConnectName = "Desktop",
                localLabel = "This phone",
            ),
        )
        assertEquals(
            ActiveOutputSource.LOCAL,
            selectActiveOutputSource(cast = noCast, watch = inactiveWatch, hasActiveConnect = false),
        )
        assertEquals(
            "This phone",
            resolveActiveOutputCaption(
                cast = noCast,
                watch = inactiveWatch,
                activeConnectName = null,
                localLabel = "This phone",
            ),
        )
    }
}
