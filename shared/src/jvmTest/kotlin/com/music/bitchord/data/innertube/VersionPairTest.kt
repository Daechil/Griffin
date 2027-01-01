package com.music.bitchord.data.innertube

import com.music.bitchord.data.model.VersionTimeMap
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.lyrics.OriginalNames
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VersionPairTest {

    /** One queue row, typed as YouTube types it on the row's watch endpoint. */
    private fun panel(videoId: String, title: String, type: String, byline: String, channel: String? = null, explicit: Boolean = false): String = """
        {
          "playlistPanelVideoRenderer": {
            "videoId": "$videoId",
            "title": { "runs": [ { "text": "$title" } ] },
            ${if (explicit) """"badges": [ { "musicInlineBadgeRenderer": { "icon": { "iconType": "MUSIC_EXPLICIT_BADGE" } } } ],""" else ""}
            "longBylineText": { "runs": [
              { "text": "${byline.substringBefore(" • ")}"${if (channel == null) "" else """, "navigationEndpoint": { "browseEndpoint": {
                "browseId": "$channel", "browseEndpointContextSupportedConfigs": {
                  "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" } } } }"""} },
              { "text": " • " }, { "text": "${byline.substringAfter(" • ")}" } ] },
            "navigationEndpoint": { "watchEndpoint": {
              "videoId": "$videoId",
              "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "$type" } }
            } }
          }
        }"""

    private val video = panel("omv1", "Song (Official Video)", "MUSIC_VIDEO_TYPE_OMV", "Artist • 10M views")
    private val audio = panel("atv1", "Song", "MUSIC_VIDEO_TYPE_ATV", "Artist • Album • 2024")

    // The video opens on 12s of dialogue, then plays the song through; the
    // numbers come as strings, the way protobuf's JSON writes an int64.
    private val segments = """
        "segmentMap": { "segment": [
          { "primaryVideoStartTimeMilliseconds": "12000",
            "counterpartVideoStartTimeMilliseconds": "0",
            "durationMilliseconds": "180000" }
        ] }"""

    private fun wrapper(primary: String, counterpart: String, segmentMap: String = segments) = Json.parseToJsonElement(
        """
        { "contents": [ { "playlistPanelVideoWrapperRenderer": {
            "primaryRenderer": $primary,
            "counterpart": [ { "counterpartRenderer": $counterpart${if (segmentMap.isBlank()) "" else ",$segmentMap"} } ]
        } } ] }""",
    )

    @Test
    fun videoAsPrimary_givesTheSongAndItsMap() {
        val pair = InnertubeParser.parseVersionPair(wrapper(video, audio), "omv1", wantAudio = true)!!

        assertEquals("atv1", pair.song.videoId)
        assertFalse(pair.song.isVideo)
        assertEquals(30_000L, pair.timeMap!!.map(42_000L))
    }

    @Test
    fun trackAsCounterpart_readsTheMapBackwards() {
        // Same pair, asked about from the video's side while YouTube put the
        // song first — the map has to come back the video's way round.
        val songFirst = Json.parseToJsonElement(
            """
            { "contents": [ { "playlistPanelVideoWrapperRenderer": {
                "primaryRenderer": $audio,
                "counterpart": [ { "counterpartRenderer": $video, "segmentMap": { "segment": [
                  { "primaryVideoStartTimeMilliseconds": 0,
                    "counterpartVideoStartTimeMilliseconds": 12000,
                    "durationMilliseconds": 180000 } ] } } ]
            } } ] }""",
        )
        val pair = InnertubeParser.parseVersionPair(songFirst, "omv1", wantAudio = true)!!

        assertEquals("atv1", pair.song.videoId)
        assertEquals(30_000L, pair.timeMap!!.map(42_000L))
    }

    @Test
    fun songToVideo() {
        val pair = InnertubeParser.parseVersionPair(wrapper(video, audio), "atv1", wantAudio = false)!!

        assertEquals("omv1", pair.song.videoId)
        assertTrue(pair.song.isVideo)
        assertEquals(42_000L, pair.timeMap!!.map(30_000L))
    }

    @Test
    fun wrongKindIsNotOffered() {
        // Already the song: there is no other song to switch to.
        assertNull(InnertubeParser.parseVersionPair(wrapper(audio, video), "atv1", wantAudio = true))
    }

    @Test
    fun pairWithoutSegmentsStillPairs() {
        val pair = InnertubeParser.parseVersionPair(wrapper(video, audio, segmentMap = ""), "omv1", wantAudio = true)!!

        assertEquals("atv1", pair.song.videoId)
        assertNull(pair.timeMap)
    }

    @Test
    fun unpairedQueueGivesNothing() {
        val plain = Json.parseToJsonElement("""{ "contents": [ $video ] }""")
        assertNull(InnertubeParser.parseVersionPair(plain, "omv1", wantAudio = true))
    }

    // ---- KO: taking YouTube's pair when the two halves write the artist differently ----------

    private fun music(videoId: String, title: String, artist: String, channel: String? = null) =
        Song(videoId = videoId, title = title, artist = artist, thumbnailUrl = null, durationText = "3:46", isVideo = true, artistId = channel, isExplicit = false)

    /** What [YtMusicRepository.officialAudio] makes of [video] paired with [pair]; [english] is each row's artist in English. */
    private fun <T> paired(video: Song, pair: String, english: Map<String, String> = emptyMap(), then: suspend () -> T): T {
        val own = panel(video.videoId, video.title, "MUSIC_VIDEO_TYPE_OMV", "${video.artist} • 10M views")
        val (cookie, language) = Innertube.cookie to Innertube.appLanguage
        val (queue, names) = YtMusicRepository.versionQueue to OriginalNames.englishQueue
        try {
            Innertube.cookie = "test"
            Innertube.appLanguage = { "ko" }
            YtMusicRepository.versionQueue = { wrapper(own, pair).jsonObject }
            OriginalNames.englishQueue = { id ->
                Json.parseToJsonElement("""{ "contents": [ ${panel(id, video.title, "MUSIC_VIDEO_TYPE_ATV", "${english[id] ?: error("offline")} • Album")} ] }""").jsonObject
            }
            return runBlocking { then() }
        } finally {
            Innertube.cookie = cookie
            Innertube.appLanguage = language
            YtMusicRepository.versionQueue = queue
            OriginalNames.englishQueue = names
        }
    }

    private fun song(videoId: String, title: String, artist: String, channel: String? = null, explicit: Boolean = false) =
        panel(videoId, title, "MUSIC_VIDEO_TYPE_ATV", "$artist • Album • 2016", channel, explicit)

    @Test
    fun officialPairUnderTheArtistsEnglishName_isTaken_andAgainOnTheSecondPress() {
        val video = music("24kvideo001", "24K Magic", "브루노 마스")
        paired(video, song("24kaudio001", "24K Magic", "Bruno Mars"), mapOf("24kvideo001" to "Bruno Mars")) {
            assertEquals("24kaudio001", YtMusicRepository.resolveAudio(video).videoId)
        }
        // From memory: nothing is asked any more.
        assertEquals("24kaudio001", YtMusicRepository.cachedAudioVersionFor(video)?.videoId)
        assertEquals("24kaudio001", runBlocking { YtMusicRepository.resolveAudio(video) }.videoId)
        // The remembered pair is still held to what the row says now.
        assertNull(YtMusicRepository.cachedAudioVersionFor(video.copy(title = "24K Magic (Live)")))
        assertNull(YtMusicRepository.cachedAudioVersionFor(video.copy(title = "Finesse")))
    }

    @Test
    fun officialPairOnTheSameArtistChannel_isTaken() {
        val video = music("24kvideo002", "24K Magic", "브루노 마스", channel = "UCbruno")
        paired(video, song("24kaudio002", "24K Magic", "Bruno Mars", channel = "UCbruno")) {
            assertEquals("24kaudio002", YtMusicRepository.officialAudio(video)?.videoId)
        }
    }

    @Test
    fun officialPairBySomebodyElse_isTurnedAway() {
        val video = music("24kvideo003", "24K Magic", "브루노 마스", channel = "UCbruno")
        val names = mapOf("24kvideo003" to "Bruno Mars")
        fun official(pair: String) = paired(video, pair, names) { YtMusicRepository.officialAudio(video) }
        assertNull(official(song("24kaudio003", "24K Magic", "Cover Band", channel = "UCcover")))
        assertNull(official(song("24kaudio003", "Finesse", "Bruno Mars", channel = "UCbruno")))
        assertNull(official(song("24kaudio003", "24K Magic (Remix)", "Bruno Mars", channel = "UCbruno")))
        assertNull(official(song("24kaudio003", "24K Magic", "Bruno Mars", channel = "UCbruno", explicit = true)))
        assertNull(YtMusicRepository.cachedAudioVersionFor(video))
        // The English name can't be looked up: nothing says it is the same artist.
        val offline = music("24kvideo004", "24K Magic", "브루노 마스")
        assertNull(paired(offline, song("24kaudio004", "24K Magic", "Bruno Mars")) { YtMusicRepository.officialAudio(offline) })
    }

    @Test
    fun timeMap_landsWhereTheMusicResumesOutsideAStretch() {
        val map = VersionTimeMap(
            listOf(
                VersionTimeMap.Segment(fromStartMs = 10_000, toStartMs = 0, durationMs = 60_000),
                // A 20s skit in the video between the two halves.
                VersionTimeMap.Segment(fromStartMs = 90_000, toStartMs = 60_000, durationMs = 60_000),
            ),
        )

        assertEquals(0L, map.map(3_000L))            // intro
        assertEquals(50_000L, map.map(60_000L))      // first half
        assertEquals(60_000L, map.map(80_000L))      // skit
        assertEquals(90_000L, map.map(120_000L))     // second half
        assertEquals(120_000L, map.map(200_000L))    // outro
        assertEquals(120_000L, map.inverted().map(90_000L))
    }
}
