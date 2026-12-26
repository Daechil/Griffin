package com.music.bitchord.data.web

import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebView

/**
 * A [WebChromeClient] that keeps a page's `console` output out of logcat.
 *
 * Unless the client reports a console message handled, WebView writes it to
 * logcat itself, as a `chromium` CONSOLE line, and R8's Log stripping cannot
 * reach that. Every WebView the app opens uses this or a subclass: what a page
 * logs is either recorded where Copy Log reads it, or nowhere.
 *
 * A page that is not [inWindow] also has its alert, confirm and prompt cancelled:
 * there is no window to show them in, and nobody to answer.
 */
internal open class QuietWebChromeClient(private val inWindow: Boolean = true) : WebChromeClient() {
    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean = true

    override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean = turnAway(result)

    override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean = turnAway(result)

    override fun onJsPrompt(
        view: WebView,
        url: String,
        message: String,
        defaultValue: String,
        result: JsPromptResult,
    ): Boolean = turnAway(result)

    /** False leaves the dialog to WebView. */
    private fun turnAway(result: JsResult): Boolean {
        if (!inWindow) result.cancel()
        return !inWindow
    }
}
