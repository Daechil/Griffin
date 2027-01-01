package com.music.bitchord.data.sources

import com.music.bitchord.data.model.Song
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Shared Android <-> Desktop v3 golden parity suite driven by `matchGolden.json`
 * (byte-identical copy of `griffin-desktop-v3/app/src/griffin/matchGolden.json`).
 *
 * Runs every section of the shared fixture against Kotlin [TrackMatcher] so any
 * drift between Android Kotlin and Desktop TypeScript is caught immediately.
 */
class TrackMatcherGoldenParityTest {

    @Serializable
    private data class GoldenFixture(
        val schemaVersion: Int,
        val referenceCommit: String,
        val matches: List<MatchCase>,
        val sharesArtist: List<SharesArtistCase>,
        val parseTitle: List<ParseTitleCase>,
        val searchableTitle: List<SearchableTitleCase>,
        val primaryArtist: List<PrimaryArtistCase>,
        val queries: List<QueryCase>,
        val albumVersionMarkers: List<AlbumVersionMarkersCase>,
        val ranking: List<RankingCase>,
        val identityTiers: List<IdentityTierCase>,
        val preferred: List<PreferredCase>,
        val bestAvailable: List<BestAvailableCase>,
        val qualityCompareIsrc: List<QualityCompareIsrcCase>,
        val unnamedGuard: List<UnnamedGuardCase>,
        val translationMatch: List<TranslationMatchCase>,
        val foldLatinDistinct: List<FoldLatinDistinctCase>,
        val uniquelyMostCredited: List<UniquelyMostCreditedCase>,
    )

    @Serializable
    private data class TargetDto(
        val title: String,
        val artist: String = "",
        val durationSec: Int? = null,
        val album: String? = null,
        val isExplicit: Boolean? = null,
        val isVideo: Boolean = false,
    )

    @Serializable
    private data class CandidateDto(
        val id: String = "cand",
        val title: String,
        val artist: String,
        val durationSec: Int? = null,
        val album: String? = null,
        val explicit: Boolean? = null,
        val audioQuality: String? = null,
        val isHiRes: Boolean = false,
        val isrc: String? = null,
    )

    @Serializable
    private data class MatchCase(
        val id: String,
        val name: String,
        val target: TargetDto,
        val candidate: CandidateDto,
        val expectedMatch: Boolean,
    )

    @Serializable
    private data class SharesArtistCase(
        val id: String,
        val name: String,
        val wanted: String,
        val got: String,
        val expected: Boolean,
    )

    @Serializable
    private data class ParseTitleCase(
        val id: String,
        val name: String,
        val raw: String,
        val expectedCore: String,
        val expectedVersions: List<String>? = null,
        val expectedContextEmpty: Boolean? = null,
    )

    @Serializable
    private data class SearchableTitleCase(
        val id: String,
        val name: String,
        val title: String,
        val artist: String,
        val expected: String,
    )

    @Serializable
    private data class PrimaryArtistCase(
        val id: String,
        val name: String,
        val artist: String,
        val expected: String,
    )

    @Serializable
    private data class QueryCase(
        val id: String,
        val name: String,
        val target: TargetDto,
        val expectedExact: List<String>? = null,
        val expectedContains: String? = null,
        val expectedNonEmpty: Boolean? = null,
        val expectedEmpty: Boolean? = null,
    )

    @Serializable
    private data class AlbumVersionMarkersCase(
        val id: String,
        val name: String,
        val album: String,
        val expected: List<String>,
    )

    @Serializable
    private data class RankingCase(
        val id: String,
        val name: String,
        val target: TargetDto,
        val candidates: List<CandidateDto>,
        val sourceOnly: Boolean = false,
        val expectedIds: List<String>? = null,
        val expectedTopId: String? = null,
    )

    @Serializable
    private data class IdentityTierCase(
        val id: String,
        val name: String,
        val target: TargetDto,
        val candidate: CandidateDto,
        val expectedTier: String,
        val expectedScore: Int? = null,
    )

    @Serializable
    private data class PreferredCase(
        val id: String,
        val name: String,
        val target: TargetDto,
        val wantsLossless: Boolean,
        val sameLengthSec: Int? = null,
        val candidates: List<CandidateDto>,
        val expectedOrderIds: List<String>,
    )

    @Serializable
    private data class BestAvailableAnswerDto(
        val id: String,
        val title: String,
        val artist: String,
        val durationSec: Int? = null,
        val album: String? = null,
        val bitDepth: Int,
    )

    @Serializable
    private data class BestAvailableCase(
        val id: String,
        val name: String,
        val target: TargetDto,
        val answers: List<BestAvailableAnswerDto>,
        val expectedWinnerId: String,
    )

    @Serializable
    private data class QualityCompareIsrcCase(
        val id: String,
        val name: String,
        val target: TargetDto,
        val a: CandidateDto,
        val b: CandidateDto,
        val expected: Boolean,
    )

    @Serializable
    private data class UnnamedGuardCase(
        val id: String,
        val artist: String,
        val expectedUnnamed: Boolean,
    )

    @Serializable
    private data class TranslationMatchCase(
        val id: String,
        val name: String,
        val a: String,
        val b: String,
        val expected: Boolean,
    )

    @Serializable
    private data class FoldLatinDistinctCase(
        val id: String,
        val name: String,
        val a: String,
        val b: String,
    )

    @Serializable
    private data class UniquelyMostCreditedCase(
        val id: String,
        val name: String,
        val target: TargetDto,
        val candidates: List<CandidateDto>,
        val expectedId: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = false }

    private val fixture: GoldenFixture by lazy {
        val stream = javaClass.classLoader.getResourceAsStream("matchGolden.json")
        assertNotNull(stream, "matchGolden.json test resource missing")
        stream.bufferedReader(Charsets.UTF_8).use { json.decodeFromString<GoldenFixture>(it.readText()) }
    }

    private fun TargetDto.toTarget() = TrackMatcher.Target(
        title = title,
        artist = artist,
        durationSec = durationSec,
        album = album,
        isExplicit = isExplicit,
        isVideo = isVideo,
    )

    private fun formatDuration(sec: Int?): String? = sec?.let {
        val m = it / 60
        val s = it % 60
        "%d:%02d".format(m, s)
    }

    private fun CandidateDto.toSong() = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = null,
        durationText = formatDuration(durationSec),
        albumName = album,
        sourceQuality = audioQuality,
        sourceHiRes = isHiRes,
        sourceIsrc = isrc,
        isExplicit = explicit,
    )

    @Test
    fun goldenMatchesParity() {
        assertTrue(fixture.matches.isNotEmpty())
        for (tc in fixture.matches) {
            val matched = TrackMatcher.score(tc.candidate.toSong(), tc.target.toTarget()) != null
            assertEquals(tc.expectedMatch, matched, "[${tc.id}] ${tc.name}")
        }
    }

    @Test
    fun goldenSharesArtistParity() {
        assertTrue(fixture.sharesArtist.isNotEmpty())
        for (tc in fixture.sharesArtist) {
            assertEquals(tc.expected, TrackMatcher.sharesArtist(tc.wanted, tc.got), "[${tc.id}] ${tc.name}")
        }
    }

    @Test
    fun goldenParseTitleParity() {
        assertTrue(fixture.parseTitle.isNotEmpty())
        for (tc in fixture.parseTitle) {
            val parsed = TrackMatcher.parseTitle(tc.raw)
            assertEquals(tc.expectedCore, parsed.core, "[${tc.id}] core: ${tc.name}")
            tc.expectedVersions?.let { expected ->
                assertEquals(expected.sorted(), parsed.versions.sorted(), "[${tc.id}] versions: ${tc.name}")
            }
            if (tc.expectedContextEmpty == true) {
                assertTrue(parsed.context.isEmpty(), "[${tc.id}] context empty: ${tc.name}")
            }
        }
    }

    @Test
    fun goldenSearchableTitleParity() {
        assertTrue(fixture.searchableTitle.isNotEmpty())
        for (tc in fixture.searchableTitle) {
            assertEquals(tc.expected, TrackMatcher.searchableTitle(tc.title, tc.artist), "[${tc.id}] ${tc.name}")
        }
    }

    @Test
    fun goldenPrimaryArtistParity() {
        assertTrue(fixture.primaryArtist.isNotEmpty())
        for (tc in fixture.primaryArtist) {
            assertEquals(tc.expected, TrackMatcher.primaryArtist(tc.artist), "[${tc.id}] ${tc.name}")
        }
    }

    @Test
    fun goldenQueriesParity() {
        assertTrue(fixture.queries.isNotEmpty())
        for (tc in fixture.queries) {
            val got = TrackMatcher.queries(tc.target.toTarget())
            tc.expectedExact?.let { assertEquals(it, got, "[${tc.id}] exact: ${tc.name}") }
            tc.expectedContains?.let { assertTrue(it in got, "[${tc.id}] contains '$it' in $got: ${tc.name}") }
            if (tc.expectedNonEmpty == true) {
                assertTrue(got.isNotEmpty(), "[${tc.id}] non-empty: ${tc.name}")
            }
            if (tc.expectedEmpty == true) {
                assertEquals(emptyList(), got, "[${tc.id}] empty: ${tc.name}")
            }
        }
    }

    @Test
    fun goldenAlbumVersionMarkersParity() {
        assertTrue(fixture.albumVersionMarkers.isNotEmpty())
        for (tc in fixture.albumVersionMarkers) {
            assertEquals(
                tc.expected.sorted(),
                TrackMatcher.albumVersionMarkers(tc.album).sorted(),
                "[${tc.id}] ${tc.name}",
            )
        }
    }

    @Test
    fun goldenRankingParity() {
        assertTrue(fixture.ranking.isNotEmpty())
        for (tc in fixture.ranking) {
            val songs = tc.candidates.map { it.toSong() }
            val target = tc.target.toTarget()
            if (tc.sourceOnly) {
                val got = TrackMatcher.rankedForSource(songs, target).map { it.song.videoId }
                assertEquals(tc.expectedIds, got, "[${tc.id}] ${tc.name}")
            } else {
                val got = TrackMatcher.ranked(songs, target).map { it.videoId }
                tc.expectedIds?.let { assertEquals(it, got, "[${tc.id}] ids: ${tc.name}") }
                tc.expectedTopId?.let { assertEquals(it, got.firstOrNull(), "[${tc.id}] topId: ${tc.name}") }
            }
        }
    }

    @Test
    fun goldenIdentityTiersParity() {
        assertTrue(fixture.identityTiers.isNotEmpty())
        for (tc in fixture.identityTiers) {
            val matched = TrackMatcher.rankedScored(listOf(tc.candidate.toSong()), tc.target.toTarget())
            assertEquals(1, matched.size, "[${tc.id}] size: ${tc.name}")
            assertEquals(tc.expectedTier, matched[0].identityTier.name, "[${tc.id}] tier: ${tc.name}")
            tc.expectedScore?.let { assertEquals(it, matched[0].score, "[${tc.id}] score: ${tc.name}") }
        }
    }

    @Test
    fun goldenPreferredRowsParity() {
        assertTrue(fixture.preferred.isNotEmpty())
        for (tc in fixture.preferred) {
            val target = tc.target.toTarget()
            val songs = tc.candidates.map { it.toSong() }
            val scored = TrackMatcher.rankedForSource(songs, target)
            val eligible = TrackMatcher.eligibleRows(scored, target, tc.sameLengthSec ?: 2)
            val ordered = TrackMatcher.preferredRows(eligible) { song ->
                when {
                    !tc.wantsLossless || song.sourceQuality != "LOSSLESS" -> 0
                    song.sourceHiRes -> 2
                    else -> 1
                }
            }
            assertEquals(tc.expectedOrderIds, ordered.map { it.song.videoId }, "[${tc.id}] ${tc.name}")
        }
    }

    private fun selectBestAvailable(answers: List<Pair<TrackMatcher.ScoredMatch, Int>>): String? {
        val top = answers.map { it.first }.minWithOrNull(TrackMatcher.confidence) ?: return null
        var winnerId: String? = null
        var winnerBitDepth = -1
        for ((match, bitDepth) in answers) {
            if (!match.canCompareQualityWith(top)) continue
            if (winnerId == null || bitDepth > winnerBitDepth) {
                winnerId = match.song.videoId
                winnerBitDepth = bitDepth
            }
        }
        return winnerId
    }

    @Test
    fun goldenBestAvailableParity() {
        assertTrue(fixture.bestAvailable.isNotEmpty())
        for (tc in fixture.bestAvailable) {
            val target = tc.target.toTarget()
            val answers = tc.answers.map { ans ->
                val song = Song(
                    videoId = ans.id,
                    title = ans.title,
                    artist = ans.artist,
                    thumbnailUrl = null,
                    durationText = formatDuration(ans.durationSec),
                    albumName = ans.album,
                )
                val match = TrackMatcher.rankedScored(listOf(song), target).single()
                match to ans.bitDepth
            }
            assertEquals(tc.expectedWinnerId, selectBestAvailable(answers), "[${tc.id}] forward: ${tc.name}")
            assertEquals(
                tc.expectedWinnerId,
                selectBestAvailable(answers.reversed()),
                "[${tc.id}] reversed: ${tc.name}",
            )
        }
    }

    @Test
    fun goldenQualityCompareIsrcParity() {
        assertEquals(8, fixture.qualityCompareIsrc.size)
        val wrong = fixture.qualityCompareIsrc.flatMap { tc ->
            val (a, b) = listOf(tc.a, tc.b).map { TrackMatcher.rankedScored(listOf(it.toSong()), tc.target.toTarget()).single() }
            listOf("a->b" to a.canCompareQualityWith(b), "b->a" to b.canCompareQualityWith(a))
                .filter { it.second != tc.expected }.map { "[${tc.id}] ${it.first}" }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun goldenUnnamedGuardParity() {
        assertTrue(fixture.unnamedGuard.isNotEmpty())
        for (tc in fixture.unnamedGuard) {
            assertEquals(tc.expectedUnnamed, TrackMatcher.isUnnamed(tc.artist), "[${tc.id}] \"${tc.artist}\"")
        }
    }

    @Test
    fun goldenTranslationFoldAndMostCreditedParity() {
        assertTrue(fixture.translationMatch.isNotEmpty())
        for (tc in fixture.translationMatch) {
            val a = TrackMatcher.parseTitle(tc.a)
            val b = TrackMatcher.parseTitle(tc.b)
            assertEquals(tc.expected, TrackMatcher.isTranslationMatch(a, b), "[${tc.id}] a->b: ${tc.name}")
            assertEquals(tc.expected, TrackMatcher.isTranslationMatch(b, a), "[${tc.id}] b->a: ${tc.name}")
        }
        assertTrue(fixture.foldLatinDistinct.isNotEmpty())
        for (tc in fixture.foldLatinDistinct) {
            assertNotEquals(
                TrackMatcher.foldLatin(tc.a),
                TrackMatcher.foldLatin(tc.b),
                "[${tc.id}] ${tc.name}",
            )
        }
        assertTrue(fixture.uniquelyMostCredited.isNotEmpty())
        for (tc in fixture.uniquelyMostCredited) {
            val winner = TrackMatcher.uniquelyMostCreditedCloseMatch(
                tc.candidates.map { it.toSong() },
                tc.target.toTarget(),
            )
            assertEquals(tc.expectedId, winner?.videoId, "[${tc.id}] ${tc.name}")
        }
    }
}
