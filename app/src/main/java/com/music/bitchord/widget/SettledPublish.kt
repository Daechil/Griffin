package com.music.bitchord.widget

/**
 * One publish held back until the session player has caught up with the player behind it.
 *
 * The session player takes a play or pause in only in its own onEvents, after the callback that announces
 * it: read from there, it answers with the state from before, and the widget drew the button the wrong way
 * round. Main thread.
 */
internal class SettledPublish(
    private val post: (Runnable) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val publish: () -> Unit,
) {
    private val posted = Runnable { publish() }

    /** Publish on the next turn of the looper, once however often it is asked. */
    fun soon() {
        drop()
        post(posted)
    }

    /** Another publish was made, or the service is going: the one held back would only repeat or undo it. */
    fun drop() = cancel(posted)
}
