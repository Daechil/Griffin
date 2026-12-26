package com.music.bitchord.data.lyrics

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The lyrics servers, answered from a test: every request the lyrics sources make
 * goes to [answer], and one it has nothing for is a 404. Their addresses are fixed
 * in the sources, so the client they share is what is swapped, until [close].
 */
internal class FakeLyricsWeb(private val answer: (HttpUrl) -> String?) : AutoCloseable {
    val asked = CopyOnWriteArrayList<HttpUrl>()

    private val lazyClient = Class.forName("com.music.bitchord.data.lyrics.LyricsHttpKt")
        .getDeclaredField("client\$delegate").apply { isAccessible = true }.get(null) as Lazy<*>
    private val real = lazyClient.value

    init {
        put(
            OkHttpClient.Builder().addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url
                    asked += url
                    val body = answer(url)
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(if (body == null) 404 else 200).message("fake")
                        .body(body.orEmpty().toResponseBody("text/plain".toMediaType())).build()
                },
            ).build(),
        )
    }

    private fun put(client: Any?) =
        lazyClient.javaClass.getDeclaredField("_value").apply { isAccessible = true }.set(lazyClient, client)

    override fun close() = put(real)
}

/** A TTML document with one line at each of [seconds]. */
internal fun ttml(vararg seconds: Int): String = seconds.joinToString(
    "", """<tt xmlns="http://www.w3.org/ns/ttml"><body><div>""", "</div></body></tt>",
) { """<p begin="${it}.000s" end="${it + 1}.000s">line $it</p>""" }
