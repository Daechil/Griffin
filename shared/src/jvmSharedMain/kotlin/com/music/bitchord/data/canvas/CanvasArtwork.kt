package com.music.bitchord.data.canvas

import com.music.bitchord.data.foldLatin
import com.music.bitchord.data.normalizeMusicText
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.strip

/**
 * Which provider a clip came from — read in one place, by
 * [CanvasArtworkPlayer][com.music.bitchord.ui.player.CanvasArtworkPlayer]'s
 * caller, to decide whether the backdrop should keep re-tinting itself off
 * the clip as it loops rather than settling on its first frame. See that
 * call site for why Spotify's Canvas gets the periodic re-tint and the other
 * three don't.
 */
enum class CanvasSource { SPOTIFY, APPLE, OTHER }

/**
 * A looping video that stands in for a track's cover art — what Spotify calls
 * a Canvas and Apple calls motion artwork.
 *
 * [url] is what the player mounts; [fallbackUrl] is tried once if that errors,
 * which is how the Apple provider hands over a second rendition of the same
 * clip when the preferred one won't decode. The three metadata fields are not
 * decoration: providers search by free text and will happily return the wrong
 * album's clip, so [matches] re-checks the answer against what's playing.
 */
data class CanvasArtwork(
    val url: String,
    val fallbackUrl: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val source: CanvasSource = CanvasSource.OTHER,
    /**
     * The same clip framed 3:4, when the provider has one. Only the phone
     * player takes it (it runs the clip under the whole screen); everywhere
     * else keeps the square [url].
     */
    val portraitUrl: String? = null,
) {
    /**
     * Whether this clip really belongs to the track we asked about.
     *
     * Title and artists must match exactly once punctuation, case and accents
     * are stripped, in any script — a near miss here is a different song by the
     * same artist, which is the one failure mode users notice. The album is only
     * held to that standard when both sides know it: BitChord resolves a track's album
     * asynchronously after the player opens, and a track queued from search
     * may never get one, so requiring it outright would mean no canvas at all
     * for most of a session.
     */
    fun matches(wantTitle: String, wantArtist: String, wantAlbum: String?): Boolean {
        val titleOk = title == null || wantTitle.isBlank() || sameCanvasName(title, wantTitle)
        val artistOk = artist == null || wantArtist.isBlank() || canvasArtistsMatch(wantArtist, artist)
        val albumOk = album.isNullOrBlank() || wantAlbum.isNullOrBlank() || sameCanvasAlbum(album, wantAlbum)
        return titleOk && artistOk && albumOk
    }

    /** KO: [matches] for an album page, whose clip carries the album's name as its title too. */
    fun matchesAlbum(wantAlbum: String, wantArtist: String): Boolean =
        copy(title = null).matches("", wantArtist, wantAlbum)
}

// KO: from here on, names are compared in every script, as on the desktop (coverGolden.json)
private val NOT_IN_NAMES = Regex("""[^\p{L}\p{N}\p{Mn}\p{Mc}]+""")

/**
 * Case, accents and punctuation all differ between YouTube Music, Apple and
 * Tidal for the same release — "Beyoncé - CRAZY IN LOVE (feat. JAY-Z)" against
 * "Beyonce Crazy in Love feat Jay Z". Fold all three away before comparing.
 */
fun String.normalizeForMatch(): String =
    foldLatin(normalizeMusicText(this))
        .replace(NOT_IN_NAMES, " ")
        .split(' ')
        .map(::strip)
        .filter { it.isNotEmpty() }
        .joinToString(" ")

private const val CJK = """[\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF]"""

/**
 * On normalized text. An "x" with no spaces around it only joins two CJK names
 * ("소유X정기고"), and one ahead of another separator ends a name ("Lil Nas X & …").
 */
private val ARTIST_SEPARATORS = Regex(
    """[,、&]|\s+[×x]\s+(?!\s|[,、&]|(?:feat|ft|featuring|with)(?![a-z0-9_]))|(?<=$CJK)[×x](?=$CJK)""" +
        """|(?<![a-z0-9_])(?:feat|ft|featuring|with)(?![a-z0-9_])\.?""",
)

private fun creditsOf(raw: String): List<String> =
    normalizeMusicText(raw).trim().split(ARTIST_SEPARATORS).filter { it.normalizeForMatch().isNotEmpty() }

/**
 * One credit string into its individual artists. Every service picks its own
 * separator — commas, ampersands, "feat.", a bare "x" between collaborators —
 * so comparing the joined strings would fail on formatting alone.
 */
fun splitArtists(raw: String): List<String> = creditsOf(raw).map { it.normalizeForMatch() }

private val BRACKETED = Regex("""[(\[][^()\[\]]*[)\]]""")

private fun withoutAsides(raw: String): String =
    normalizeMusicText(raw).replace(BRACKETED, " ").normalizeForMatch()

private val LATIN_WORD = Regex("[a-z0-9]+")
private val LATIN_LETTER = Regex("[a-z]")
private val NOT_LATIN = Regex("[^a-z0-9]")

/**
 * The Latin and the other half of a normalized name printed in two scripts
 * ("아이유 iu"). None when a single word mixes them: "mc몽" is one name.
 */
private fun scriptHalves(name: String): List<String> {
    val words = name.split(' ')
    if (words.any { LATIN_LETTER.containsMatchIn(it) && NOT_LATIN.containsMatchIn(it) }) return emptyList()
    val latin = words.filter { LATIN_WORD.matches(it) }.joinToString(" ")
    val native = words.filterNot { LATIN_WORD.matches(it) }.joinToString(" ")
    return if (LATIN_LETTER.containsMatchIn(latin) && native.isNotEmpty()) listOf(latin, native) else emptyList()
}

/** Every way one artist is written: in full, without the aside, and in either script. */
private fun creditForms(raw: String): List<String> {
    val full = raw.normalizeForMatch()
    return (listOf(full, withoutAsides(raw)) + scriptHalves(full)).filter { it.isNotEmpty() }
}

/** Whether every artist of [want] is credited in [found], or both lines are the same name: "Earth, Wind & Fire". */
fun canvasArtistsMatch(want: String, found: String): Boolean {
    val credited = (listOf(found) + creditsOf(found)).flatMapTo(mutableSetOf(), ::creditForms)
    val wanted = creditsOf(want)
    if (wanted.isNotEmpty() && wanted.all { artist -> creditForms(artist).any { it in credited } }) return true
    val whole = want.normalizeForMatch()
    return whole.isNotEmpty() && whole == found.normalizeForMatch()
}

private val EDITION_ASIDES =
    setOf("deluxe", "expanded", "remastered", "remaster", "edition", "repackage", "bonus", "single", "ep", "ost")

/**
 * Both titles of "밤편지 (Through the Night)": an aside in another script than
 * the title is its translation, unless it names a take, a singer or an edition.
 */
private fun translatedTitles(raw: String): List<String> {
    val outside = withoutAsides(raw)
    val full = raw.normalizeForMatch()
    if (outside == full) return emptyList()
    val parts = TrackMatcher.parseTitle(raw)
    if (parts.versions.isNotEmpty() || parts.voices.isNotEmpty() || full.split(' ').any { it in EDITION_ASIDES }) {
        return emptyList()
    }
    return scriptHalves(full).takeIf { outside in it }.orEmpty()
}

/** Whether two titles, or two albums, are the same. One made of symbols only has to be printed the same: "?" is not "=". */
fun sameCanvasName(a: String, b: String): Boolean {
    val x = a.normalizeForMatch()
    val y = b.normalizeForMatch()
    if (x.isEmpty() && y.isEmpty()) {
        val printed = normalizeMusicText(a).trim()
        return printed.isNotEmpty() && printed == normalizeMusicText(b).trim()
    }
    if (x.isEmpty() || y.isEmpty()) return false
    val ta = translatedTitles(a)
    val tb = translatedTitles(b)
    // Both halves have to agree: "Queencard (퀸카)" is "퀸카 (Queencard)", "사랑 (Love)" is not "이별 (Love)".
    return x == y || y in ta || x in tb || (ta.isNotEmpty() && ta == tb)
}

private const val DASHES = "-\u2010\u2012\u2013\u2014\u2015\u2212"
private val RELEASE_KINDS = listOf("single", "ep")

/**
 * An album's name and the kind of release Apple prints after it ("lulu. - Single"), null when
 * it prints none. Only the word after a spaced dash is one, and never when no name is left.
 */
private fun releaseOf(album: String): Pair<String, String?> {
    val text = normalizeMusicText(album).trim()
    val kind = RELEASE_KINDS.firstOrNull(text::endsWith) ?: return text to null
    val dashed = text.dropLast(kind.length).trimEnd()
    val spaced = dashed.dropLast(1)
    val name = spaced.trimEnd()
    return if (dashed.isNotEmpty() && dashed.last() in DASHES && name.isNotEmpty() && name != spaced) name to kind else text to null
}

/**
 * Whether two albums are the same, when one of them may not say that it is a single or an EP.
 * A single is not the EP of its name, and "? - Single" is not "! - Single".
 */
fun sameCanvasAlbum(a: String, b: String): Boolean {
    val (x, kindX) = releaseOf(a)
    val (y, kindY) = releaseOf(b)
    if (sameCanvasName(a, b) && x.normalizeForMatch().isNotEmpty() && y.normalizeForMatch().isNotEmpty()) return true
    return (kindX == null || kindY == null || kindX == kindY) && sameCanvasName(x, y)
}

/** Whether one name is part of the other. A name with no letters is part of nothing. */
fun canvasNamesOverlap(a: String, b: String): Boolean {
    val x = a.normalizeForMatch()
    val y = b.normalizeForMatch()
    return x.isNotEmpty() && y.isNotEmpty() && (x in y || y in x)
}

/**
 * Whether a search row is the track or release asked for, for the services that
 * name both (Spotify, Tidal). Unlike [CanvasArtwork.matches], a name missing on
 * either side is a refusal: there are more rows to look at.
 */
fun canvasMatches(foundName: String, foundArtists: List<String>, wantName: String, wantArtist: String): Boolean =
    sameCanvasName(foundName, wantName) && canvasArtistsMatch(wantArtist, foundArtists.joinToString(", "))

/** KO: [canvasMatches] for a row that is an album. */
fun canvasAlbumMatches(foundAlbum: String, foundArtists: List<String>, wantAlbum: String, wantArtist: String): Boolean =
    sameCanvasAlbum(foundAlbum, wantAlbum) && canvasArtistsMatch(wantArtist, foundArtists.joinToString(", "))
