package com.music.bitchord.data.sources

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackMatcherAccentsTest {
    private fun song(title: String, artist: String) =
        Song(videoId = "x", title = title, artist = artist, thumbnailUrl = null)

    @Test
    fun aTurkishTitleMatchesItsUnaccentedUpload() {
        assertTrue(TrackMatcher.matches(song("Simarik", "Tarkan"), "Şımarık", "Tarkan"))
        assertTrue(TrackMatcher.matches(song("Şımarık", "Tarkan"), "Simarik", "Tarkan"))
    }

    @Test
    fun anAccentedArtistMatchesItsUnaccentedSpelling() {
        assertTrue(TrackMatcher.matches(song("Nilüfer", "Muslum Gurses"), "Nilüfer", "Müslüm Gürses"))
    }

    @Test
    fun aDifferentTitleStillDoesNotMatch() {
        assertFalse(TrackMatcher.matches(song("Kuzu Kuzu", "Tarkan"), "Şımarık", "Tarkan"))
    }

    @Test
    fun aBracketedAliasIsTheSameArtist() {
        assertTrue(TrackMatcher.sharesArtist("아이유(IU)", "IU"))
        assertTrue(TrackMatcher.sharesArtist("악뮤(AKMU)", "AKMU"))
        assertTrue(TrackMatcher.sharesArtist("BTS (방탄소년단)", "BTS"))
        assertTrue(TrackMatcher.sharesArtist("비(Rain)", "Rain"))
        assertTrue(TrackMatcher.sharesArtist("비", "비"))
    }

    @Test
    fun aBracketedChannelLabelIsNoAlias() {
        assertFalse(TrackMatcher.sharesArtist("Tarkan (Topic)", "Someone (Topic)"))
    }

    @Test
    fun aBracketOpeningANameIsPartOfIt() {
        assertTrue(TrackMatcher.sharesArtist("(G)I-DLE", "GIDLE"))
        assertTrue(TrackMatcher.sharesArtist("G-IDLE", "(G)I-DLE"))
        assertTrue(TrackMatcher.sharesArtist("(여자)아이들((G)I-DLE)", "(G)I-DLE"))
        assertTrue(TrackMatcher.sharesArtist("Someone, (G)I-DLE", "GIDLE"))
        assertFalse(TrackMatcher.sharesArtist("(여자)아이들", "여자"))
    }

    @Test
    fun anAliasIsNotASecondCredit() {
        val target = TrackMatcher.Target("밤편지", "아이유", durationSec = 253)
        val rows = listOf("아이유(IU)", "IU").map { song("밤편지", it).copy(durationText = "4:13") }
        assertNull(TrackMatcher.uniquelyMostCreditedCloseMatch(rows, target))
    }

    @Test
    fun aHangulTitleStillHasSomethingToAsk() {
        val queries = TrackMatcher.queries(TrackMatcher.Target("밤편지", "아이유(IU)"))
        assertTrue("밤편지" in queries)
    }

    @Test
    fun otherScriptsKeepTheirMarks() {
        // Hindi vowel signs are combining marks; they tell these two words apart.
        assertTrue(TrackMatcher.foldLatin("दिल") != TrackMatcher.foldLatin("दल"))
    }

    @Test
    fun aCjkTitlesAccentedRomanizationStillFilesTheUpload() {
        // The bracketed romaji is compared with the other title's (folded) core.
        val cjk = TrackMatcher.parseTitle("東京 (Tōkyō)")
        val latin = TrackMatcher.parseTitle("Tōkyō")
        assertTrue(TrackMatcher.isTranslationMatch(cjk, latin))
        assertTrue(TrackMatcher.isTranslationMatch(latin, cjk))
    }

    @Test
    fun aBackingTrackInAnySpellingIsNotTheVocal() {
        for (title in listOf("밤편지 (Inst.)", "밤편지 (인스트)", "밤편지 (반주)", "밤편지 (어쿠스틱)")) {
            assertFalse(TrackMatcher.matches(song(title, "IU"), "밤편지", "IU"), title)
        }
        assertFalse(TrackMatcher.matches(song("Song Inst", "IU"), "Song", "IU"))
        // One take, two spellings.
        assertTrue(TrackMatcher.matches(song("밤편지 (Instrumental)", "IU"), "밤편지 (Inst.)", "IU"))
        assertTrue(TrackMatcher.matches(song("Song (Live)", "IU"), "Song (라이브)", "IU"))
        assertEquals(setOf("instrumental"), TrackMatcher.parseTitle("밤편지 (Inst.)").versions)
    }

    @Test
    fun aOneLetterArtistIsStillAName() {
        assertTrue(TrackMatcher.sharesArtist("V", "V"))
        assertFalse(TrackMatcher.sharesArtist("V", "Somebody"))
        // Initials next to a full name still go.
        assertTrue(TrackMatcher.sharesArtist("A. R. Rahman", "AR Rahman"))
    }

    @Test
    fun withInATitleIsPartOfIt() {
        assertEquals("staywithme", TrackMatcher.parseTitle("Stay With Me").core)
        assertEquals("withyou", TrackMatcher.parseTitle("With You").core)
        // A bracketed guest is still packaging.
        assertEquals("song", TrackMatcher.parseTitle("Song (with Someone)").core)
    }

    @Test
    fun aTitleThatIsAllBracketIsStillTheTitle() {
        val nice = TrackMatcher.parseTitle("(Nice Dream)")
        assertEquals("nicedream", nice.core)
        assertTrue(nice.context.isEmpty())
        assertEquals("sic", TrackMatcher.parseTitle("(sic)").core)
        assertEquals("꿈", TrackMatcher.parseTitle("(꿈)").core)
        assertEquals("nicedream", TrackMatcher.parseTitle("(Nice Dream) (Remastered 2009)").core)
        val acoustic = TrackMatcher.parseTitle("(Nice Dream) (Acoustic)")
        assertEquals("nicedream", acoustic.core)
        assertEquals(setOf("acoustic"), acoustic.versions)
    }

    @Test
    fun aTitleThatIsAllBracketHasSomethingToAskAndMatches() {
        assertTrue("sic" in TrackMatcher.queries(TrackMatcher.Target("(sic)", "Slipknot")))
        assertTrue(TrackMatcher.queries(TrackMatcher.Target("(Nice Dream)", "Radiohead")).isNotEmpty())
        assertTrue(TrackMatcher.queries(TrackMatcher.Target("(꿈)", "아이유")).isNotEmpty())
        assertTrue(TrackMatcher.matches(song("(Nice Dream)", "Radiohead"), "(Nice Dream)", "Radiohead"))
        assertTrue(TrackMatcher.matches(song("Nice Dream", "Radiohead"), "(Nice Dream)", "Radiohead"))
        assertTrue(TrackMatcher.matches(song("(sic)", "Slipknot"), "(sic)", "Slipknot"))
        assertFalse(TrackMatcher.matches(song("(Nice Dream) (Acoustic)", "Radiohead"), "(Nice Dream)", "Radiohead"))
    }

    @Test
    fun aPackagingOnlyBracketIsNoTitle() {
        assertEquals("", TrackMatcher.parseTitle("(Official Video)").core)
        assertEquals("", TrackMatcher.parseTitle("(feat. IU)").core)
        assertEquals("", TrackMatcher.parseTitle("(Live)").core)
        assertTrue(TrackMatcher.queries(TrackMatcher.Target("(Official Video)", "Radiohead")).isEmpty())
    }

    @Test
    fun spacedAndJoinedRomanisedArtistSpellingsMatch() {
        assertTrue(TrackMatcher.sharesArtist("LEE YOUNGJI", "Lee Young Ji"))
        assertTrue(TrackMatcher.sharesArtist("Park Hyoshin", "Park Hyo Shin"))
        assertTrue(TrackMatcher.sharesArtist("Jung Kook", "Jungkook"))
        assertFalse(TrackMatcher.sharesArtist("LEE YOUNGJI", "Trip Lee"))
        assertFalse(TrackMatcher.sharesArtist("Queen", "Queens of the Stone Age"))
        assertFalse(TrackMatcher.sharesArtist("A B", "AB"))
    }

    @Test
    fun singleWordOrCrossScriptTitlesNeverWaiveArtistCredit() {
        val robotHangul = TrackMatcher.Target("ROBOT", "이영지", durationSec = 210)
        val robotEnglish = TrackMatcher.Target("ROBOT", "Lee Young Ji", durationSec = 210)
        val unrelated = song("Robot", "Space 92").copy(durationText = "3:30", albumName = "ROBOT")
        assertNull(TrackMatcher.best(listOf(unrelated), robotHangul))
        assertNull(TrackMatcher.best(listOf(unrelated), robotEnglish))

        val multiWordCrossScript = TrackMatcher.Target("Stay With Me", "이영지", durationSec = 172)
        val wrongSinger = song("Stay With Me", "Sam Smith").copy(durationText = "2:52")
        assertNull(TrackMatcher.best(listOf(wrongSinger), multiWordCrossScript))

        // Existing multi-word Latin composer-vs-singer tolerance remains intact.
        val pritamTarget = TrackMatcher.Target("Jhak Maar Ke", "Pritam", durationSec = 233, album = "Desi Boyz")
        val neeraRow = song("Jhak Maar Ke", "Neeraj Shridhar").copy(durationText = "3:53", albumName = "Desi Boyz")
        assertEquals(neeraRow, TrackMatcher.best(listOf(neeraRow), pritamTarget))
        assertNull(TrackMatcher.score(neeraRow, pritamTarget.copy(album = null)))
        assertNull(TrackMatcher.score(neeraRow, pritamTarget.copy(album = "Hits")))
        assertNull(TrackMatcher.score(neeraRow, pritamTarget.copy(durationSec = 235)))
        assertNull(TrackMatcher.score(neeraRow, pritamTarget.copy(artist = "프리탐 (Pritam)")))
        assertNull(TrackMatcher.score(neeraRow.copy(artist = "MR 팩토리"), pritamTarget))
    }

    @Test
    fun albumThenRuntimeThenCreditControlsRanking() {
        val target = TrackMatcher.Target("Paniyon Sa", "Atif Aslam", 247, album = "A")
        val albumCut = song("Paniyon Sa", "Atif Aslam").copy(albumName = "A", durationText = "4:32")
        val compilation = albumCut.copy(albumName = "B", artist = "Atif Aslam, Tulsi Kumar", durationText = "4:06")
        val rows = listOf(compilation, albumCut)
        assertEquals(albumCut, TrackMatcher.best(rows, target))
        assertEquals(compilation, TrackMatcher.best(rows, target.copy(album = null)))
        val solo = albumCut.copy(durationText = "4:07")
        assertEquals(solo, TrackMatcher.best(listOf(compilation, solo), target.copy(album = null)))
    }

    @Test
    fun rejectsSubstringAndBackingTracks() {
        val some = TrackMatcher.Target("Some", "BOL4", 181)
        assertNull(TrackMatcher.score(song("Someday (feat. Ha Hyun Sang)", "BOL4").copy(durationText = "3:02"), some))
        val korean = some.copy(title = "썸 탈꺼야", artist = "볼빨간사춘기 (BOL4)")
        val mr = song("썸 탈꺼야 (MR)", "MR 팩토리").copy(durationText = "3:02", albumName = "MR 반주 공장 vol.16")
        assertNull(TrackMatcher.score(mr, korean))
        val original = song("Some", "BOL4")
        assertEquals(setOf("instrumental"), TrackMatcher.albumVersionMarkers("MR 반주 공장 vol.16"))
        assertEquals(setOf("vocaloid"), TrackMatcher.albumVersionMarkers("Eve Vocaloid 01"))
        for (label in listOf("MR", "반주", "오르골", "オルゴール", "피아노", "노래방", "Off Vocal", "Self Cover", "English Ver.")) {
            assertNull(TrackMatcher.score(original.copy(title = "Some ($label)"), some), label)
        }
        for (album in listOf("MR 반주 공장 vol.16", "Aoryn Cover Collection", "ZZang KARAOKE 2024", "Music Box Hits")) {
            assertNull(TrackMatcher.score(original.copy(albumName = album), some), album)
            assertTrue(TrackMatcher.score(original.copy(albumName = album), some.copy(album = album)) != null)
        }
        assertTrue(TrackMatcher.matches(song("Piano Man", "Billy Joel").copy(albumName = "Piano Man"), "Piano Man", "Billy Joel"))
    }

    @Test
    fun synthMarkersAreBidirectionalAcrossFields() {
        val target = TrackMatcher.Target("Dramaturgy", "Eve", 238)
        val original = song("Dramaturgy", "Eve").copy(durationText = "3:58", albumName = "Bunka")
        val synth = original.copy(artist = "Eve, Hatsune Miku", durationText = "3:59", albumName = "Eve Vocaloid 01")
        val request = target.copy(title = "Dramaturgy (feat. Hatsune Miku)", durationSec = 239)
        for (row in listOf(synth, synth.copy(albumName = null), original.copy(albumName = synth.albumName),
            original.copy(title = request.title, artist = "EVE", durationText = "3:59"),
            original.copy(title = "Dramaturgy（初音ミク）"), original.copy(artist = "Eve feat. Miku"))) {
            assertNull(TrackMatcher.score(row, target))
            assertEquals(row, TrackMatcher.best(listOf(original, row), request))
        }
        val box = song("ドラマツルギー（オルゴール）", "オルゴールサウンド J-POP").copy(durationText = "3:36")
        assertNull(TrackMatcher.score(box, target))
        assertNull(TrackMatcher.score(box.copy(artist = "Eve"), target.copy(title = "ドラマツルギー")))
    }

    @Test
    fun ambiguousNamesAndExtraCredits() {
        val target = TrackMatcher.Target("Dramaturgy", "Eve", 238)
        val original = song("Dramaturgy", "Eve").copy(durationText = "3:58")
        val top = TrackMatcher.rankedScored(listOf(original), target).single()
        assertTrue(top.copy(score = top.score - 10).canCompareQualityWith(top))
        assertFalse(top.copy(score = top.score - 11).canCompareQualityWith(top))
        for (name in listOf("Flower", "IA", "Miku", "Kaito", "Meiko", "Takahashi", "Sekai", "Chisa")) {
            assertTrue(TrackMatcher.score(original.copy(albumName = name), target) != null, name)
        }
        for (artist in listOf("Eve, Karaoke", "Eve, MR 팩토리", "Eve, Piano", "Eve, Mobile Melody")) {
            assertNull(TrackMatcher.score(original.copy(artist = artist), target))
        }
        for (row in listOf(original.copy(artist = "Eve, Suis"), original.copy(title = "Dramaturgy (feat. Suis)"))) {
            val ranked = TrackMatcher.rankedScored(listOf(row, original), target)
            assertEquals(40, ranked.first().score - ranked.last().score)
            assertFalse(ranked.last().canCompareQualityWith(ranked.first()))
        }
    }

    @Test
    fun mrHonorificAndBackingTrackAreDistinct() {
        for (guest in listOf("Mr Hudson", "Mr Eazi", "Mr. Probz")) {
            val titleCredit = song("Paranoid (feat. $guest)", "Kanye West")
            val artistCredit = song("Paranoid", "Kanye West, $guest")
            assertEquals("paranoid", TrackMatcher.searchableTitle(titleCredit.title))
            assertTrue(TrackMatcher.score(titleCredit, TrackMatcher.targetOf(artistCredit)) != null)
            assertTrue(TrackMatcher.score(artistCredit, TrackMatcher.targetOf(titleCredit)) != null)
        }
        val original = song("Mr.Mr.", "Girls' Generation")
        assertEquals("mrmr", TrackMatcher.parseTitle(original.title).core)
        assertNull(TrackMatcher.score(original.copy(title = "Mr.Mr. (Inst.)"), TrackMatcher.targetOf(original)))
        for (album in listOf("Mr.Mr. - The 4th Mini Album", "Mr. Morale & The Big Steppers", "Mr. Simple")) {
            assertTrue(TrackMatcher.albumVersionMarkers(album).isEmpty(), album)
            assertTrue(TrackMatcher.matches(song("N95", "Kendrick Lamar").copy(albumName = album), "N95", "Kendrick Lamar"))
        }
        for (label in listOf("(MR)", "- MR", "(MR 팩토리)")) {
            val take = song("썸 탈꺼야 $label", "BOL4")
            assertFalse(TrackMatcher.matches(take, "썸 탈꺼야", "BOL4"))
            assertTrue(TrackMatcher.matches(take, "썸 탈꺼야 (Inst.)", "BOL4"))
        }
    }

    @Test
    fun spacedWordsDoNotCreateVersionMarkers() {
        val recorded = "Song (Recorded In St. Albans)"
        assertTrue(TrackMatcher.parseTitle(recorded).versions.isEmpty())
        assertTrue(TrackMatcher.matches(song(recorded, "A"), "Song", "A"))
        assertTrue(TrackMatcher.matches(song("Song", "A"), recorded, "A"))
        assertEquals(setOf("mix"), TrackMatcher.parseTitle("Song (re mix)").versions)
        assertTrue(TrackMatcher.parseTitle("Song (re make)").versions.isEmpty())
        assertTrue(TrackMatcher.parseTitle("Song (lo.fi)").versions.isEmpty())
        assertEquals(setOf("lofi"), TrackMatcher.parseTitle("Song (Lo‐Fi)").versions)
        assertEquals(setOf("remix"), TrackMatcher.parseTitle("Song (re-mix)").versions)
        assertEquals(setOf("instrumental"), TrackMatcher.parseTitle("Song (Off Vocal)").versions)
        assertEquals(setOf("musicbox"), TrackMatcher.parseTitle("Song (Music Box)").versions)
        assertEquals(setOf("englishver"), TrackMatcher.parseTitle("Song (English Ver.)").versions)
    }

    @Test
    fun aVersionIsNamedByItsSingerAndNothingElseIsTakenForOne() {
        fun named(label: String) = TrackMatcher.parseTitle("노래 $label").also { assertEquals("노래", it.core, label) }.voiceKeys
        for (label in listOf(
            "(Vocal. 이스마엘)", "(Vocal by 이스마엘)", "(Vocals by 이스마엘)", "(Vo: 이스마엘)", "(보컬: 이스마엘)", "(ボーカル 이스마엘)",
            "(CV.이스마엘)", "(성우 이스마엘)", "(声優：이스마엘)", "(이스마엘 버전)", "(이스마엘 バージョン)", "(이스마엘 Vocal Ver.)",
            "(Main Vocal. 이스마엘)", "(Vocals. 이스마엘)", "(Vocals: 이스마엘)", "(Vocal. by 이스마엘)", "(Vocal. 이스마엘 feat. 단테)", "[Vocal. 이스마엘", "- Vo. 이스마엘", "| 이스마엘 ver.",
        )) {
            assertEquals(setOf("이스마엘"), named(label), label)
            assertEquals(emptySet(), TrackMatcher.parseTitle("노래 $label").versions, label)
        }
        for (label in listOf("(Vocal. A, B)", "(A & B ver.)", "(CV. A/B)", "(Vocal. B×A)", "(Vo. A、B)", "(A + B Version)", "(Vocal. A·B)",
            "(A ver. / B ver.)", "(A ver. B ver.)", "(A Vocal Ver. / B Vocal Ver.)", "(CV. A ver. / CV. B ver.)", "(A バージョン、B バージョン)",
            "(Vo. A / Vo. B)", "(CV. A / CV. B)", "(보컬: A, 보컬: B)", "(성우 A / 성우 B)", "(Vocal by A / Vocal by B)", "(Vocals. A / Vocals. B)",
        )) {
            assertEquals(setOf("a", "b"), named(label), label)
        }
        for ((label, versions) in listOf(
            "(Vocal)" to setOf("vocal"), "(Vocals Only)" to setOf("vocals"), "(Vocal Only)" to setOf("vocal"), "(New Version)" to setOf("version"),
            "(Live ver.)" to setOf("live"), "(이스마엘 Live ver.)" to setOf("live"), "(English Ver.)" to setOf("englishver"),
            "(2024 Mix)" to setOf("mix"), "(Off Vocal)" to setOf("instrumental"), "(Piano ver.)" to setOf("piano"),
            "(2024 Ver.)" to emptySet(), "(Official MV Ver.)" to emptySet(), "(Radio Edit)" to emptySet(), "(보컬로이드 이스마엘)" to emptySet(),
            "(Vol. 2)" to emptySet(), "(feat. 이스마엘)" to emptySet(), "(Remastered 2024)" to emptySet(),
        )) {
            assertEquals(emptySet(), named(label), label)
            assertEquals(versions, TrackMatcher.parseTitle("노래 $label").versions, label)
        }
        // A label is only dropped where a name follows it, and part of a name is no label.
        assertEquals(setOf("성우"), named("(성우 ver.)"))
        assertEquals(setOf("vohatram", "byron"), named("(Vocal. Vo Ha Tram, Byron)"))
        assertEquals("", TrackMatcher.parseTitle("(이스마엘 ver.)").core)
    }

    @Test
    fun aReleaseNamesTheSingerOnlyWhereTheTitlesDoNot() {
        fun fits(asked: String, onAlbum: String?, got: String, from: String?) =
            TrackMatcher.score(song(got, "A").copy(albumName = from), TrackMatcher.Target(asked, "A", album = onAlbum)) != null
        assertFalse(fits("노래", "노래 (Vocal. 이스마엘)", "노래", "노래 (Vocal. 히스클리프)"))
        assertTrue(fits("노래", "노래 (Vocal. 이스마엘)", "노래", "노래 (이스마엘 ver.)"))
        assertTrue(fits("노래", null, "노래", "노래 (Vocal. 히스클리프)"))
        assertTrue(fits("노래 (Vocal. 이스마엘)", null, "노래 (Vocal. 이스마엘)", "노래 (Vocal. 히스클리프)"))
        assertFalse(fits("노래 (Vocal. 이스마엘)", null, "노래 (Vocal. Ishmael)", null))
        assertEquals(listOf("노래 이스마엘", "노래"), TrackMatcher.queries(TrackMatcher.Target("노래 (Vocal. 이스마엘)")))
    }

    @Test
    fun unnamedCreditBlocksOnlyExternalSubstitution() {
        val row = song("Home", "Other Artist").copy(durationText = "3:21")
        val unknown = TrackMatcher.Target("Home", "", 200)
        assertEquals(row, TrackMatcher.best(listOf(row), unknown))
        for (name in listOf("", "Unknown", "Unknown Artist", "unknown artist(s)")) {
            assertTrue(TrackMatcher.rankedForSource(listOf(row), unknown.copy(artist = name)).isEmpty())
        }
    }

    @Test
    fun dashedAndSpacedTakesAreVersions() {
        val plain = song("Song", "A")
        for ((label, marker) in listOf(
            "Lo–Fi" to "lofi", "Lo—Fi" to "lofi", "Lo Fi" to "lofi",
            "A Cappella" to "acappella", "A Capella" to "acapella", "Mash Up" to "mashup",
        )) {
            val take = plain.copy(title = "Song ($label)")
            assertEquals(setOf(marker), TrackMatcher.parseTitle(take.title).versions, label)
            assertNull(TrackMatcher.score(take, TrackMatcher.targetOf(plain)), label)
            assertNull(TrackMatcher.score(plain, TrackMatcher.targetOf(take)), label)
        }
        assertTrue(TrackMatcher.parseTitle("Song (Lo_Fi)").versions.isEmpty())
        assertTrue(TrackMatcher.parseTitle("Song (Lo/Fi)").versions.isEmpty())
    }

    @Test
    fun hyphenatedTakesAreVersions() {
        val plain = song("Song", "A")
        for (label in listOf("Lo-Fi", "A-cappella", "Mash-up", "Re-work")) {
            val take = plain.copy(title = "Song ($label)")
            assertNull(TrackMatcher.score(take, TrackMatcher.targetOf(plain)), label)
            assertNull(TrackMatcher.score(plain, TrackMatcher.targetOf(take)), label)
            assertTrue(TrackMatcher.matches(take, take.title.replace("-", ""), "A"), label)
        }
    }

    @Test
    fun ambiguousAlbumWordsAreExceptionsButBackingTracksAreRequired() {
        val song = song("Captain Jack", "Billy Joel")
        val asked = TrackMatcher.targetOf(song).copy(album = "Piano Man")
        for (album in listOf(null, "The Essential Billy Joel", "Piano Man")) {
            assertTrue(TrackMatcher.score(song.copy(albumName = album), asked) != null)
        }
        assertNull(TrackMatcher.score(song.copy(title = "Captain Jack (Piano)"), asked))
        for (label in listOf("Inst", "반주", "노래방", "Karaoke", "Off Vocal", "MR 반주 공장")) {
            val request = asked.copy(album = label)
            assertNull(TrackMatcher.score(song, request), label)
            assertTrue(TrackMatcher.score(song.copy(albumName = label), request) != null, label)
        }
    }

    @Test
    fun ambiguousCjkNamesNeedASynthEngine() {
        val original = song("可不可以", "张紫豪")
        assertTrue(TrackMatcher.albumVersionMarkers(original.title).isEmpty())
        for (name in listOf("可不可以", "可不", "星界", "知声")) {
            val row = song("Song", "A").copy(albumName = name)
            assertTrue(TrackMatcher.matches(row, "Song", "A"))
            assertFalse(TrackMatcher.matches(row.copy(albumName = "CeVIO $name"), "Song", "A"))
        }
        assertFalse(TrackMatcher.matches(original.copy(albumName = "SynthV"), original.title, original.artist))
    }

    @Test
    fun multiArtistAliasesAreNotGuests() {
        val target = TrackMatcher.Target("Eight", "IU, SUGA")
        fun tier(artist: String) = TrackMatcher.rankedScored(listOf(song("Eight", artist)), target).single().identityTier
        for (artist in listOf("IU, SUGA (BTS)", "아이유(IU), SUGA", "아이유(IU), SUGA (BTS)")) {
            assertEquals(TrackMatcher.IdentityTier.SHARED_CREDIT, tier(artist))
        }
        assertEquals(TrackMatcher.IdentityTier.EXTRA_ARTIST, tier("IU, SUGA (BTS), Suis"))
        assertEquals(TrackMatcher.IdentityTier.EXTRA_ARTIST, tier("IU, SUGA (feat. Suis)"))
    }

    @Test
    fun qualityWindowIgnoresMetadataButKeepsExplicitConflict() {
        val song = song("Song (From Movie)", "Eve").copy(albumName = "Bunka", durationText = "3:58")
        val target = TrackMatcher.targetOf(song).copy(isExplicit = false)
        fun score(row: Song, request: TrackMatcher.Target = target) =
            TrackMatcher.rankedScored(listOf(row), request).single()
        val full = score(song.copy(isExplicit = false))
        val sparse = score(song.copy(title = "Song"))
        assertEquals(40, full.score - sparse.score)
        assertTrue(sparse.canCompareQualityWith(full))
        assertFalse(score(song.copy(title = "Song", durationText = "4:02")).canCompareQualityWith(full))
        val unknown = target.copy(isExplicit = null)
        val clean = score(song.copy(isExplicit = false), unknown)
        val explicit = score(song.copy(isExplicit = true), unknown)
        assertFalse(clean.canCompareQualityWith(explicit))
        assertFalse(explicit.canCompareQualityWith(clean))
        assertNull(TrackMatcher.score(song.copy(isExplicit = true), target))
    }

    // From here on, names in every script: the same cases as the end of Desktop's trackMatcher.test.ts.

    private fun same(a: String, b: String) =
        TrackMatcher.matches(song(b, "A"), a, "A") && TrackMatcher.matches(song(a, "A"), b, "A")

    @Test
    fun aCjkTitleLosesUploadLabelsAndKeepsTheWordsThatCanBeItsOwn() {
        for (label in listOf("Official Audio", "Official Video", "Lyrics", "Lyric Video", "Lyrical", "HD", "HQ", "4K", "MP3")) {
            assertTrue(same("밤", "밤 $label"), label)
            assertTrue(same("夜", "夜 $label"), label)
        }
        for (word in listOf("Song", "Songs", "Full", "OST", "Soundtrack")) {
            assertFalse(same("아기상어", "아기상어 $word"), word)
            assertEquals("아기상어${word.lowercase()}", TrackMatcher.parseTitle("아기상어 $word").core)
        }
        // In a Latin title they are still labels, and the last word always stays.
        assertTrue(same("Love", "Love Song"))
        assertEquals("audio", TrackMatcher.parseTitle("Audio").core)
    }

    @Test
    fun aTakePrintedBareAfterACjkTitleIsAVersion() {
        for ((bare, bracketed) in listOf("밤 Remix" to "밤 (Remix)", "밤 인스트" to "밤 (Instrumental)", "밤 노래방" to "밤 (Karaoke)")) {
            assertTrue(same(bare, bracketed), bare)
            assertFalse(same(bare, "밤"), bare)
        }
        assertTrue(same("눈 Remix Audio", "눈 (Remix)"))
        assertEquals("밤 remix", TrackMatcher.searchableTitle("밤 Remix"))
    }

    @Test
    fun theLongVowelMarkCountsUnlessOneSideSpellsItAnotherWay() {
        assertFalse(same("カード", "カド"))
        assertFalse(same("コンピューター", "コンピュータ"))
        assertFalse(same("ハハ", "パパ"))
        for ((a, b) in listOf(
            "カード" to "かーど", "ラーメン" to "ラ~メン", "ラーメン" to "ラ〜メン", "スーパー" to "ス-パ-", "コーヒー" to "Koohii",
            "コーヒー" to "Kohi", "コイコガレ" to "Koi Kogare", "真夜中のドア〜stay with me" to "真夜中のドア stay with me",
        )) {
            assertTrue(same(a, b), "$a / $b")
        }
    }

    @Test
    fun aVideoIsNotGivenTheAudioOfATitleOneLongVowelAway() {
        fun audioFor(video: String, audio: String) = TrackMatcher.bestOfficialAudioForVideo(
            listOf(song(audio, "A")), TrackMatcher.Target(video, "A", isVideo = true),
        )?.title
        assertNull(audioFor("カード", "カド"))
        assertEquals("カード", audioFor("カード", "カード"))
        assertEquals("ラ〜メン", audioFor("ラーメン", "ラ〜メン"))
        assertEquals("밤", audioFor("밤 Official Video", "밤"))
        assertNull(audioFor("밤 Remix", "밤"))
    }

    @Test
    fun theTwoObsoleteKanaReadAlikeInEitherSyllabary() {
        assertEquals(TrackMatcher.romajiOf("ゐゑ"), TrackMatcher.romajiOf("ヰヱ"))
        assertTrue(same("ヰスキー", "ゐすきー"))
    }

    @Test
    fun aOneCharacterArtistIsOnlyItselfAnAliasOrItsRomanisation() {
        for ((a, b) in listOf(
            "X" to "X", "V" to "V (BTS)", "뷔" to "뷔 (V)", "비" to "비 (정지훈)", "비" to "비 RAIN", "嵐" to "嵐 ARASHI", "林" to "林",
            "Lil Nas X" to "Lil Nas X & Jack Harlow", "A. R. Rahman" to "AR Rahman",
        )) {
            assertTrue(TrackMatcher.sharesArtist(a, b), "$a / $b")
            assertTrue(TrackMatcher.sharesArtist(b, a), "$b / $a")
        }
        for ((a, b) in listOf(
            "X" to "Malcolm X", "X" to "Guest", "비" to "비 정지훈", "비" to "비비", "林" to "林 俊杰", "林" to "林俊杰", "A" to "A B", "A. R. Rahman" to "A",
        )) {
            assertFalse(TrackMatcher.sharesArtist(a, b), "$a / $b")
            assertFalse(TrackMatcher.sharesArtist(b, a), "$b / $a")
        }
    }

    @Test
    fun anXBetweenNamesSplitsThemAndOneEndingANameDoesNot() {
        assertEquals(setOf(listOf("소유"), listOf("정기고")), TrackMatcher.artistNames("소유X정기고"))
        assertEquals(setOf(listOf("뷔"), listOf("아이유")), TrackMatcher.artistNames("뷔 x 아이유"))
        assertEquals(setOf(listOf("x"), listOf("y")), TrackMatcher.artistNames("X x Y"))
        assertEquals(setOf(listOf("아이유"), listOf("슈가")), TrackMatcher.artistNames("아이유feat.슈가"))
        assertEquals(setOf(listOf("몬스타x")), TrackMatcher.artistNames("몬스타X"))
        assertEquals("lil nas x", TrackMatcher.primaryArtist("Lil Nas X"))
        assertEquals("x", TrackMatcher.primaryArtist(" X & Y"))
        val extra = TrackMatcher.rankedScored(listOf(song("Song", " X & Y")), TrackMatcher.Target("Song", "Y")).single()
        assertEquals(TrackMatcher.IdentityTier.EXTRA_ARTIST, extra.identityTier)
    }

    @Test
    fun aRareKanjiIsOneLetter() {
        assertFalse(TrackMatcher.sharesArtist("𠮷 太郎", "𠮷"))
        assertFalse(TrackMatcher.sharesArtist("𠮷野 家", "𠮷野家"))
        assertTrue(TrackMatcher.parseTitle("Song (𠮷𠮷)").context.isEmpty())
        // Nor is it Latin: the same album and runtime do not make up for the credit.
        val row = song("Stay With Me", "𠮷𠮷").copy(albumName = "A", durationText = "3:20")
        assertNull(TrackMatcher.score(row, TrackMatcher.Target("Stay With Me", "IU", 200, album = "A")))
    }

    @Test
    fun marksASpellingCanLeaveOutAreIgnoredAndNoOthers() {
        for ((a, b) in listOf(
            "שָׁלוֹם" to "שלום", "Mø" to "Mo", "Sơn" to "Son", "Ǽther" to "Æther", "ΟΔΟΣ" to "Οδός", "1️⃣" to "1", "밤 Café" to "밤 Cafe", "밤+낮" to "밤낮",
        )) {
            assertTrue(same(a, b), "$a / $b")
        }
        for ((a, b) in listOf("かき" to "がき", "ёлка" to "елка", "दिल" to "दल")) {
            assertFalse(same(a, b), "$a / $b")
        }
        assertTrue(TrackMatcher.sharesArtist("محمّد عبده", "محمد عبده"))
        assertTrue(TrackMatcher.sharesArtist("D´Angelo", "D'Angelo"))
        // The engines disagree on which capital sigma ends a word.
        assertEquals(TrackMatcher.foldLatin("ασ’β"), TrackMatcher.foldLatin("ας’β"))
    }

    // ── Official uploads named after their artist; the same cases as Desktop's trackMatcher.test.ts ──

    private fun core(title: String, artist: String = "") = TrackMatcher.parseTitle(title, artist).core

    @Test
    fun aSongNamedLikeItsArtistKeepsItsTitle() {
        for (title in listOf(
            "Crush", "Crush (크러쉬)", "Crush (크러쉬) - Crush (Official Audio)", "Crush (크러쉬) 'Crush' MV",
            "Crush (크러쉬) - Official Audio", "Crush (크러쉬) 'Official Audio'",
        )) {
            assertTrue(core(title, "크러쉬").startsWith("crush"), title)
        }
        assertEquals("비", core("비 (RAIN) '비'", "비"))
        // Both readings are "Crush", so no length is asked for.
        assertTrue(TrackMatcher.matches(song("Crush", "크러쉬"), "Crush (크러쉬) - Crush (Official Audio)", "크러쉬"))
    }

    @Test
    fun anApostropheInsideATitleIsReadAsBefore() {
        val title = "Don't Stop 'Til You Get Enough"
        for (artist in listOf("", "Michael Jackson", "Don't Stop")) assertEquals("dontstoptilyougetenough", core(title, artist))
        assertEquals("dontstoptilyougetenough", core("Michael Jackson '$title' Official Video", "Michael Jackson"))
        assertEquals("dontstop", core("IU 'Don't Stop' (Director's Cut) MV", "IU"))
    }

    @Test
    fun aNameComesOffOnlyOnProofThatItIsTheArtist() {
        val upload = "ISEGYE IDOL (이세계아이돌) ‘Smile For You’ (Official Audio)"
        assertEquals("isegyeidolsmileforyou", core(upload))
        assertEquals("isegyeidolsmileforyou", core(upload, "Other Singer"))
        assertEquals("nxde", core("(여자)아이들 ((G)I-DLE) 'Nxde' Official Music Video", "(G)I-DLE"))
        // A guest is not another name of the title, and a teaser or a live clip is not the song.
        assertEquals("soulmate", core("Soulmate (feat. IU) - Single (Official Audio)", "ZICO, IU"))
        assertEquals("soulmate", core("Soulmate (Zion.T feat. IU) - Single (Official Audio)", "IU"))
        assertEquals("iucelebritymvteaser", core("IU (아이유) 'Celebrity' MV Teaser", "IU"))
        assertEquals("iucelebrityliveclip", core("IU (아이유) 'Celebrity' Live Clip", "IU"))
        // "Official" in the name itself is no label, and a quote inside an aside opens nothing.
        assertEquals("official髭男dism", core("Official髭男dism (Official HIGE DANdism) - Pretender", "Official HIGE DANdism"))
        assertEquals("crush", core("Crush (From \"Movie\")", "Crush"))
    }

    @Test
    fun theDashFormIsHeldToTenSeconds() {
        val title = "Crush (크러쉬) - may i be your may (Official Audio)"
        val row = song("may i be your may", "크러쉬").copy(durationText = "2:58")
        fun hit(durationSec: Int? = null, uploadSec: Int? = null) =
            TrackMatcher.score(row, TrackMatcher.Target(title, "크러쉬", durationSec, isVideo = true, uploadSec = uploadSec)) != null
        assertTrue(hit(uploadSec = 188))
        assertFalse(hit(uploadSec = 189))
        assertTrue(hit(uploadSec = 168))
        assertFalse(hit(durationSec = 189))
        assertFalse(hit())
        // No length is not a length of zero: a few seconds' clip proves nothing by it (PC's `positive`).
        val clip = row.copy(durationText = "0:05")
        for (none in listOf(0, -1)) {
            assertNull(TrackMatcher.score(clip, TrackMatcher.Target(title, "크러쉬", isVideo = true, uploadSec = none)))
            assertNull(TrackMatcher.score(clip, TrackMatcher.Target(title, "크러쉬", 5, isVideo = true, uploadSec = none)))
        }
        assertFalse(TrackMatcher.matches(row.copy(durationText = null), title, "크러쉬", 178))
        // The upload as the row, and the upload against itself.
        assertTrue(TrackMatcher.matches(song(title, "크러쉬").copy(durationText = "3:08"), "may i be your may", "크러쉬", 178))
        assertFalse(TrackMatcher.matches(song(title, "크러쉬").copy(durationText = "3:09"), "may i be your may", "크러쉬", 178))
        assertTrue(TrackMatcher.matches(song(title, "크러쉬"), title, "크러쉬"))
        // Quoted titles, and an artist named without its alias, never needed the length.
        assertTrue(TrackMatcher.matches(song("Love wins all", "아이유"), "IU (아이유) 'Love wins all' MV", "아이유"))
        assertTrue(TrackMatcher.matches(row, title, "Crush, 크러쉬"))
        val nxde = song("Nxde", "(여자)아이들").copy(durationText = "2:58")
        assertTrue(TrackMatcher.matches(nxde, "(여자)아이들 - Nxde (Official Video)", "(여자)아이들", 200))
    }

    @Test
    fun theAudioOfAVideoIsHeldToTheLengthTheVideoHad() {
        val rows = listOf("Crush", "may i be your may").map { song(it, "크러쉬").copy(durationText = "2:58") }
        fun audioFor(seconds: Int?) = TrackMatcher.Target(
            "Crush (크러쉬) - may i be your may (Official Audio)", "크러쉬", seconds, isVideo = true,
        ).let { target ->
            TrackMatcher.bestOfficialAudioForVideo(rows, target).also { assertEquals(it, TrackMatcher.audioReplacement(rows, target)) }
        }?.title
        assertEquals("may i be your may", audioFor(178))
        assertEquals("may i be your may", audioFor(188))
        assertNull(audioFor(189))
        assertNull(audioFor(null))
    }
}
