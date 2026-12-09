package com.music.bitchord.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/**
 * Replaces the currently playing item with another rendition of the same track
 * without moving playback onto a neighbour under [Player.REPEAT_MODE_ONE].
 *
 * Selecting the new item before removing the old one keeps Media3's repeat-one
 * anchor on this track instead of letting an in-place [Player.replaceMediaItem]
 * jump elsewhere in the playlist.
 */
internal fun Player.replaceCurrentRendition(replacement: MediaItem, positionMs: Long): Boolean {
    if (currentMediaItem?.mediaId != replacement.mediaId || isPlayingAd) return false
    val originalIndex = currentMediaItemIndex
    if (originalIndex !in 0 until mediaItemCount) return false
    val replacementIndex = originalIndex + 1
    addMediaItem(replacementIndex, replacement)
    seekTo(replacementIndex, positionMs.coerceAtLeast(0L))
    if (currentMediaItemIndex != replacementIndex) {
        removeMediaItem(replacementIndex)
        return false
    }
    removeMediaItem(originalIndex)
    return true
}
