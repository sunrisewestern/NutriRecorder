package com.nutrirecorder.app.voice

import java.text.Normalizer

/**
 * Fixes mis-heard words in a transcript against the user's dictionary (their foods, meals and own
 * words). Turning a right word into a wrong one is worse than leaving a mishearing, so it only
 * replaces a span that sounds or spells like exactly one dictionary entry, never cuts into a
 * dictionary word that is already there, and leaves short words to the recognizer's own biasing:
 *
 * - Chinese: three characters with the same pinyin and tones as a dictionary word become it
 *   (艳麦粥 → 燕麦粥). Four or more need the same pinyin, tones ignored, and also match common accent
 *   merges (zh/z, ch/c, sh/s, n/l, -ng/-n). Two-character words are never rewritten: too many
 *   everyday words sound alike (肌肉 and 鸡肉).
 * - Latin script: words that spell a dictionary entry apart from spaces, hyphens, accents and case
 *   become it ("oat meal" → "oatmeal", "acai bowl" → "açaí bowl").
 *
 * [pinyinOf] gives one Chinese character's pinyin with its tone (mark or digit), or null.
 */
class VoiceCorrector(terms: List<String>, private val pinyinOf: (Char) -> String?) {

    data class Fix(val heard: String, val term: String)
    data class Result(val text: String, val fixes: List<Fix>)

    private class Replacement(val start: Int, val end: Int, val term: String)

    // ---- Chinese index ----
    private val hanTerms = HashSet<String>()
    private val byPinyin = HashMap<String, String?>()
    private var maxHanLength = 0

    // ---- Latin index ----
    private val byCompact = HashMap<String, String?>()
    private var maxWords = 1

    init {
        // Two different words that sound or spell alike are ambiguous: neither is used for that
        // key (stored as null).
        fun HashMap<String, String?>.offer(key: String, term: String) {
            if (!containsKey(key)) put(key, term) else if (get(key) != term) put(key, null)
        }
        for (raw in terms) {
            val term = raw.trim()
            if (term.isEmpty()) continue
            val han = term.filterNot { it.isWhitespace() }
            if (han.length in 2..MAX_HAN && han.all(::isHan)) {
                hanTerms += han
                maxHanLength = maxOf(maxHanLength, han.length)
                hanKeys(han)?.forEach { byPinyin.offer(it, han) }
                continue
            }
            if (term.any(::isHan)) continue
            // Symbols are dropped when comparing ("2% milk" would claim "2 milk"): such terms are left to biasing.
            if (term.any { !it.isLetterOrDigit() && !it.isWhitespace() && it !in "-'’" }) continue
            val words = latinWords(term)
            if (words.isEmpty() || words.size >= MAX_WINDOW || words.joinToString("").length < 3) continue
            maxWords = maxOf(maxWords, words.size)
            byCompact.offer(compact(words), term)
        }
    }

    fun correct(text: String): Result {
        val found = ArrayList<Replacement>()
        correctHan(text, found)
        correctLatin(text, found)
        if (found.isEmpty()) return Result(text, emptyList())
        found.sortBy { it.start }
        val out = StringBuilder()
        var at = 0
        val fixes = ArrayList<Fix>()
        for (r in found) {
            out.append(text, at, r.start).append(r.term)
            fixes += Fix(text.substring(r.start, r.end), r.term)
            at = r.end
        }
        out.append(text, at, text.length)
        return Result(out.toString(), fixes)
    }

    // ---- Chinese ---- //

    /** Lookup keys for [s], strictest first; null when it is too short to rewrite or a character has no pinyin. */
    private fun hanKeys(s: String): List<String>? {
        if (s.length < 3) return null
        val syllables = s.map { c -> pinyinOf(c)?.lowercase()?.takeIf { it.isNotBlank() } ?: return null }
        return if (s.length == 3) {
            listOf("T:" + syllables.joinToString(" ") { toned(it) })
        } else {
            listOf(
                "P:" + syllables.joinToString(" ") { toneless(it) },
                "F:" + syllables.joinToString(" ") { fuzzy(toneless(it)) },
            )
        }
    }

    private fun correctHan(text: String, found: MutableList<Replacement>) {
        if (byPinyin.isEmpty()) return
        // Dictionary words already in the text are right: a fix may contain one, unchanged, but never cut into it.
        val kept = ArrayList<IntRange>()
        for (term in hanTerms) {
            var from = 0
            while (true) {
                val at = text.indexOf(term, from)
                if (at < 0) break
                kept += at until at + term.length
                from = at + 1
            }
        }
        var i = 0
        while (i < text.length) {
            if (!isHan(text[i])) { i++; continue }
            var end = i
            while (end < text.length && isHan(text[end])) end++
            var at = i
            while (at < end) at += matchHan(text, at, end, kept, found)
            i = end
        }
    }

    /** Matches the longest dictionary word starting at [at]; returns how many characters it used (1 if none). */
    private fun matchHan(text: String, at: Int, end: Int, kept: List<IntRange>, found: MutableList<Replacement>): Int {
        for (length in minOf(maxHanLength, end - at) downTo 3) {
            val span = at until at + length
            val inside = kept.filter { it.first <= span.last && it.last >= span.first }
            // A dictionary word sticking out of the span: this span would cut it.
            if (inside.any { it.first < span.first || it.last > span.last }) continue
            val heard = text.substring(at, at + length)
            val keys = hanKeys(heard) ?: continue
            val key = keys.firstOrNull { byPinyin.containsKey(it) } ?: continue
            // Sounds like two dictionary words: leave this span as heard.
            val term = byPinyin[key] ?: return length
            if (term == heard) return length
            // The words already in it must stay as they are (燕麦周 → 燕麦粥 keeps 燕麦).
            if (inside.any { !term.regionMatches(it.first - at, text, it.first, it.last - it.first + 1) }) continue
            found += Replacement(at, at + length, term)
            return length
        }
        return 1
    }

    // ---- Latin script ---- //

    private class Token(val start: Int, val end: Int, val word: String)

    private fun correctLatin(text: String, found: MutableList<Replacement>) {
        if (byCompact.isEmpty()) return
        val tokens = WORD.findAll(text).map { Token(it.range.first, it.range.last + 1, it.value) }.toList()
        var i = 0
        while (i < tokens.size) i += matchLatin(text, tokens, i, found)
    }

    private fun matchLatin(text: String, tokens: List<Token>, i: Int, found: MutableList<Replacement>): Int {
        for (n in minOf(maxWords + 2, MAX_WINDOW, tokens.size - i) downTo 1) {
            // Only words separated by spaces or hyphens belong together.
            if ((i + 1 until i + n).any { k -> text.substring(tokens[k - 1].end, tokens[k].start).any { !it.isWhitespace() && it != '-' } }) continue
            val compact = compact(tokens.subList(i, i + n).map { it.word })
            if (!byCompact.containsKey(compact)) continue
            val term = byCompact[compact] ?: return n
            val start = tokens[i].start
            val end = tokens[i + n - 1].end
            val heard = text.substring(start, end)
            if (heard.lowercase() != term.lowercase()) found += Replacement(start, end, matchCase(heard, term))
            return n
        }
        return 1
    }

    /** [term] with its first letter in the case of what was heard (sentence starts stay capitalized). */
    private fun matchCase(heard: String, term: String): String {
        val first = heard.firstOrNull { it.isLetter() } ?: return term
        val firstWord = term.substringBefore(' ')
        if (firstWord.length > 1 && firstWord.all { !it.isLetter() || it.isUpperCase() }) return term
        return if (first.isUpperCase()) term.replaceFirstChar { it.uppercaseChar() } else term.replaceFirstChar { it.lowercaseChar() }
    }

    companion object {
        private const val MAX_HAN = 12
        private const val MAX_WINDOW = 5
        private val WORD = Regex("[\\p{IsLatin}\\p{Nd}]+(?:['’][\\p{IsLatin}]+)*")
        private val MARKS = Regex("\\p{Mn}+")

        fun isHan(c: Char): Boolean = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN

        /** Lower case, accents dropped: "Açaí" → "acai" (recomposed, so Korean syllables stay whole). */
        fun fold(s: String): String =
            Normalizer.normalize(MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), ""), Normalizer.Form.NFC).lowercase()

        internal fun latinWords(s: String): List<String> = WORD.findAll(s).map { fold(it.value) }.toList()

        /** The letters and digits of [words], joined: "Oat-meal" and "oat meal" → "oatmeal". */
        internal fun compact(words: List<String>): String = words.joinToString("") { w -> fold(w).filter { it.isLetterOrDigit() } }

        /** "yàn" or "yan4" → "yan4"; a syllable without a tone mark counts as neutral (5). */
        internal fun toned(syllable: String): String {
            val digit = syllable.firstOrNull { it in '1'..'5' }
            if (digit != null) return toneless(syllable) + digit
            val nfd = Normalizer.normalize(syllable, Normalizer.Form.NFD)
            val tone = when {
                '\u0304' in nfd -> '1'
                '\u0301' in nfd -> '2'
                '\u030C' in nfd -> '3'
                '\u0300' in nfd -> '4'
                else -> '5'
            }
            return toneless(syllable) + tone
        }

        /** The syllable's letters without tone; ü is kept apart from u as "v" (绿 lǜ is not 路 lù). */
        internal fun toneless(syllable: String): String {
            val nfd = Normalizer.normalize(syllable.lowercase(), Normalizer.Form.NFD).replace("u\u0308", "v")
            return MARKS.replace(nfd, "").filter { it in 'a'..'z' }
        }

        /** Merges sounds many speakers don't tell apart: zh/z, ch/c, sh/s, n/l, -ang/-an, -eng/-en, -ing/-in. */
        internal fun fuzzy(syllable: String): String {
            var s = syllable
            if (s.length > 2 && s[1] == 'h' && s[0] in "zcs") s = s[0] + s.substring(2)
            if (s.startsWith("n")) s = "l" + s.substring(1)
            if (s.endsWith("ng") && s.length > 2 && s[s.length - 3] in "aei") s = s.dropLast(1)
            return s
        }
    }
}
