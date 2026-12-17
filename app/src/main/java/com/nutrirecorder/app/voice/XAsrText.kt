package com.nutrirecorder.app.voice

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * SentencePiece's model file (a protobuf) as the "piece score" lines sherpa-onnx reads to spell
 * hotwords. The X-ASR archive ships only bpe.model; this gives the bpe.vocab it needs.
 */
object BpeVocab {

    /** One "piece\tscore" line per piece, in the model's order. */
    fun export(model: ByteArray): String {
        val out = StringBuilder()
        val reader = ProtoReader(model, 0, model.size)
        while (reader.hasMore()) {
            val (field, wire) = reader.key()
            // ModelProto.pieces (field 1) is the repeated SentencePiece message.
            if (field == 1 && wire == 2) {
                val (from, to) = reader.bytes()
                val (piece, score) = piece(model, from, to)
                require(piece.isNotEmpty() && piece.none { it.isWhitespace() }) { "Unexpected piece \"$piece\"" }
                out.append(piece).append('\t').append(score).append('\n')
            } else {
                reader.skip(wire)
            }
        }
        require(out.isNotEmpty()) { "No pieces in the model" }
        return out.toString()
    }

    /** SentencePiece: piece (1, string) and score (2, float). */
    private fun piece(data: ByteArray, from: Int, to: Int): Pair<String, Float> {
        var piece = ""
        var score = 0f
        val reader = ProtoReader(data, from, to)
        while (reader.hasMore()) {
            val (field, wire) = reader.key()
            when {
                field == 1 && wire == 2 -> reader.bytes().let { (a, b) -> piece = String(data, a, b - a, Charsets.UTF_8) }
                field == 2 && wire == 5 -> score = Float.fromBits(reader.fixed32())
                else -> reader.skip(wire)
            }
        }
        return piece to score
    }

    private class ProtoReader(private val data: ByteArray, private var at: Int, private val end: Int) {
        fun hasMore() = at < end

        fun key(): Pair<Int, Int> = varint().let { (it ushr 3).toInt() to (it and 7).toInt() }

        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(at < end && shift < 64) { "Truncated model" }
                val b = data[at++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b < 0x80) return result
                shift += 7
            }
        }

        fun bytes(): Pair<Int, Int> {
            val length = varint()
            require(length >= 0 && at + length <= end) { "Truncated model" }
            val from = at
            at += length.toInt()
            return from to at
        }

        fun fixed32(): Int {
            require(at + 4 <= end) { "Truncated model" }
            val v = (data[at].toInt() and 0xFF) or ((data[at + 1].toInt() and 0xFF) shl 8) or
                ((data[at + 2].toInt() and 0xFF) shl 16) or ((data[at + 3].toInt() and 0xFF) shl 24)
            at += 4
            return v
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> { require(at + 8 <= end) { "Truncated model" }; at += 8 }
                2 -> bytes()
                5 -> fixed32()
                else -> throw IllegalArgumentException("Unsupported field type $wire")
            }
        }
    }
}

/** Text handling around the X-ASR recognizer: hotwords in, transcripts out, where speech starts. */
object XAsrText {
    const val SAMPLE_RATE = 16_000
    private const val WORD_START = '▁'
    const val MAX_HOTWORDS = 200

    /**
     * The user's words as the recognizer's hotwords, one per line. X-ASR writes every Chinese
     * character as a word of its own ("▁燕"), so Chinese is spelled with spaces between characters;
     * Latin words go through its BPE pieces as they are. sherpa-onnx drops the whole list when one
     * entry has a piece it doesn't know, so an entry with a character the model lacks (digits, most
     * symbols, rare characters) is left out instead. Accents are dropped (açaí → acai) and a
     * capitalized name also comes lowercase ("Greek Yogurt" → "greek yogurt"; "BLT" stays), as the
     * model writes it mid-sentence.
     */
    fun hotwords(terms: List<String>, hasToken: (String) -> Boolean, limit: Int = MAX_HOTWORDS): String {
        val lines = LinkedHashSet<String>()
        for (term in terms) {
            if (lines.size >= limit) break
            val spelled = spell(term, hasToken) ?: continue
            lines += spelled
            val lower = spelled.split(' ').joinToString(" ") { word -> if (word.drop(1).any { it.isLowerCase() }) word.lowercase() else word }
            if (lower != spelled && lines.size < limit) lines += lower
        }
        return lines.joinToString("\n")
    }

    /** [term] as the recognizer spells it, or null when it has something the model can't write. */
    internal fun spell(term: String, hasToken: (String) -> Boolean): String? {
        val folded = Normalizer.normalize(term, Normalizer.Form.NFD).replace(MARKS, "")
        val words = ArrayList<String>()
        val latin = StringBuilder()
        fun endWord() {
            if (latin.isNotEmpty()) { words += latin.toString(); latin.setLength(0) }
        }
        // Every letter must be one of the model's pieces, alone or starting a word.
        fun known(c: Char) = hasToken(c.toString()) || hasToken("$WORD_START$c")
        for (c in folded) {
            when {
                c in 'a'..'z' || c in 'A'..'Z' -> if (known(c)) latin.append(c) else return null
                // Inside a word only: "don't", "stir-fry".
                (c == '\'' || c == '-') && latin.isNotEmpty() -> if (known(c)) latin.append(c) else return null
                c.isWhitespace() || c == '/' -> endWord()
                VoiceCorrector.isHan(c) && !c.isSurrogate() -> {
                    endWord()
                    if (!hasToken("$WORD_START$c")) return null
                    words += c.toString()
                }
                else -> return null
            }
        }
        endWord()
        val cleaned = words.map { it.trimEnd('\'', '-') }.filter { it.isNotEmpty() }
        return cleaned.joinToString(" ").takeIf { it.isNotEmpty() }
    }

    /** The recognizer's text: word marks to spaces, none between Chinese characters or before Chinese punctuation. */
    fun clean(raw: String): String {
        val spaced = raw.replace(WORD_START, ' ').trim().replace(SPACES, " ")
        val out = StringBuilder()
        for ((i, c) in spaced.withIndex()) {
            if (c == ' ') {
                val before = spaced.getOrNull(i - 1)
                val after = spaced.getOrNull(i + 1)
                if (before != null && after != null && joinsTight(before) && joinsTight(after)) continue
                if (after != null && (after in ",.!?;:" || after in CJK_PUNCTUATION)) continue
                if (before != null && before in CJK_PUNCTUATION) continue
            }
            out.append(c)
        }
        return out.toString()
    }

    private fun joinsTight(c: Char) = VoiceCorrector.isHan(c) || c in CJK_PUNCTUATION

    /**
     * Where to start decoding a stretch the voice detector found at [vadStart]. Quiet speech
     * crosses the detector's threshold late and the first syllables fall outside its stretch, so
     * this looks back through the audio for where the sound actually rose above the noise floor
     * (a frame 12 dB over it, pauses up to 0.25 s), then keeps 0.3 s more. Never earlier than
     * [notBefore] (the end of the previous stretch, or the start), nor more than 3 s back.
     *
     * [audio] holds every sample from the start of the session; the indexes count from there.
     */
    fun onset(audio: FloatArray, length: Int, vadStart: Int, notBefore: Int): Int {
        val frame = SAMPLE_RATE / 100
        val lowest = max(max(notBefore, 0), vadStart - 3 * SAMPLE_RATE)
        if (vadStart <= lowest || length < frame) return max(lowest, min(vadStart, length))
        val floor = noiseFloor(audio, length, frame)
        var at = min(vadStart, length)
        var speechFrom = at
        var gap = 0
        while (at - frame >= lowest) {
            at -= frame
            if (rms(audio, at, frame) > floor * 4f) {
                speechFrom = at
                gap = 0
            } else {
                gap += frame
                if (gap > SAMPLE_RATE / 4) break
            }
        }
        return max(lowest, speechFrom - SAMPLE_RATE * 3 / 10)
    }

    /**
     * The 10th percentile of the frames' loudness: the background, not the speech. Digital silence
     * (a microphone warming up gives exact zeros) isn't background and is left out.
     */
    private fun noiseFloor(audio: FloatArray, length: Int, frame: Int): Float {
        val levels = FloatArray(length / frame) { rms(audio, it * frame, frame) }.filter { it > 1e-6f }.sorted()
        if (levels.isEmpty()) return 1e-5f
        return max(levels[levels.size / 10], 1e-5f)
    }

    fun rms(audio: FloatArray, from: Int, count: Int): Float {
        var sum = 0.0
        for (i in from until from + count) sum += audio[i] * audio[i]
        return sqrt(sum / count).toFloat()
    }

    private val MARKS = Regex("\\p{Mn}+")
    private val SPACES = Regex("\\s+")
    private const val CJK_PUNCTUATION = "，。！？；：、（）《》「」『』"
}
