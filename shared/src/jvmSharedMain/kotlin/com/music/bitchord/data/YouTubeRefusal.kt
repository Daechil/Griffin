package com.music.bitchord.data

import io.ktor.client.plugins.ResponseException

/** KO: what a failed YouTube Music request was answered with. */
internal object YouTubeRefusal {
    private val STATUS = Regex("(?:HTTP|invalid:)\\s*(\\d{3})\\b")
    private val BLOCK_PAGE = Regex("<html|<!doctype html|/sorry/|unusual traffic|automated queries", RegexOption.IGNORE_CASE)

    /** The HTTP status behind [error], or null when there was none (no connection, an unreadable answer). */
    fun status(error: Throwable): Int? = chain(error).firstNotNullOfOrNull { cause ->
        (cause as? ResponseException)?.response?.status?.value
            ?: cause.message?.let { STATUS.find(it) }?.groupValues?.get(1)?.toIntOrNull()
    }

    /** True when Google turned this device away for asking too much, which asking again only makes worse. */
    fun isBlock(error: Throwable): Boolean = when (status(error)) {
        429 -> true
        // A 403 in JSON is the API's own (a session it no longer takes); Google's block is a web page.
        403 -> chain(error).any { cause -> cause.message?.let { BLOCK_PAGE.containsMatchIn(it) } == true }
        else -> false
    }

    private fun chain(error: Throwable) = generateSequence(error) { it.cause }.take(6)
}
