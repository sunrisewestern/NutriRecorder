package com.nutrirecorder.app.voice

/** Joining dictated text onto what is already typed. */
object VoiceText {
    private const val CJK_PUNCTUATION = "，。！？；：、（）《》「」『』"

    /** [current] followed by [heard]: a space between words, none between Chinese characters. */
    fun append(current: String, heard: String): String {
        val add = heard.trim()
        if (add.isEmpty()) return current
        if (current.isBlank()) return add
        val last = current.last()
        val glue = when {
            last.isWhitespace() -> ""
            last in CJK_PUNCTUATION || add.first() in CJK_PUNCTUATION -> ""
            VoiceCorrector.isHan(last) && VoiceCorrector.isHan(add.first()) -> ""
            else -> " "
        }
        return current + glue + add
    }

    /** "Fixed: 眼麦粥 → 燕麦粥, oat meal → oatmeal" (null when nothing was fixed). */
    fun fixesNote(fixes: List<VoiceCorrector.Fix>): String? =
        fixes.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "Fixed: ") { "${it.heard} → ${it.term}" }
}
