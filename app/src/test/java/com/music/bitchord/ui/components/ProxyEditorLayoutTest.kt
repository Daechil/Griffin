package com.music.bitchord.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyEditorLayoutTest {

    @Test
    fun pinsActionsOnNormalPortraitHeight() {
        assertTrue(shouldPinProxyActions(availableCardHeightDp = 760f))
        assertTrue(shouldPinProxyActions(availableCardHeightDp = 480f))
        assertTrue(shouldPinProxyActions(availableCardHeightDp = 356f))
    }

    @Test
    fun unpinsActionsIntoSingleScrollWhenImeOrLandscapeLeavesTooLittleRoom() {
        // L5 review example: 180dp available with IME open in landscape
        assertFalse(shouldPinProxyActions(availableCardHeightDp = 180f))
        assertFalse(shouldPinProxyActions(availableCardHeightDp = 280f))
        assertFalse(shouldPinProxyActions(availableCardHeightDp = 355f))
    }
}
