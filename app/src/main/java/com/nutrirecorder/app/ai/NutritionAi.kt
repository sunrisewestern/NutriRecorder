package com.nutrirecorder.app.ai

import com.nutrirecorder.app.data.Nutrients
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** One food the model saw in a photo. */
data class EstimatedItem(
    val name: String,
    val grams: Double?,
    val nutrients: Nutrients,
    val confidence: String = "",
)

data class PhotoEstimate(val items: List<EstimatedItem>, val notes: String) {
    val total: Nutrients get() = Nutrients.sum(items.map { it.nutrients })
}

data class TargetSuggestion(
    val kcal: Double,
    val protein: Double,
    val carbs: Double,
    val fat: Double,
    val fiber: Double?,
    val rationale: String,
)

/**
 * Parsing for model output. Models wrap JSON in code fences, add prose around it, send numbers as
 * "150 g" or ranges like "200-250", and leave fields out; all of that is accepted here.
 */
object AiJson {
    /** Every balanced top-level {…} in [text], in order (braces inside strings are ignored). */
    fun objects(text: String): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var i = 0
        while (i < text.length) {
            if (text[i] != '{') { i++; continue }
            val end = matchingBrace(text, i)
            if (end < 0) break
            runCatching { JSONObject(text.substring(i, end + 1)) }.getOrNull()?.let { out += it }
            i = end + 1
        }
        return out
    }

    private fun matchingBrace(s: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escape = false
        for (j in start until s.length) {
            val c = s[j]
            if (inString) {
                when {
                    escape -> escape = false
                    c == '\\' -> escape = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return j }
            }
        }
        return -1
    }

    /** A number from a JSON value: 12, "12", "12.5 g", "~120", "200-250" (midpoint). Null if none. */
    fun number(v: Any?): Double? = when (v) {
        null, JSONObject.NULL -> null
        is Number -> v.toDouble().takeIf { it.isFinite() }
        is String -> {
            val nums = Regex("""\d+(?:[.,]\d+)?""").findAll(v).map { it.value.replace(',', '.').toDouble() }.toList()
            when {
                nums.isEmpty() -> null
                nums.size >= 2 && Regex("""\d\s*(-|–|to)\s*\d""").containsMatchIn(v) -> (nums[0] + nums[1]) / 2
                else -> nums[0]
            }
        }
        else -> null
    }

    fun JSONObject.numAny(vararg keys: String): Double? = keys.firstNotNullOfOrNull { if (has(it)) number(opt(it)) else null }

    fun JSONObject.strAny(vararg keys: String): String =
        keys.firstNotNullOfOrNull { k -> if (has(k) && !isNull(k)) optString(k).trim().takeIf { it.isNotEmpty() } else null }.orEmpty()
}

object NutritionAi {
    // ---- Photo ----

    val PHOTO_SYSTEM = """
        You are a careful nutrition analyst. You estimate what food is in a photo, how much of it there is,
        and its energy and macronutrients. Base portion sizes on visual cues (plate and cutlery size, packaging,
        hands). Count cooking oil, butter, dressings and sauces that are likely present. When unsure, give your
        best single estimate rather than a range. Reply with JSON only, no prose and no code fences.
    """.trimIndent()

    fun photoPrompt(hint: String): String = buildString {
        appendLine("Estimate every distinct food or drink in this photo.")
        if (hint.isNotBlank()) appendLine("Notes from the person who ate it (trust these over the photo): ${hint.trim()}")
        appendLine(
            """
            Reply with exactly this JSON shape (numbers only, no units in values):
            {"items":[{"name":"grilled chicken breast","grams":150,"kcal":248,"protein_g":46,"carbs_g":0,"fat_g":5.4,
            "fiber_g":0,"sugar_g":0,"sodium_mg":110,"confidence":"high|medium|low"}],
            "notes":"one short sentence on the main assumptions"}
            Use the language of the notes for food names if the notes are not in English.
            If there is no food in the photo, reply {"items":[],"notes":"why"}.
            """.trimIndent(),
        )
    }

    /** Throws [LlmException] with a readable message when no usable estimate is found. */
    fun parsePhoto(text: String): PhotoEstimate {
        val obj = AiJson.objects(text).firstOrNull { it.has("items") }
        val arr: JSONArray = obj?.optJSONArray("items")
            ?: runCatching { JSONArray(text.substring(text.indexOf('['), text.lastIndexOf(']') + 1)) }.getOrNull()
            ?: throw LlmException("The AI's answer didn't contain a food list. Try again or use a different model.")
        val items = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::item) }
        val notes = with(AiJson) { obj?.strAny("notes", "note", "assumptions").orEmpty() }
        return PhotoEstimate(items, notes)
    }

    private fun item(o: JSONObject): EstimatedItem? = with(AiJson) {
        val name = o.strAny("name", "food", "item").ifBlank { return null }
        val protein = o.numAny("protein_g", "protein") ?: 0.0
        val carbs = o.numAny("carbs_g", "carbohydrates_g", "carbs", "carbohydrates") ?: 0.0
        val fat = o.numAny("fat_g", "fat") ?: 0.0
        val kcal = o.numAny("kcal", "calories", "energy_kcal") ?: (protein * 4 + carbs * 4 + fat * 9)
        EstimatedItem(
            name = name,
            grams = o.numAny("grams", "weight_g", "portion_g")?.takeIf { it > 0 },
            nutrients = Nutrients(
                kcal = kcal,
                protein = protein,
                carbs = carbs,
                fat = fat,
                fiber = o.numAny("fiber_g", "fibre_g", "fiber"),
                sugar = o.numAny("sugar_g", "sugars_g", "sugar"),
                sodiumMg = o.numAny("sodium_mg", "sodium"),
            ).sanitized(),
            confidence = o.strAny("confidence").lowercase(),
        )
    }

    // ---- Targets ----

    val TARGET_SYSTEM = """
        You are a sports dietitian. You set daily calorie and macronutrient targets from a person's profile,
        goal and recent training, following current evidence (ISSN / ACSM position stands). Be specific and
        practical, mention training-day vs rest-day handling if their training warrants it, and point out
        anything in their data that looks wrong. Never go below a safe minimum intake.
    """.trimIndent()

    fun targetPrompt(profileText: String, trainingText: String, calculatorText: String, request: String): String = buildString {
        appendLine("## My profile")
        appendLine(profileText)
        appendLine()
        appendLine("## My recent training")
        appendLine(trainingText.ifBlank { "No training data connected." })
        appendLine()
        appendLine("## Formula estimate (for reference)")
        appendLine(calculatorText.ifBlank { "Not available (profile incomplete)." })
        if (request.isNotBlank()) {
            appendLine()
            appendLine("## What I want")
            appendLine(request.trim())
        }
        appendLine()
        appendLine(
            """
            Suggest my daily targets. Explain your reasoning briefly in Markdown (at most ~200 words), then end
            with a fenced json block holding only the numbers, exactly like:
            ```json
            {"kcal": 2400, "protein_g": 160, "carbs_g": 270, "fat_g": 75, "fiber_g": 32}
            ```
            """.trimIndent(),
        )
    }

    fun parseTargets(text: String): TargetSuggestion {
        val obj = AiJson.objects(text).lastOrNull { it.has("kcal") || it.has("calories") }
            ?: throw LlmException("The AI's answer didn't end with the targets block. Try again.")
        val kcal = with(AiJson) { obj.numAny("kcal", "calories") } ?: throw LlmException("No calorie target in the AI's answer.")
        val protein = with(AiJson) { obj.numAny("protein_g", "protein") } ?: 0.0
        val carbs = with(AiJson) { obj.numAny("carbs_g", "carbohydrates_g", "carbs") } ?: 0.0
        val fat = with(AiJson) { obj.numAny("fat_g", "fat") } ?: 0.0
        val fiber = with(AiJson) { obj.numAny("fiber_g", "fibre_g", "fiber") }
        if (kcal !in 800.0..8000.0) throw LlmException("The AI suggested ${kcal.toInt()} kcal, which is not plausible. Try again.")
        val rationale = stripTargetBlock(text)
        return TargetSuggestion(kcal, protein, carbs, fat, fiber, rationale)
    }

    /** The explanation without the trailing ```json block (or bare JSON). */
    fun stripTargetBlock(text: String): String {
        val fence = Regex("""```(?:json)?\s*\{[\s\S]*?\}\s*```""", RegexOption.IGNORE_CASE).findAll(text).lastOrNull()
        val cut = fence?.range?.first ?: text.lastIndexOf('{').takeIf { it >= 0 && text.substring(it).contains("kcal") }
        return (if (cut != null) text.substring(0, cut) else text).trim()
    }

    /** A note when the macros of an estimate are far from its calories (> 20 %). */
    fun consistencyNote(n: Nutrients): String? {
        if (n.kcal < 50) return null
        val diff = abs(n.macroKcal - n.kcal) / n.kcal
        return if (diff > 0.2) "Macros add up to ${n.macroKcal.toInt()} kcal, not ${n.kcal.toInt()}." else null
    }
}
