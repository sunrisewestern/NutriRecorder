package com.nutrirecorder.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.sin

class XAsrTextTest {

    // ---- protobuf helpers for a tiny SentencePiece model ---- //

    private fun ByteArrayOutputStream.varint(value: Long) {
        var v = value
        while (v >= 0x80) { write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
        write(v.toInt())
    }

    private fun piece(text: String, score: Float, type: Int = 1): ByteArray = ByteArrayOutputStream().apply {
        val bytes = text.toByteArray(Charsets.UTF_8)
        varint((1L shl 3) or 2); varint(bytes.size.toLong()); write(bytes)
        varint((2L shl 3) or 5)
        val bits = score.toRawBits()
        for (i in 0 until 4) write((bits ushr (8 * i)) and 0xFF)
        varint((3L shl 3) or 0); varint(type.toLong())
    }.toByteArray()

    private fun model(vararg pieces: Pair<String, Float>): ByteArray = ByteArrayOutputStream().apply {
        for ((text, score) in pieces) {
            val p = piece(text, score)
            varint((1L shl 3) or 2); varint(p.size.toLong()); write(p)
        }
        // trainer_spec (field 2), skipped.
        val spec = byteArrayOf(0x08, 0x01)
        varint((2L shl 3) or 2); varint(spec.size.toLong()); write(spec)
    }.toByteArray()

    @Test fun vocabListsPiecesAndScoresInOrder() {
        val vocab = BpeVocab.export(model("<blk>" to 0f, "▁燕" to 0f, "▁the" to -3.4108605f, "s" to -3.2667055f))
        assertEquals(listOf("<blk>\t0.0", "▁燕\t0.0", "▁the\t-3.4108605", "s\t-3.2667055"), vocab.trimEnd().lines())
    }

    @Test(expected = IllegalArgumentException::class)
    fun truncatedModelIsRejected() {
        val bytes = model("▁a" to -1f)
        BpeVocab.export(bytes.copyOf(bytes.size - 5))
    }

    // ---- hotwords ---- //

    // Like X-ASR: every letter, ' and - as pieces; Chinese characters only as words of their own.
    private val tokens = setOf("▁燕", "▁麦", "▁粥", "▁螺", "▁蛳", "▁粉", "▁酸", "▁奶", "'", "-") + ('a'..'z').map { "$it" } + ('A'..'Z').map { "$it" }
    private fun spell(term: String) = XAsrText.spell(term) { it in tokens }

    @Test fun chineseIsSpelledCharacterByCharacter() {
        assertEquals("燕 麦 粥", spell("燕麦粥"))
        assertEquals("Skyr 酸 奶", spell("Skyr酸奶"))
    }

    @Test fun latinWordsKeepTheirSpellingWithoutAccents() {
        assertEquals("Acai bowl", spell("Açaí bowl"))
        assertEquals("stir-fry", spell("stir-fry"))
        assertEquals("Ben and Jerry's", spell("Ben and Jerry's"))
        assertEquals("salt pepper", spell("salt / pepper"))
    }

    @Test fun aLetterTheModelLacksLeavesTheTermOut() {
        assertNull(XAsrText.spell("Quinoa") { it != "Q" && it != "▁Q" && it in tokens })
        assertEquals("quinoa", XAsrText.spell("quinoa") { it != "Q" && it in tokens })
        assertNull(XAsrText.spell("stir-fry") { it != "-" && it in tokens })
    }

    @Test fun termsTheModelCannotWriteAreLeftOut() {
        // No digits among X-ASR's pieces; a character it lacks; symbols.
        assertNull(spell("2% milk"))
        assertNull(spell("7 Up"))
        assertNull(spell("饺子"))
        assertNull(spell("M&M's"))
        assertNull(spell("   "))
    }

    @Test fun capitalizedNamesAlsoComeLowercaseAndTheListIsCapped() {
        val lines = XAsrText.hotwords(listOf("Overnight oats", "燕麦粥", "BLT", "2% milk", "overnight oats", "Greek Yogurt", "BLT Sandwich", "螺蛳粉"), { it in tokens }).lines()
        assertEquals(listOf("Overnight oats", "overnight oats", "燕 麦 粥", "BLT", "Greek Yogurt", "greek yogurt", "BLT Sandwich", "BLT sandwich", "螺 蛳 粉"), lines)
        val many = (0 until 300).map { i -> "food " + ('a' + i % 26) + ('a' + i / 26) }
        assertEquals(XAsrText.MAX_HOTWORDS, XAsrText.hotwords(many, { true }).lines().size)
        assertEquals("", XAsrText.hotwords(listOf("2% milk"), { true }))
    }

    // ---- recognizer text ---- //

    @Test fun cleanJoinsChineseAndKeepsEnglishSpaced() {
        assertEquals("我早上吃了燕麦粥。", XAsrText.clean("▁我▁早▁上▁吃▁了▁燕▁麦▁粥▁。"))
        assertEquals("我早上吃了燕麦粥。", XAsrText.clean(" 我 早 上 吃 了 燕 麦 粥 。"))
        assertEquals("I had skyr, with honey.", XAsrText.clean("▁I▁had▁skyr▁,▁with▁honey▁."))
        assertEquals("中午吃了 Caesar salad，还喝了拿铁", XAsrText.clean("中 午 吃 了 Caesar salad ， 还 喝 了 拿 铁"))
        assertEquals("", XAsrText.clean("  "))
    }

    // ---- where speech starts ---- //

    private val rate = XAsrText.SAMPLE_RATE

    private fun audio(seconds: Double, vararg speech: Pair<Double, Double>, loud: Float = 0.3f, noise: Float = 0.001f): FloatArray {
        val samples = FloatArray((seconds * rate).toInt())
        for (i in samples.indices) {
            val t = i.toDouble() / rate
            val voiced = speech.any { (from, to) -> t >= from && t < to }
            samples[i] = (if (voiced) loud else noise) * sin(2 * PI * 220 * t).toFloat()
        }
        return samples
    }

    @Test fun onsetFindsQuietSpeechBeforeTheDetector() {
        // Speech from 1.0 s; the detector only noticed it at 1.6 s.
        val a = audio(4.0, 1.0 to 3.0, loud = 0.02f)
        val start = XAsrText.onset(a, a.size, (1.6 * rate).toInt(), 0)
        assertEquals(0.7 * rate, start.toDouble(), 0.02 * rate)
    }

    @Test fun onsetKeepsAShortPreRollInSilence() {
        val a = audio(4.0, 2.0 to 3.0)
        val start = XAsrText.onset(a, a.size, 2 * rate, 0)
        assertEquals(1.7 * rate, start.toDouble(), 0.02 * rate)
    }

    @Test fun onsetNeverGoesBackPastThePreviousStretchOrThreeSeconds() {
        val a = audio(10.0, 2.0 to 10.0)
        assertEquals(5 * rate, XAsrText.onset(a, a.size, 8 * rate, 0))
        assertEquals(13 * rate / 2, XAsrText.onset(a, a.size, 8 * rate, 13 * rate / 2))
        val early = audio(3.0, 0.0 to 1.0)
        assertEquals(0, XAsrText.onset(early, early.size, rate / 2, 0))
    }

    @Test fun digitalSilenceAtTheStartDoesNotPullTheBackgroundIn() {
        // The first 0.5 s are exact zeros (the microphone warming up), then room noise, speech at 2 s.
        val a = audio(4.0, 2.0 to 3.0, noise = 0.003f)
        for (i in 0 until rate / 2) a[i] = 0f
        val start = XAsrText.onset(a, a.size, 2 * rate, 0)
        assertEquals(1.7 * rate, start.toDouble(), 0.02 * rate)
    }

    @Test fun onsetStopsAtALongPause() {
        // Earlier speech ended 1 s before this stretch: the pause (> 0.25 s) stops the search.
        val a = audio(5.0, 1.0 to 2.0, 3.0 to 4.0)
        val start = XAsrText.onset(a, a.size, 3 * rate, 0)
        assertEquals(2.7 * rate, start.toDouble(), 0.02 * rate)
    }

    @Test fun levelSpansSilenceToLoud() {
        assertEquals(0f, XAsrVoiceEngine.levelOf(0f), 0f)
        assertEquals(1f, XAsrVoiceEngine.levelOf(0.5f), 0f)
        assertTrue(XAsrVoiceEngine.levelOf(0.01f) in 0.2f..0.8f)
    }
}
