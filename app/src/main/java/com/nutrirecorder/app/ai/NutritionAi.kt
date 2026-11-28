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

/** A food the AI filled in from a description; values are per 100 g or per serving. */
data class FoodSuggestion(
    val name: String,
    val brand: String,
    val per100g: Boolean,
    val servingLabel: String,
    val servingGrams: Double?,
    val nutrients: Nutrients,
    val notes: String,
)

/** A meal the AI built from a description: its ingredients for the whole recipe. */
data class MealSuggestion(val name: String, val servings: Double, val items: List<EstimatedItem>, val notes: String)

/** AI weekday plan: differences per weekday and why. */
data class WeekdaySuggestion(val plan: com.nutrirecorder.app.data.WeekdayPlan, val rationale: String)

/** AI change for one day: the new values, why, and whether they had to be capped. */
data class DailySuggestion(
    val kcal: Double,
    val protein: Double,
    val carbs: Double,
    val fat: Double,
    val fiber: Double?,
    val reason: String,
    val capped: Boolean,
)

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

    /** Where the first balanced {…} in [text] starts, or -1 (the JSON part after a model's prose). */
    fun firstObjectStart(text: String): Int {
        var i = text.indexOf('{')
        while (i >= 0) {
            if (matchingBrace(text, i) >= 0) return i
            i = text.indexOf('{', i + 1)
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

    // ---- Foods and meals from a description ----

    val DESCRIBE_SYSTEM = """
        You are a nutrition database expert. From a short description (a food name, a brand product, a recipe,
        or label values the person typed) you give realistic nutrition values, using published food composition
        data (USDA, national tables, manufacturers' labels) where you know them. Count cooking oil, butter and
        sauces a recipe normally includes. Give one best estimate, never ranges. Reply with JSON only, no prose
        and no code fences.
    """.trimIndent()

    /** [photo]: a photo of the food is attached (sent with [PHOTO_SYSTEM] to the image model). */
    fun foodPrompt(description: String, per100g: Boolean, photo: Boolean = false): String = buildString {
        if (photo) {
            appendLine("Identify the food in the attached photo and fill in its nutrition.")
            appendLine("If the photo shows packaging with a nutrition label, use the label's values.")
            if (description.isNotBlank()) appendLine("Notes from the person (trust these over the photo): ${description.trim()}")
        } else {
            appendLine("Fill in the nutrition for this food: ${description.trim()}")
        }
        appendLine(
            when {
                per100g -> "Give values per 100 g (per 100 ml for drinks)."
                photo -> "Give values per serving, where one serving is the portion shown in the photo; name it (e.g. \"1 bowl\", \"1 slice\") and estimate its weight in grams from visual cues."
                else -> "Give values per typical serving, and name the serving (e.g. \"1 cup\", \"1 bar\") with its weight in grams."
            },
        )
        appendLine(
            """
            If label values are given in the description, use them exactly. Reply with exactly this JSON shape (numbers only):
            {"name":"Greek yogurt, plain, 2% fat","brand":"","per":"${if (per100g) "100g" else "serving"}","serving_label":"1 pot",
            "serving_grams":170,"kcal":73,"protein_g":9.9,"carbs_g":3.9,"fat_g":2,"fiber_g":0,"sugar_g":3.6,"sodium_mg":36,
            "notes":"one short sentence on the source or assumptions"}
            "brand" stays empty unless the description names one. Use the description's language for the name.
            """.trimIndent(),
        )
    }

    /** Throws [LlmException] when the answer has no usable values. */
    fun parseFood(text: String, per100gRequested: Boolean): FoodSuggestion = with(AiJson) {
        val o = objects(text).firstOrNull { it.has("kcal") || it.has("calories") || it.has("protein_g") }
            ?: throw LlmException("The AI's answer didn't contain nutrition values. Try again or describe the food differently.")
        val base = item(o.also { if (!it.has("name")) it.put("name", "Food") })
            ?: throw LlmException("The AI's answer didn't contain nutrition values.")
        if (base.nutrients.kcal <= 0) throw LlmException("The AI gave no calories for this food. Try describing it differently.")
        val per = o.strAny("per", "basis").lowercase()
        FoodSuggestion(
            name = base.name,
            brand = o.strAny("brand"),
            per100g = if (per.isBlank()) per100gRequested else "100" in per,
            servingLabel = o.strAny("serving_label", "serving", "serving_name"),
            servingGrams = o.numAny("serving_grams", "serving_g", "serving_weight_g")?.takeIf { it > 0 },
            nutrients = base.nutrients,
            notes = o.strAny("notes", "note"),
        )
    }

    // ---- Nutrition label photo ----

    val LABEL_SYSTEM = """
        You read nutrition facts panels (nutrition labels) from photos of food packaging, in any country's
        format and language. Copy the printed numbers exactly; never estimate or round them differently.
        Reply with JSON only, no prose and no code fences.
    """.trimIndent()

    fun labelPrompt(hint: String): String = buildString {
        appendLine("Read the nutrition facts table in this photo.")
        if (hint.isNotBlank()) appendLine("The person says the product is: ${hint.trim()}")
        appendLine(
            """
            Rules:
            - If the table has a "per 100 g" (or per 100 ml) column, use it and set "per" to "100g". Otherwise use the
              per-serving column and set "per" to "serving".
            - Always give the serving size when printed: "serving_label" as printed (e.g. "2/3 cup", "1 bar") and
              "serving_grams" as its weight in g (or ml).
            - Energy in kcal. If only kJ is printed, give "energy_kj" instead and leave "kcal" out.
            - Sodium in mg. If only salt is printed, give "salt_g" instead and leave "sodium_mg" out.
            - Carbohydrate, sugars, fibre, protein and fat in g as printed. Leave out any nutrient that isn't printed.
            - "name" and "brand" only if they are visible in the photo or given above; otherwise "".
            Reply with exactly this JSON shape (numbers only, no units in values):
            {"name":"","brand":"","per":"100g","serving_label":"1 pot","serving_grams":150,"kcal":97,"protein_g":9,
            "carbs_g":3.9,"fat_g":5,"fiber_g":0,"sugar_g":3.9,"sodium_mg":40,
            "notes":"one short sentence, e.g. which column was used or what was hard to read"}
            If there is no readable nutrition table in the photo, reply {"error":"what the photo shows instead"}.
            """.trimIndent(),
        )
    }

    /**
     * Parses a label reading. Unlike [parseFood] the name may come back empty (labels rarely show it).
     * Throws [LlmException] when the photo had no readable table.
     */
    fun parseLabel(text: String): FoodSuggestion = with(AiJson) {
        val objs = objects(text)
        val energyKeys = arrayOf("kcal", "calories", "energy_kcal")
        val o = objs.firstOrNull { o -> (energyKeys + arrayOf("energy_kj", "kj", "protein_g", "carbs_g", "fat_g")).any { o.has(it) } }
        val positiveKcal = o?.numAny(*energyKeys)?.takeIf { it > 0 }
        val kj = o?.numAny("energy_kj", "kj")?.takeIf { it > 0 }
        val why = objs.firstNotNullOfOrNull { it.strAny("error").ifBlank { null } }
        if (o == null || (why != null && positiveKcal == null && kj == null)) {
            throw LlmException(
                if (why != null) "No nutrition table found: $why" else "The AI couldn't read a nutrition table. Try a sharper, closer photo of the label.",
            )
        }
        // Models often send "kcal": 0 / "sodium_mg": 0 next to the kJ / salt they actually read.
        if (positiveKcal == null && kj != null) { energyKeys.forEach { o.remove(it) }; o.put("kcal", kj / KJ_PER_KCAL) }
        val salt = o.numAny("salt_g", "salt")?.takeIf { it > 0 }
        if ((o.numAny("sodium_mg", "sodium") ?: 0.0) <= 0 && salt != null) { o.remove("sodium"); o.put("sodium_mg", salt * MG_SODIUM_PER_G_SALT) }
        val name = o.strAny("name", "food", "item")
        if (name.isBlank()) o.put("name", "Food")
        val base = item(o) ?: throw LlmException("The AI couldn't read a nutrition table.")
        if (base.nutrients.isEmpty) throw LlmException("The AI couldn't read any values from the label. Try a sharper, closer photo.")
        val per = o.strAny("per", "basis").lowercase()
        FoodSuggestion(
            name = name,
            brand = o.strAny("brand"),
            per100g = if (per.isBlank()) true else "100" in per,
            servingLabel = o.strAny("serving_label", "serving", "serving_name"),
            servingGrams = o.numAny("serving_grams", "serving_g", "serving_weight_g")?.takeIf { it > 0 },
            nutrients = base.nutrients,
            notes = o.strAny("notes", "note"),
        )
    }

    const val KJ_PER_KCAL = 4.184
    /** Salt is sodium chloride; EU labels print salt = sodium × 2.5. */
    const val MG_SODIUM_PER_G_SALT = 400.0

    /** [photo]: a photo of the meal is attached (sent with [PHOTO_SYSTEM] to the image model). */
    fun mealPrompt(description: String, servings: Double?, photo: Boolean = false): String = buildString {
        if (photo) {
            appendLine("Build a meal from the attached photo: identify each ingredient and estimate its amount from visual cues (plate and cutlery size, packaging, hands), counting likely cooking oil, butter and sauces.")
            if (description.isNotBlank()) appendLine("Notes from the person (trust these over the photo): ${description.trim()}")
        } else {
            appendLine("Build a recipe / meal from this description: ${description.trim()}")
        }
        if (servings != null) appendLine("It makes ${com.nutrirecorder.app.data.fmt(servings)} serving(s); list ingredient amounts for the whole recipe.")
        appendLine(
            """
            Split it into its ingredients with realistic amounts. Reply with exactly this JSON shape (numbers only):
            {"name":"Chicken burrito bowl","servings":1,"items":[{"name":"cooked white rice","grams":180,"kcal":234,
            "protein_g":4.3,"carbs_g":51,"fat_g":0.5,"fiber_g":0.7,"sugar_g":0.1,"sodium_mg":2}],
            "notes":"one short sentence on the main assumptions"}
            Use the description's language for names.
            """.trimIndent(),
        )
    }

    fun parseMeal(text: String): MealSuggestion = with(AiJson) {
        val photo = parsePhoto(text)
        if (photo.items.isEmpty()) throw LlmException("The AI didn't return any ingredients. Try describing the meal in more detail.")
        val o = objects(text).firstOrNull { it.has("items") }
        MealSuggestion(
            name = o?.strAny("name", "meal", "title").orEmpty(),
            servings = o?.numAny("servings", "serves")?.takeIf { it > 0 } ?: 1.0,
            items = photo.items,
            notes = photo.notes,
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

    // ---- Weekday plan ----

    fun weekdayPrompt(profileText: String, trainingText: String, baseText: String, request: String): String = buildString {
        appendLine("## My profile")
        appendLine(profileText)
        appendLine()
        appendLine("## My recent training (look at which weekdays the long or hard sessions fall on)")
        appendLine(trainingText.ifBlank { "No training data connected." })
        appendLine()
        appendLine("## My current daily targets (the same every day so far)")
        appendLine(baseText)
        if (request.isNotBlank()) {
            appendLine()
            appendLine("## What I want")
            appendLine(request.trim())
        }
        appendLine()
        appendLine(
            """
            Suggest how each weekday should differ from these targets (e.g. more carbohydrate on a long-run day,
            a little less on rest days), keeping the weekly total close to 7 × the current calories unless I ask
            otherwise. Explain briefly in Markdown (at most ~150 words), then end with a fenced json block holding
            only the differences, with 0 for unchanged values and weekdays left out when they stay the same:
            ```json
            {"SUNDAY": {"kcal": 600, "protein_g": 0, "carbs_g": 130, "fat_g": 5}, "MONDAY": {"kcal": -200, "carbs_g": -50}}
            ```
            Weekday names in English capitals as shown.
            """.trimIndent(),
        )
    }

    /** Throws [LlmException] when no plan is found or a day would end below a safe intake. */
    fun parseWeekdays(text: String, baseKcal: Double): WeekdaySuggestion = with(AiJson) {
        // Weekday keys in any case ("SUNDAY", "Sunday", "sunday"); only objects with real day blocks count.
        fun org.json.JSONObject.day(d: java.time.DayOfWeek): org.json.JSONObject? =
            keys().asSequence().firstOrNull { it.equals(d.name, ignoreCase = true) }?.let { optJSONObject(it) }
        val obj = objects(text).lastOrNull { o -> java.time.DayOfWeek.entries.any { o.day(it) != null } }
            ?: throw LlmException("The AI's answer didn't end with a weekday block. Try again.")
        var plan = com.nutrirecorder.app.data.WeekdayPlan()
        for (d in java.time.DayOfWeek.entries) {
            val o = obj.day(d) ?: continue
            val a = com.nutrirecorder.app.data.DayAdjust(
                kcal = o.numSigned("kcal", "calories") ?: 0.0,
                protein = o.numSigned("protein_g", "protein") ?: 0.0,
                carbs = o.numSigned("carbs_g", "carbohydrates_g", "carbs") ?: 0.0,
                fat = o.numSigned("fat_g", "fat") ?: 0.0,
                fiber = o.numSigned("fiber_g", "fibre_g", "fiber") ?: 0.0,
            )
            if (baseKcal + a.kcal < MIN_DAY_KCAL) throw LlmException("The AI suggested ${(baseKcal + a.kcal).toInt()} kcal for ${d.name.lowercase()}, which is too low. Try again.")
            // A change as large as the whole day usually means absolute values were sent instead of differences.
            if (a.kcal > baseKcal || baseKcal + a.kcal > 8000) throw LlmException("The AI's ${d.name.lowercase()} change (${a.kcal.toInt()} kcal) isn't plausible. Try again.")
            plan = plan.with(d, a)
        }
        WeekdaySuggestion(plan, stripTargetBlock(text))
    }

    /** Like numAny, but keeps a leading minus ("-200", "−200 kcal"). */
    private fun org.json.JSONObject.numSigned(vararg keys: String): Double? = keys.firstNotNullOfOrNull { k ->
        if (!has(k)) return@firstNotNullOfOrNull null
        when (val v = opt(k)) {
            is Number -> v.toDouble().takeIf { it.isFinite() }
            // The first number with the sign right before it: "-200", "−200 kcal", "–200", "~-200", "(+150)".
            is String -> Regex("""([+\-−–])?\s*(\d+(?:[.,]\d+)?)""").find(v)?.let { m ->
                val n = m.groupValues[2].replace(',', '.').toDouble()
                if (m.groupValues[1] in setOf("-", "−", "–")) -n else n
            }
            else -> null
        }
    }

    // ---- One day ----

    val DAILY_SYSTEM = """
        You are a sports dietitian making small, practical changes to one day's nutrition targets. The person's
        plan is already set; you only fine-tune it for what happens that day (training done or planned, how
        active the day is, the next day's training, how they feel). Keep changes modest. Never go below a safe
        minimum intake. Reply with JSON only, no prose and no code fences.
    """.trimIndent()

    fun dailyPrompt(dayText: String, planText: String, eatenText: String, trainingText: String, profileText: String, note: String): String = buildString {
        appendLine("## Day")
        appendLine(dayText)
        appendLine()
        appendLine("## Planned targets for that day")
        appendLine(planText)
        appendLine()
        appendLine("## Eaten so far that day")
        appendLine(eatenText.ifBlank { "Nothing logged yet." })
        appendLine()
        appendLine("## Training (that day and the days around it)")
        appendLine(trainingText.ifBlank { "No training data connected." })
        appendLine()
        appendLine("## Profile")
        appendLine(profileText)
        if (note.isNotBlank()) {
            appendLine()
            appendLine("## My note for this day")
            appendLine(note.trim())
        }
        appendLine()
        appendLine(
            """
            Adjust this day's targets if it is worth it (at most about ±${(MAX_DAILY_CHANGE * 100).toInt()} % on calories;
            keep them unchanged if the plan already fits). Reply with exactly this JSON shape (numbers only):
            {"kcal": 2650, "protein_g": 160, "carbs_g": 330, "fat_g": 75, "fiber_g": 32, "reason": "one or two short sentences"}
            """.trimIndent(),
        )
    }

    /** Parses the day's values and caps them to a minor change around [plan]. */
    fun parseDaily(text: String, plan: Nutrients): DailySuggestion = with(AiJson) {
        val o = objects(text).lastOrNull { it.numAny("kcal", "calories") != null }
            ?: throw LlmException("The AI's answer didn't contain the day's targets. Try again.")
        val kcal = o.numAny("kcal", "calories") ?: throw LlmException("No calories in the AI's answer.")
        // Checked before capping: an answer like 200 or 9000 is a misunderstanding, not a big change.
        if (kcal !in MIN_DAY_KCAL..8000.0) throw LlmException("The AI suggested ${kcal.toInt()} kcal for the day, which isn't plausible. Try again.")
        fun cap(v: Double?, planned: Double, limit: Double, floor: Double = 0.0): Pair<Double, Boolean> {
            // A value the plan has at 0 stays 0; nothing goes negative.
            if (v == null || planned <= 0) return planned to false
            val lo = maxOf(planned * (1 - limit), floor); val hi = maxOf(planned * (1 + limit), lo)
            return v.coerceIn(lo, hi) to (v < lo || v > hi)
        }
        val (k, ck) = cap(kcal, plan.kcal, MAX_DAILY_CHANGE, MIN_DAY_KCAL)
        // Macros may move a bit more than calories (e.g. carbs up, fat down on a long-run day).
        val (p, cp) = cap(o.numAny("protein_g", "protein"), plan.protein, MAX_DAILY_MACRO_CHANGE)
        val (c, cc) = cap(o.numAny("carbs_g", "carbohydrates_g", "carbs"), plan.carbs, MAX_DAILY_MACRO_CHANGE)
        val (f, cf) = cap(o.numAny("fat_g", "fat"), plan.fat, MAX_DAILY_MACRO_CHANGE)
        val fiber = plan.fiber?.let { pf -> cap(o.numAny("fiber_g", "fibre_g", "fiber"), pf, MAX_DAILY_MACRO_CHANGE).first }
        DailySuggestion(k, p, c, f, fiber, o.strAny("reason", "rationale", "notes", "note"), ck || cp || cc || cf)
    }

    const val MAX_DAILY_CHANGE = 0.20
    const val MAX_DAILY_MACRO_CHANGE = 0.35
    const val MIN_DAY_KCAL = 1000.0

    /** The explanation without the trailing ```json block (or bare JSON). */
    fun stripTargetBlock(text: String): String {
        val fence = Regex("""```(?:json)?\s*\{[\s\S]*?\}\s*```""", RegexOption.IGNORE_CASE).findAll(text).lastOrNull()
        val cut = fence?.range?.first ?: AiJson.firstObjectStart(text).takeIf { it >= 0 }
        return (if (cut != null) text.substring(0, cut) else text).trim()
    }

    /** A note when the macros of an estimate are far from its calories (> 20 %). */
    fun consistencyNote(n: Nutrients): String? {
        if (n.kcal < 50) return null
        val diff = abs(n.macroKcal - n.kcal) / n.kcal
        return if (diff > 0.2) "Macros add up to ${n.macroKcal.toInt()} kcal, not ${n.kcal.toInt()}." else null
    }
}
