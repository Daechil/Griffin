package com.music.bitchord.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread

/**
 * A store read off the main thread: a launch doesn't wait for it, and whoever needs it before it is in does.
 * What was never begun (a unit test) holds nobody up.
 */
internal class StoreGate {
    private class Load {
        val done = CompletableDeferred<Unit>()

        @Volatile
        var reader: Thread? = null
    }

    @Volatile
    private var load: Load? = null

    /** Runs [read] on a thread of its own, which passes the gate itself. Returns at once. */
    fun load(name: String, read: () -> Unit) {
        val next = Load()
        load = next
        thread(name = name) {
            next.reader = Thread.currentThread()
            try {
                read()
            } finally {
                next.reader = null
                next.done.complete(Unit)
            }
        }
    }

    /** Blocks until the store is in: for callers that can't suspend, and never longer than reading it here would. */
    fun await() {
        val running = load ?: return
        if (running.done.isCompleted || running.reader === Thread.currentThread()) return
        runBlocking { running.done.await() }
    }

    suspend fun ready() {
        load?.done?.await()
    }
}
