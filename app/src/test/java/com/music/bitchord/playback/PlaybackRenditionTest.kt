package com.music.bitchord.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class PlaybackRenditionTest {

    private class FakeQueue(
        val items: MutableList<MediaItem>,
        var index: Int,
        var positionMs: Long = 0L,
        val playingAd: Boolean = false,
        val rejectSeek: Boolean = false,
    ) {
        val player: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getCurrentMediaItem" -> items.getOrNull(index)
                "getCurrentMediaItemIndex" -> index
                "getMediaItemCount" -> items.size
                "isPlayingAd" -> playingAd
                "addMediaItem" -> {
                    if (args?.size == 2) {
                        val at = args[0] as Int
                        val media = args[1] as MediaItem
                        items.add(at, media)
                        if (at <= index) index++
                    }
                    null
                }
                "seekTo" -> {
                    if (args?.size == 2 && !rejectSeek) {
                        index = args[0] as Int
                        positionMs = args[1] as Long
                    }
                    null
                }
                "removeMediaItem" -> {
                    val at = args[0] as Int
                    items.removeAt(at)
                    if (at < index) index--
                    null
                }
                else -> null
            }
        } as Player
    }

    private fun item(id: String) = MediaItem.Builder().setMediaId(id).build()

    @Test
    fun selectsReplacementBeforeRemovingOriginalInMiddleOfQueue() {
        val prev = item("prev")
        val cur = item("cur")
        val next = item("next")
        val fake = FakeQueue(
            items = mutableListOf(prev, cur, next),
            index = 1,
        )
        val replacement = item("cur")

        assertTrue(fake.player.replaceCurrentRendition(replacement, 42_500L))
        assertEquals(listOf("prev", "cur", "next"), fake.items.map { it.mediaId })
        assertSame(prev, fake.items[0])
        assertSame(replacement, fake.items[1])
        assertSame(next, fake.items[2])
        assertEquals(1, fake.index)
        assertEquals(42_500L, fake.positionMs)
    }

    @Test
    fun clampsNegativeSeekPositionToZero() {
        val fake = FakeQueue(items = mutableListOf(item("cur")), index = 0)
        val replacement = item("cur")

        assertTrue(fake.player.replaceCurrentRendition(replacement, -250L))
        assertSame(replacement, fake.items.single())
        assertEquals(0L, fake.positionMs)
        assertEquals(0, fake.index)
    }

    @Test
    fun rejectsMismatchedMediaIdOrAdWithoutMutatingQueue() {
        val original = item("cur")
        val fake = FakeQueue(items = mutableListOf(original), index = 0)
        assertFalse(fake.player.replaceCurrentRendition(item("other"), 1_000L))
        assertSame(original, fake.items.single())

        val adOriginal = item("cur")
        val adFake = FakeQueue(
            items = mutableListOf(adOriginal),
            index = 0,
            playingAd = true,
        )
        assertFalse(adFake.player.replaceCurrentRendition(item("cur"), 1_000L))
        assertSame(adOriginal, adFake.items.single())
    }

    @Test
    fun cleansUpReplacementWhenSeekDoesNotMoveCurrentIndex() {
        val prev = item("prev")
        val cur = item("cur")
        val fake = FakeQueue(
            items = mutableListOf(prev, cur),
            index = 1,
            rejectSeek = true,
        )
        assertFalse(fake.player.replaceCurrentRendition(item("cur"), 5_000L))
        assertEquals(2, fake.items.size)
        assertSame(prev, fake.items[0])
        assertSame(cur, fake.items[1])
        assertEquals(1, fake.index)
    }
}
