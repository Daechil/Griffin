package com.music.bitchord.data.innertube

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** KO: a shared link and a radio tell a music video from a song in whatever language YouTube answers. */
class WatchQueueVideoTest {

    /** One queue row as `next` sends it: 16:9 art for a video, square for a song with an album. */
    private fun row(type: String?, vararg byline: String, album: Boolean = false): String {
        val runs = byline.withIndex().joinToString(""", { "text": " • " }, """) { (at, text) ->
            val link = if (album && at == 1) {
                """, "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_album", "browseEndpointContextSupportedConfigs": {
                  "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" } } } }"""
            } else {
                ""
            }
            """{ "text": "$text"$link }"""
        }
        val config = type?.let {
            """, "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_$it" } }"""
        }.orEmpty()
        val (width, height) = if (album) 544 to 544 else 853 to 479
        return """{ "playlistPanelVideoRenderer": {
          "videoId": "id", "title": { "runs": [ { "text": "Song" } ] }, "longBylineText": { "runs": [ $runs ] },
          "thumbnail": { "thumbnails": [ { "url": "https://example.test/x.jpg", "width": $width, "height": $height } ] },
          "navigationEndpoint": { "watchEndpoint": { "videoId": "id"$config } }
        } }"""
    }

    private fun isVideo(row: String): Boolean =
        InnertubeParser.parseWatchQueue(Json.parseToJsonElement("""{ "contents": [ $row ] }""")).single().isVideo

    /** A billion views, as YouTube Music writes it in each language the app comes in. */
    private val views = listOf(
        "조회수 10억회", "조회수 1.2억회", "1B views", "1.2B views", "10億回視聴", "10亿次观看", "觀看次數：10億次", "收看次數：1B 次",
        "1097\u00a0M de visualizaciones", "1\u00a0Md de vues", "1\u00a0Mrd. Aufrufe", "1\u00a0Mld visualizzazioni",
        "1\u00a0bi de visualizações", "1\u00a0млрд просмотров", "1\u00a0अ॰ व्यू", "1\u00a0M x ditonton", "1\u00a0mld wyświetleń",
        "\u202b1B\u200f\u202c צפיות", "การดู 1 พันล้าน ครั้ง", "1\u00a0T lượt xem", "1\u00a0Mr görüntüleme", "1\u00a0md visningar",
        "\u200f1\u00a0میلیارد بازدید",
    )

    @Test
    fun aMusicVideoIsOneInEveryLanguage() {
        assertEquals(emptyList(), views.filterNot { isVideo(row("OMV", "Artist", it, "11M likes")) })
        assertEquals(emptyList(), views.filterNot { isVideo(row("UGC", "Artist", it)) })
    }

    @Test
    fun aRowWithoutATypeIsToldByItsViews() =
        assertEquals(emptyList(), views.filterNot { isVideo(row(null, "Artist", it, "11M likes")) })

    @Test
    fun aSongIsNoVideoInAnyLanguage() {
        listOf("ATV", null).forEach { type ->
            listOf("2023년", "2023", "재생 1.2억회", "1.2B plays").forEach {
                assertFalse(isVideo(row(type, "Artist", "Album", it, album = true)), "$type $it")
            }
            // An album by that name is not a count of them.
            assertFalse(isVideo(row(type, "Artist", "Views", "2016", album = true)), "$type")
        }
    }

    @Test
    fun theTypeIsTrustedOverTheByline() {
        assertFalse(isVideo(row("ATV", "Artist", "조회수 1.2억회")))
        assertFalse(isVideo(row("ATV", "Artist", "1.2B views")))
        assertTrue(isVideo(row("OMV", "Artist")))
    }
}
