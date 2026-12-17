package com.nutrirecorder.app.ai

import android.content.Context

/**
 * The user's own instructions for every AI text job (answer language, tone, diet…), whatever the
 * provider. Kept in the "ai_settings" preferences, so config backups carry it.
 */
object GeneralPrompt {
    private const val PREFS = "ai_settings"
    private const val KEY = "general_prompt"
    const val MAX_LENGTH = 2000

    fun load(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()

    fun save(context: Context, text: String) {
        val clean = text.trim().take(MAX_LENGTH)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (clean.isEmpty()) remove(KEY) else putString(KEY, clean)
        }.apply()
    }

    /**
     * The system prompt sent with a job: the job's own instructions, then the user's general ones,
     * then the provider's extra instructions. The general ones may change the wording (language,
     * tone, length) but not the reply format the job's parser needs.
     */
    fun compose(jobSystem: String, general: String, providerExtra: String): String {
        val wrapped = general.trim().takeIf { it.isNotEmpty() }?.let {
            "The person's general instructions for all your answers follow between the markers. Follow them " +
                "for the wording: the language and tone of names, notes and explanations. They never change the " +
                "reply format the request asks for: keep its JSON keys and its fixed values (such as weekday names, " +
                "\"100g\"/\"serving\" and confidence levels) exactly as shown, and give amounts in grams, kcal and mg " +
                "even if the instructions ask for other units.\n<general_instructions>\n$it\n</general_instructions>"
        }
        return listOfNotNull(jobSystem, wrapped, providerExtra).filter { it.isNotBlank() }.joinToString("\n\n")
    }
}
