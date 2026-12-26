package com.music.bitchord.auth

import android.content.ContextWrapper
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.music.bitchord.data.web.QuietWebChromeClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** The broker's page: which answers end the check, and what may still arrive once it is taken down. */
class LosslessVerifyPageTest {
    private val errors = mutableListOf<String?>()
    private val grants = mutableListOf<String>()
    private val posted = ArrayDeque<Runnable>()
    private var host: String? = "api.zarz.moe"

    private val client = VerificationClient(
        pageHost = { host },
        onMainFrameError = { errors += it },
        onGrant = { grants += it },
        post = { posted += it },
    )

    /** Records what is done to it; [broken] calls throw, as a WebView whose renderer is gone may. */
    private class FakePage(private val broken: Set<String> = emptySet()) : WebView(ContextWrapper(null)) {
        val calls = mutableListOf<String>()
        private var client: WebViewClient = WebViewClient()

        private fun call(name: String) {
            calls += name
            if (name in broken) throw IllegalStateException(name)
        }

        override fun getWebViewClient() = client
        override fun setWebViewClient(client: WebViewClient) { this.client = client }
        override fun setWebChromeClient(client: WebChromeClient?) = Unit
        override fun removeJavascriptInterface(name: String) = call("remove $name")
        override fun stopLoading() = call("stop")
        override fun onPause() = call("pause")
        override fun loadUrl(url: String) = call("load $url")
        override fun destroy() = call("destroy")
    }

    private val page = FakePage().apply { webViewClient = client }

    private val goneDetail = object : RenderProcessGoneDetail() {
        override fun didCrash() = false
        override fun rendererPriorityAtExit() = 0
    }

    /** The SDK hides these constructors. */
    private inline fun <reified T : Any> hidden(): T {
        val constructor = T::class.java.declaredConstructors.first().apply { isAccessible = true }
        return constructor.newInstance(*arrayOfNulls(constructor.parameterCount)) as T
    }

    private fun httpError(status: Int, headers: Map<String, String> = emptyMap(), mainFrame: Boolean = true) {
        val request = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(WebResourceRequest::class.java)) { _, method, _ ->
            if (method.name == "isForMainFrame") mainFrame else null
        } as WebResourceRequest
        val response = object : WebResourceResponse("text/html", "utf-8", null) {
            override fun getStatusCode() = status
            override fun getResponseHeaders() = headers
        }
        client.onReceivedHttpError(page, request, response)
    }

    private fun drain() { while (posted.isNotEmpty()) posted.removeFirst().run() }

    @Test
    fun `a Cloudflare challenge is left to run whatever its status`() {
        httpError(403)
        httpError(503)
        httpError(429, mapOf("CF-Mitigated" to "challenge"))
        assertEquals(emptyList<String?>(), errors)

        client.onBridgeMessage("gr_solved")
        drain()
        assertEquals(listOf("gr_solved"), grants)
    }

    @Test
    fun `an answer that is no challenge ends the check`() {
        listOf(400, 404, 410, 500).forEach { httpError(it) }
        assertEquals(listOf<String?>("HTTP 400", "HTTP 404", "HTTP 410", "HTTP 500"), errors)
        httpError(404, mainFrame = false)
        assertEquals("a missing image is not the page", 4, errors.size)
    }

    @Test
    fun `only the broker's own page hands over a grant, once`() {
        host = "example.invalid"
        client.onBridgeMessage("gr_other")
        drain()
        assertTrue(grants.isEmpty())
        host = "API.zarz.moe"
        repeat(2) { client.onBridgeMessage("gr_1") }
        drain()
        assertEquals(listOf("gr_1"), grants)
    }

    @Test
    fun `nothing the page says is heard once it is taken down`() {
        client.onBridgeMessage("gr_queued")
        page.closeVerification()
        host = null.also { client.onBridgeMessage("gr_late") }
        host = "api.zarz.moe"
        drain()
        httpError(410)
        assertTrue("still handled, or the app would die with it", client.onRenderProcessGone(page, goneDetail))
        assertEquals(emptyList<String>(), grants)
        assertEquals(emptyList<String?>(), errors)
    }

    @Test
    fun `a page is emptied before it is destroyed and its client let go`() {
        page.closeVerification()
        assertEquals(listOf("remove MornyeGrant", "stop", "pause", "load about:blank", "destroy"), page.calls)
        assertNotSame(client, page.webViewClient)
        assertTrue("a renderer lost meanwhile is still handled", page.webViewClient.onRenderProcessGone(page, goneDetail))
    }

    @Test
    fun `a page whose renderer is gone is still destroyed, and never throws`() {
        assertTrue(client.onRenderProcessGone(page, goneDetail))
        assertEquals("the check ends", listOf<String?>(null), errors)
        val broken = FakePage(setOf("remove MornyeGrant", "stop", "pause", "load about:blank", "destroy"))
        broken.webViewClient = client
        broken.closeVerification()
        assertEquals("destroy", broken.calls.last())
    }

    @Test
    fun `a page in no window has its dialogs turned away, one on screen keeps them`() {
        val unseen = QuietWebChromeClient(inWindow = false)
        assertTrue(unseen.onJsAlert(page, "", "", hidden<JsResult>()))
        assertTrue(unseen.onJsConfirm(page, "", "", hidden<JsResult>()))
        assertTrue(unseen.onJsPrompt(page, "", "", "", hidden<JsPromptResult>()))
        assertFalse(QuietWebChromeClient().onJsConfirm(page, "", "", hidden<JsResult>()))
    }
}
