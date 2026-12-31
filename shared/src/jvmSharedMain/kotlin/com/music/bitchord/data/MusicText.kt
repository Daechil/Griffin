package com.music.bitchord.data

import java.text.Normalizer
import java.util.Locale

/*
 * How a title or a credit is spelled out for comparing, in any script. The same
 * rules as Desktop's musicText.ts, step for step.
 *
 * The phone runs them on ICU and the tests on the JVM, so only what both read
 * alike is used: \p{L}, \p{N}, \p{Mn}, \p{Mc} and characters written out as
 * ranges. No \b, \p{Punct} or script names (the last need Android 10).
 */

private val DROPPED_SIGNS = Regex("""[\u2122\u2120]""") // ™ ℠

/**
 * Marks a spelling may carry or leave out: Hebrew points, Arabic vowel signs,
 * the nukta of Devanagari and Gurmukhi, and the emoji variation selectors.
 */
private val OPTIONAL_MARKS = Regex(
    """[\u0591-\u05BD\u05BF\u05C1\u05C2\u05C4\u05C5\u05C7\u0610-\u061A\u064B-\u065F\u0670""" +
        """\u06D6-\u06DC\u06DF-\u06E4\u06E7\u06E8\u06EA-\u06ED\u093C\u0A3C\uFE0E\uFE0F]""",
)

/** Spaces that `\s` does not cover on every engine. */
private val ODD_SPACES = Regex("""[\u0085\u1680\u2028\u2029\uFEFF]""")

/** The one spelling of [text] for case, width and optional marks. The order of the steps matters. */
internal fun normalizeMusicText(text: String): String =
    Normalizer.normalize(
        text
            .replace('\u00B4', '\'') // before NFKC, which turns ´ into a space and a loose accent
            .replace(DROPPED_SIGNS, ""), // before NFKC, which turns ™ into "TM"
        Normalizer.Form.NFKC,
    )
        .lowercase(Locale.ROOT)
        .replace("i\u0307", "i") // what lowercasing leaves of İ
        .replace(OPTIONAL_MARKS, "")
        .replace('\u0901', '\u0902') // Devanagari candrabindu, also written as anusvara
        .replace(ODD_SPACES, " ")

/** Accents after a Latin or Greek letter only: が must not become か, nor й become и. */
private val ACCENTS = Regex("""([A-Za-z\u00C0-\u024F\u0391-\u03C9])[\u0300-\u036F]+""")

/** Latin letters whose stroke is part of the letter, so NFD leaves them whole. */
private val STROKED = mapOf("đ" to "d", "ħ" to "h", "ı" to "i", "ł" to "l", "ø" to "o", "ŧ" to "t")
private val STROKED_LETTER = Regex("[đħıłøŧ]")

/** [text], already normalized, without its Latin and Greek accents. */
internal fun foldLatin(text: String): String =
    Normalizer.normalize(
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(ACCENTS, "$1")
            .replace(STROKED_LETTER) { STROKED.getValue(it.value) },
        Normalizer.Form.NFKC,
    )

private val NOT_IN_WORDS = Regex("""[^\p{L}\p{N}\p{Mn}\p{Mc}]""")
private val LOOSE_MARKS = Regex("""^[\p{Mn}\p{Mc}]+""")

/** The letters and digits of [word] with the marks written on them, and no mark left without a letter. */
internal fun strip(word: String): String = word.replace(NOT_IN_WORDS, "").replace(LOOSE_MARKS, "")
