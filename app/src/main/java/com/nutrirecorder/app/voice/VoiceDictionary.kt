package com.nutrirecorder.app.voice

import android.icu.text.Transliterator
import com.nutrirecorder.app.NutriApp
import kotlinx.coroutines.flow.first

/**
 * The words voice input should know: the user's own words first, then their foods and meals (most
 * used first). [biasing] goes to the recognizer, [corrector] fixes what it still mishears.
 */
class VoiceDictionary(val terms: List<String>) {

    /** The recognizer takes a short list; the user's own words and recent foods come first. */
    val biasing: List<String> get() = terms.take(MAX_BIASING)

    fun corrector(): VoiceCorrector = VoiceCorrector(terms, Pinyin::of)

    companion object {
        private const val MAX_TERMS = 1000
        private const val MAX_BIASING = 200
        private val BRACKETS = Regex("\\s*[(（][^)）]*[)）]")

        suspend fun load(app: NutriApp, settings: VoiceSettings): VoiceDictionary {
            val library = if (!settings.useLibrary) emptyList() else {
                val db = app.database
                // Favourites, then the most recently used, foods and meals together (the recognizer takes the first ones).
                val foods = db.foodDao().observeAll().first().map { Triple(it.name, it.favorite, it.lastUsedAt) }
                val meals = db.mealDao().observeMeals().first().map { Triple(it.name, it.favorite, it.lastUsedAt) }
                (foods + meals).sortedWith(compareByDescending<Triple<String, Boolean, Long>> { it.second }.thenByDescending { it.third }).map { it.first }
            }
            return VoiceDictionary(clean(settings.ownWords + library))
        }

        /** Names as said aloud: "(…)" notes dropped, blanks and repeats removed, long names skipped. */
        fun clean(names: List<String>): List<String> = names.asSequence()
            .map { BRACKETS.replace(it, "").trim() }
            .filter { it.length in 2..40 }
            .distinctBy { it.lowercase() }
            .take(MAX_TERMS)
            .toList()
    }
}

/** Pinyin with tone marks for one Chinese character, from Android's ICU ("燕" → "yàn"). */
object Pinyin {
    private val cache = HashMap<Char, String?>()
    private val transliterator: Transliterator? by lazy { runCatching { Transliterator.getInstance("Han-Latin") }.getOrNull() }

    @Synchronized
    fun of(c: Char): String? = cache.getOrPut(c) {
        if (!VoiceCorrector.isHan(c)) return@getOrPut null
        transliterator?.transliterate(c.toString())?.trim()?.lowercase()?.takeIf { s -> s.isNotEmpty() && s.none { VoiceCorrector.isHan(it) } }
    }
}
