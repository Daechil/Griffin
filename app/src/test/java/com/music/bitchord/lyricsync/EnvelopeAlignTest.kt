package com.music.bitchord.lyricsync

import com.music.bitchord.lyricsync.EnvelopeAlign.PER_SEC
import com.music.bitchord.lyricsync.EnvelopeAlign.RATE
import com.music.bitchord.lyricsync.EnvelopeAlign.Unknown
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

/** deltaGolden.fixture.json is the PC app's own, byte for byte: both have to give its answers. */
class EnvelopeAlignTest {

    private val file = File("src/test/resources/deltaGolden.fixture.json")
    private val golden = Json.parseToJsonElement(file.readText()).jsonObject
    private val within = golden.getValue("tolerance").jsonObject.getValue("value").jsonPrimitive.double
    private val curves = golden.getValue("curves").jsonObject.mapValues { (_, hex) -> unhex(hex.jsonPrimitive.content).map { it / 65_535.0 } }

    private fun unhex(text: String) = text.chunked(4).map { it.toInt(16) }

    private fun JsonObject.name() = getValue("name").jsonPrimitive.content

    /** Pieces of the kept curves put one after the other; the curve "" is silence. */
    private fun side(pieces: JsonElement): DoubleArray = pieces.jsonArray.flatMap { piece ->
        val (curve, from, points) = piece.jsonArray.map { it.jsonPrimitive }
        if (curve.content.isEmpty()) List(points.int) { 0.0 } else curves.getValue(curve.content).subList(from.int, from.int + points.int)
    }.toDoubleArray()

    @Test
    fun `the shared file is the PC app's, to the byte`() {
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("5be11db2249ff0b2e69b624c5688f1da37c6a97741fb699774a1d401c5079471", hash)
    }

    @Test
    fun `every curve is the PC app's`() {
        val cases = golden.getValue("envelopes").jsonArray.map { it.jsonObject }
        assertEquals(3, cases.size)
        for (case in cases) {
            val samples = unhex(case.getValue("pcm").jsonPrimitive.content).map { (if (it >= 0x8000) it - 0x10000 else it) / 32_768f }.toFloatArray()
            val expected = case.getValue("expect").jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
            assertArrayEquals(case.name(), expected, EnvelopeAlign.envelope(samples), within)
        }
    }

    @Test
    fun `every answer is the PC app's`() {
        val cases = golden.getValue("pairs").jsonArray.map { it.jsonObject }
        assertEquals(20, cases.size)
        for (case in cases) {
            val expected = case.getValue("expect").jsonObject
            val answer = EnvelopeAlign.compare(side(case.getValue("youtube")), side(case.getValue("lossless")))
            val halves = expected.getValue("halvesMs") as JsonArray
            assertEquals(case.name(), expected.getValue("ms").jsonPrimitive.intOrNull, answer.ms)
            assertEquals(case.name(), expected.getValue("unknown").jsonPrimitive.contentOrNull, answer.unknown?.name?.lowercase())
            assertEquals(case.name(), expected.getValue("bestMs").jsonPrimitive.intOrNull, answer.bestMs)
            assertEquals(case.name(), halves[0].jsonPrimitive.intOrNull to halves[1].jsonPrimitive.intOrNull, answer.halvesMs)
            for ((key, value) in listOf("likeness" to answer.likeness, "rival" to answer.rival)) {
                val wanted = expected.getValue(key).jsonPrimitive.doubleOrNull
                if (wanted == null) assertNull(case.name(), value) else assertEquals(case.name(), wanted, value!!, within)
            }
        }
    }

    @Test
    fun `a curve stays in step to its end, and ends with its last whole window`() {
        assertEquals(997, EnvelopeAlign.envelope(FloatArray(10 * RATE)).size)
        assertEquals(2_997, EnvelopeAlign.envelope(FloatArray(30 * RATE)).size)
        assertEquals("only the beginning", 2_997, EnvelopeAlign.envelope(FloatArray(90 * RATE)).size)
        assertEquals(0, EnvelopeAlign.envelope(FloatArray(440)).size)
        // Steps of a whole 110 samples would find this 0.07 s off.
        val late = EnvelopeAlign.envelope(FloatArray(30 * RATE) { if (it >= 29.5 * RATE && it < 29.54 * RATE) 1f else 0f })
        assertEquals(1.0, late[2_950], 0.01)
        assertEquals(0.0, late[2_945], 0.0)
    }

    @Test
    fun `the same sound later in the lossless one is a positive difference`() {
        val song = noise(7)
        val padded = FloatArray(RATE) + song
        val (youtube, lossless) = EnvelopeAlign.envelope(song) to EnvelopeAlign.envelope(padded)
        assertEquals(1_000, EnvelopeAlign.compare(youtube, lossless).ms)
        assertEquals(-1_000, EnvelopeAlign.compare(lossless, youtube).ms)
    }

    @Test
    fun `a silent half is asked how loud it is before anything is divided by it`() {
        val song = EnvelopeAlign.envelope(noise(7))
        val half = DoubleArray(song.size) { if (it < 1_400 || it >= 2_940) song[it] else 0.0 }
        val answer = EnvelopeAlign.compare(half, half)
        assertEquals(0, answer.ms)
        assertEquals(0 to null, answer.halvesMs)
        val silence = EnvelopeAlign.compare(DoubleArray(2_997), DoubleArray(2_997))
        assertEquals(EnvelopeAlign.Answer(unknown = Unknown.QUIET), silence)
        assertEquals(Unknown.SHORT, EnvelopeAlign.compare(DoubleArray(0), DoubleArray(0)).unknown)
    }

    @Test
    fun `a move nothing can be said about is left out, not called unlike`() {
        val flat = DoubleArray(1_000) { 0.5 }
        assertTrue(EnvelopeAlign.correlateAll(flat, flat, 10, 800).all { it.isNaN() })
        val song = EnvelopeAlign.envelope(noise(7))
        val all = EnvelopeAlign.correlateAll(song, song, 600, 2_500)
        assertEquals(1_201, all.size)
        assertEquals("too little overlap", listOf(true, false, false, true), listOf(102, 103, 1_097, 1_098).map { all[it].isNaN() })
        assertEquals(1.0, all[600], 1e-9)
    }

    /** 30 s of a hiss whose loudness changes at random every tenth of a second or so. */
    private fun noise(seed: Int): FloatArray {
        val random = Random(seed)
        val levels = FloatArray(30 * PER_SEC / 7 + 2) { 0.05f + random.nextFloat() * 0.6f }
        return FloatArray(30 * RATE) { (random.nextFloat() * 2 - 1) * levels[it * PER_SEC / RATE / 7] }
    }
}
