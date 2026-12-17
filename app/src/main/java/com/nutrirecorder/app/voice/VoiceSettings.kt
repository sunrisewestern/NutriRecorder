package com.nutrirecorder.app.voice

import android.content.Context
import java.util.Locale

/**
 * The language the recognizer listens for. [AUTO] starts in the phone's language and may switch
 * between English and Chinese. Chinese is Simplified unless the phone's Chinese is Traditional.
 */
enum class VoiceLanguage(val label: String) {
    AUTO("Auto"),
    ENGLISH("English"),
    CHINESE("中文"),
    ;

    /** The language to start in. */
    fun primaryTag(locales: List<Locale> = phoneLocales()): String = when (this) {
        ENGLISH -> "en-US"
        CHINESE -> chineseTag(locales)
        AUTO -> autoTag(locales)
    }

    /** The languages it may switch to while listening ([AUTO] only). */
    fun alsoTags(locales: List<Locale> = phoneLocales()): List<String> =
        if (this != AUTO) emptyList() else offlineTags(locales).filterNot { OfflineSpeech.sameLanguage(it, primaryTag(locales)) }

    companion object {
        /** English and the phone's kind of Chinese: the languages voice input uses. */
        fun offlineTags(locales: List<Locale> = phoneLocales()): List<String> = listOf("en-US", chineseTag(locales))

        fun chineseTag(locales: List<Locale>): String {
            val zh = locales.firstOrNull { it.language == "zh" } ?: return "zh-CN"
            return if (zh.script == "Hant" || zh.country in setOf("TW", "HK", "MO")) "zh-TW" else "zh-CN"
        }

        fun autoTag(locales: List<Locale>): String {
            val first = locales.firstOrNull { it.language == "zh" || it.language == "en" } ?: return "en-US"
            return if (first.language == "en") "en-US" else chineseTag(locales)
        }

        private fun phoneLocales(): List<Locale> {
            val list = android.content.res.Resources.getSystem().configuration.locales
            return (0 until list.size()).map { list[it] }
        }
    }
}

/**
 * Who turns speech into text. [XASR] is the downloaded offline model (English and Mandarin, mixed
 * freely); until it is downloaded, and with [PHONE], the phone's own recognizer is used.
 */
enum class VoiceEngineChoice(val label: String) {
    XASR("X-ASR (offline)"),
    PHONE("Phone's recognizer"),
}

/**
 * Voice input preferences, kept in the "ai_settings" preferences (so config backups carry them).
 * [extraWords] is the user's own dictionary: one word or phrase per line (commas also split).
 */
data class VoiceSettings(
    val language: VoiceLanguage = VoiceLanguage.AUTO,
    val useLibrary: Boolean = true,
    val autoCorrect: Boolean = true,
    val extraWords: String = "",
    val engine: VoiceEngineChoice = VoiceEngineChoice.XASR,
) {
    /** The user's own words, in their order, without blanks or repeats. */
    val ownWords: List<String> get() = splitWords(extraWords)

    companion object {
        private const val PREFS = "ai_settings"
        private const val LANGUAGE = "voice.language"
        private const val LIBRARY = "voice.use_library"
        private const val CORRECT = "voice.auto_correct"
        private const val WORDS = "voice.words"
        private const val ENGINE = "voice.engine"

        fun splitWords(text: String): List<String> =
            text.split('\n', ',', '，', '、', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        fun load(context: Context): VoiceSettings {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return VoiceSettings(
                language = p.getString(LANGUAGE, null)?.let { n -> VoiceLanguage.entries.firstOrNull { it.name == n } } ?: VoiceLanguage.AUTO,
                useLibrary = p.getBoolean(LIBRARY, true),
                autoCorrect = p.getBoolean(CORRECT, true),
                extraWords = p.getString(WORDS, "").orEmpty(),
                engine = p.getString(ENGINE, null)?.let { n -> VoiceEngineChoice.entries.firstOrNull { it.name == n } } ?: VoiceEngineChoice.XASR,
            )
        }

        fun save(context: Context, s: VoiceSettings) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(LANGUAGE, s.language.name)
                .putBoolean(LIBRARY, s.useLibrary)
                .putBoolean(CORRECT, s.autoCorrect)
                .putString(WORDS, s.extraWords.trim())
                .putString(ENGINE, s.engine.name)
                .apply()
        }
    }
}
