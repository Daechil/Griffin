package com.music.bitchord.data.innertube

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.WatchTarget
import com.music.bitchord.playback.QueueBuilder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebRadioFallbackTest {

    private fun loadFixture(name: String): JsonObject {
        val stream = requireNotNull(javaClass.getResourceAsStream("/innertube/$name")) {
            "missing test fixture /innertube/$name"
        }
        return Json.parseToJsonElement(stream.bufferedReader().use { it.readText() }).jsonObject
    }

    @Test
    fun parseWebWatchQueue_readsSimpleTextStripsTopicAndSeparatesExplicitMvs() {
        val web = loadFixture("next-web-radio-trimmed.json")
        val parsed = InnertubeParser.parseWebWatchQueue(web)

        assertEquals(6, parsed.size)

        val seed = parsed[0]
        assertEquals("dEfl-ObuapA", seed.videoId)
        assertEquals("Dramaturgy", seed.title)
        assertEquals("Eve", seed.artist)
        assertEquals("3:59", seed.durationText)
        assertNull(seed.albumId)
        assertNull(seed.albumName)
        assertNull(seed.isExplicit)
        assertFalse(seed.isVideo)

        val topic = parsed.first { it.videoId == "rSyJ8U-e4v8" }
        assertEquals("ライオン", topic.title)
        assertEquals("Walkure", topic.artist)
        assertEquals("5:06", topic.durationText)
        assertFalse(topic.isVideo)

        val mvIds = parsed.filter { it.isVideo }.map { it.videoId }
        assertEquals(listOf("ulfY8WQE_HE", "kagoEGKHZvU", "dy90tA3TT1c"), mvIds)

        val audioQueue = QueueBuilder.extend(listOf(seed), parsed, limit = 10, preferVideos = false)
        assertEquals(listOf("WFRB9zl8tS8", "rSyJ8U-e4v8"), audioQueue.map { it.videoId })

        val videoQueue = QueueBuilder.extend(listOf(seed), parsed, limit = 10, preferVideos = true)
        assertEquals(listOf("ulfY8WQE_HE", "kagoEGKHZvU", "dy90tA3TT1c"), videoQueue.map { it.videoId })
    }

    @Test
    fun parseWebWatchQueue_dropsLiveAndUnplayableRows() {
        val payload = Json.parseToJsonElement(
            """
            {
              "contents": {
                "twoColumnWatchNextResults": {
                  "playlist": {
                    "playlist": {
                      "contents": [
                        {
                          "playlistPanelVideoRenderer": {
                            "videoId": "ok1",
                            "title": { "simpleText": "Keep Me" },
                            "longBylineText": { "runs": [{ "text": "Artist - Topic" }] },
                            "lengthText": { "simpleText": "3:12" },
                            "thumbnailOverlays": [{ "thumbnailOverlayTimeStatusRenderer": { "style": "DEFAULT" } }]
                          }
                        },
                        {
                          "playlistPanelVideoRenderer": {
                            "videoId": "liveOverlay",
                            "title": { "simpleText": "24/7 Lofi Stream" },
                            "longBylineText": { "runs": [{ "text": "Radio" }] },
                            "thumbnailOverlays": [{ "thumbnailOverlayTimeStatusRenderer": { "style": "LIVE" } }]
                          }
                        },
                        {
                          "playlistPanelVideoRenderer": {
                            "videoId": "liveBadge",
                            "title": { "simpleText": "Live Concert" },
                            "longBylineText": { "runs": [{ "text": "Band" }] },
                            "badges": [{ "metadataBadgeRenderer": { "style": "BADGE_STYLE_TYPE_LIVE_NOW", "label": "LIVE" } }]
                          }
                        },
                        {
                          "playlistPanelVideoRenderer": {
                            "videoId": "dead1",
                            "title": { "simpleText": "Deleted video" },
                            "longBylineText": { "runs": [{ "text": "Someone" }] },
                            "unplayableText": { "simpleText": "Video unavailable" }
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = InnertubeParser.parseWebWatchQueue(payload)
        assertEquals(listOf("ok1"), parsed.map { it.videoId })
        assertEquals("Artist", parsed.single().artist)
    }

    @Test
    fun radioWithWebFallback_callsWebOnceOnlyWhenMusicHasSeedAlone() = runBlocking {
        val seedOnly = loadFixture("next-music-seed-only.json")
        val web = loadFixture("next-web-radio-trimmed.json")
        var webCalls = 0

        val result = YtMusicRepository.radioWithWebFallback(
            videoId = "gPdua5JqBgw",
            preferVideo = false,
            fetchMusic = { seedOnly },
            fetchWeb = {
                webCalls++
                web
            },
        )

        assertEquals(1, webCalls)
        assertTrue(result.any { it.videoId != "gPdua5JqBgw" })
        assertEquals(6, result.size)
    }

    @Test
    fun radioWithWebFallback_skipsWebWhenMusicAlreadyReturnedTracks() = runBlocking {
        val withRelated = Json.parseToJsonElement(
            """
            {
              "contents": [{
                "playlistPanelRenderer": {
                  "contents": [
                    { "playlistPanelVideoRenderer": { "videoId": "seed1", "title": { "runs": [{ "text": "Seed" }] }, "longBylineText": { "runs": [{ "text": "A" }] } } },
                    { "playlistPanelVideoRenderer": { "videoId": "next1", "title": { "runs": [{ "text": "Next" }] }, "longBylineText": { "runs": [{ "text": "B" }] } } }
                  ]
                }
              }]
            }
            """.trimIndent(),
        ).jsonObject
        var webCalls = 0

        val result = YtMusicRepository.radioWithWebFallback(
            videoId = "seed1",
            preferVideo = false,
            fetchMusic = { withRelated },
            fetchWeb = {
                webCalls++
                loadFixture("next-web-radio-trimmed.json")
            },
        )

        assertEquals(0, webCalls)
        assertEquals(listOf("seed1", "next1"), result.map { it.videoId })
    }

    @Test
    fun radioWithWebFallback_returnsOriginalWhenWebFailsOrIsEmpty() = runBlocking {
        val seedOnly = loadFixture("next-music-seed-only.json")
        var webCalls = 0

        val onError = YtMusicRepository.radioWithWebFallback(
            videoId = "gPdua5JqBgw",
            preferVideo = false,
            fetchMusic = { seedOnly },
            fetchWeb = {
                webCalls++
                error("web down")
            },
        )

        assertEquals(1, webCalls)
        assertEquals(listOf("gPdua5JqBgw"), onError.map { it.videoId })
    }

    @Test
    fun watchQueueWithWebFallback_fallsBackOnlyForRdamvmAndKeepsAudioFilter() = runBlocking {
        val seedOnly = loadFixture("next-music-seed-only.json")
        val web = loadFixture("next-web-radio-trimmed.json")
        var webCalls = 0

        val rdamvm = YtMusicRepository.watchQueueWithWebFallback(
            target = WatchTarget(playlistId = "RDAMVMgPdua5JqBgw", videoId = "gPdua5JqBgw"),
            fetchMusic = { seedOnly },
            fetchWeb = {
                webCalls++
                web
            },
        )
        assertEquals(1, webCalls)
        // Explicit MV rows are filtered out by watchQueue's audio-only filter.
        assertEquals(listOf("dEfl-ObuapA", "WFRB9zl8tS8", "rSyJ8U-e4v8"), rdamvm.map { it.videoId })

        val nonRdamvm = YtMusicRepository.watchQueueWithWebFallback(
            target = WatchTarget(playlistId = "RDCLAK5uy_abc", videoId = "gPdua5JqBgw"),
            fetchMusic = { seedOnly },
            fetchWeb = {
                webCalls++
                web
            },
        )
        assertEquals(1, webCalls)
        assertEquals(listOf("gPdua5JqBgw"), nonRdamvm.map { it.videoId })
    }
}
