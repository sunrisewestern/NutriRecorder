package com.nutrirecorder.app.food

import com.nutrirecorder.app.ai.EstimatedItem
import com.nutrirecorder.app.data.EntrySource
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.NewEntry
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.PortionUnit
import com.nutrirecorder.app.data.fmt
import com.nutrirecorder.app.voice.VoiceCorrector

/** How much of a [FoodMatch] an item is: its values, the grams (null when unknown) and the portion's label. */
data class Portion(val nutrients: Nutrients, val grams: Double?, val label: String)

/**
 * A saved food, a saved meal or a database food that can stand in for one item the AI estimated, at
 * the item's weight. [exact]: its name is the item's (then it is picked for the person, who can
 * change it).
 */
sealed class FoodMatch {
    abstract val name: String
    abstract val exact: Boolean
    /** Short tag for its source: "Mine", "Meal", "USDA", "Open Food Facts". */
    abstract val sourceLabel: String
    /** Stable identity, for telling which chip is picked. */
    abstract val key: String
    abstract fun portion(grams: Double?): Portion

    data class Mine(val food: FoodEntity, override val exact: Boolean = false) : FoodMatch() {
        override val name get() = if (food.brand.isNotBlank()) "${food.name} (${food.brand})" else food.name
        override val sourceLabel get() = "Mine"
        override val key get() = "food:${food.id}"
        override fun portion(grams: Double?): Portion = foodPortion(food, grams)
    }

    data class Meal(val meal: MealWithItems, override val exact: Boolean = false) : FoodMatch() {
        override val name get() = meal.meal.name
        override val sourceLabel get() = "Meal"
        override val key get() = "meal:${meal.meal.id}"

        /** One serving's weight, when every ingredient's weight is known. */
        val servingGrams: Double?
            get() = meal.items.mapNotNull { it.grams }.takeIf { it.size == meal.items.size && it.isNotEmpty() }
                ?.sum()?.let { it / meal.meal.servings.coerceAtLeast(0.01) }

        /** Servings eaten: by weight when both are known, else one. */
        fun servingsFor(grams: Double?): Double {
            val per = servingGrams
            return if (grams != null && per != null && per > 0) grams / per else 1.0
        }

        override fun portion(grams: Double?): Portion {
            val servings = servingsFor(grams)
            val label = if (servings == 1.0) "1 serving" else "${fmt(servings)} servings"
            return Portion(meal.perServing.scale(servings), servingGrams?.let { it * servings }, label)
        }
    }

    data class Database(val hit: FoodHit) : FoodMatch() {
        override val exact get() = false
        override val name get() = if (hit.brand.isNotBlank()) "${hit.name} (${hit.brand})" else hit.name
        override val sourceLabel get() = when (hit.source) {
            FoodSource.OFF -> "Open Food Facts"
            FoodSource.USDA -> "USDA"
            else -> "Database"
        }
        override val key get() = "${hit.source}:${hit.sourceId}"
        override fun portion(grams: Double?): Portion = foodPortion(hit.toEntity(), grams)
    }

    companion object {
        /** By weight when the food has one (per 100 g, or a serving's grams), else one serving. */
        fun foodPortion(food: FoodEntity, grams: Double?): Portion {
            val byWeight = food.per100g || (food.servingGrams ?: 0.0) > 0
            return when {
                grams != null && byWeight -> Portion(food.nutrientsFor(grams, PortionUnit.GRAM), grams, food.portionLabel(grams, PortionUnit.GRAM))
                (food.servingGrams ?: 0.0) > 0 || !food.per100g ->
                    Portion(food.nutrientsFor(1.0, PortionUnit.SERVING), food.gramsFor(1.0, PortionUnit.SERVING), food.portionLabel(1.0, PortionUnit.SERVING))
                else -> Portion(food.nutrientsFor(100.0, PortionUnit.GRAM), 100.0, food.portionLabel(100.0, PortionUnit.GRAM))
            }
        }
    }
}

/** A [FoodMatch] chosen for an item; [ai] is the AI's own item, to go back to. */
data class FoodPick(val match: FoodMatch, val ai: EstimatedItem)

/**
 * The weight to put a food in at: the item's, or the AI's when the picked food had none (a food
 * counted in servings), so swapping between foods doesn't lose it.
 */
val EstimatedItem.matchGrams: Double? get() = grams ?: pick?.ai?.grams

/** This item with [match]'s values at its weight (its name too), or with the AI's values again for null. */
fun EstimatedItem.using(match: FoodMatch?): EstimatedItem {
    val ai = pick?.ai ?: this
    if (match == null) {
        // Back to the AI's values, at the weight shown now; no weight if the AI gave none.
        val weight = grams.takeIf { ai.grams != null } ?: ai.grams
        val k = if (weight != null && ai.grams != null && ai.grams > 0) weight / ai.grams else 1.0
        return ai.copy(grams = weight, nutrients = ai.nutrients.scale(k))
    }
    val p = match.portion(matchGrams)
    return copy(name = match.name, grams = p.grams, nutrients = p.nutrients, pick = FoodPick(match, ai.copy(pick = null)))
}

/** The diary entry for a picked item; [food] is the library copy of a database food (saved on logging). */
fun FoodPick.newEntry(item: EstimatedItem, food: FoodEntity?, photoPath: String?): NewEntry = when (val m = match) {
    is FoodMatch.Meal -> NewEntry(
        name = m.meal.meal.name,
        nutrients = item.nutrients,
        amountLabel = m.portion(item.grams).label,
        grams = item.grams,
        source = EntrySource.MEAL,
        refId = m.meal.meal.id,
        photoPath = photoPath,
    )
    else -> {
        val stored = food ?: (m as? FoodMatch.Mine)?.food
        NewEntry(
            name = item.name,
            nutrients = item.nutrients,
            amountLabel = (stored?.let { FoodMatch.foodPortion(it, item.grams) } ?: m.portion(item.grams)).label,
            grams = item.grams,
            source = EntrySource.FOOD,
            refId = stored?.id?.takeIf { it != 0L },
            photoPath = photoPath,
        )
    }
}

/**
 * Finds which saved foods and meals an AI item may be. Names are compared by their letters (case,
 * accents, spaces and punctuation ignored); otherwise by shared words, and for Chinese by shared
 * pairs of characters: a food is offered when the names share most of their words, or all of the
 * food's words are in the item's name. So "scrambled eggs" offers "Eggs" and 燕麦 offers 燕麦粥, but
 * "lunch bowl" doesn't offer "Açaí bowl".
 */
object FoodMatcher {
    /** Above half: sharing one word of two each ("chicken salad", "chicken breast") is not enough. */
    const val MIN_SCORE = 0.55
    private const val CONTAINED_SCORE = 0.6
    /** Runs of letters and digits in any script but Chinese (whose characters are paired instead). */
    private val WORD = Regex("[\\p{L}\\p{Nd}&&[^\\p{IsHan}]]+")

    /**
     * Words that say how a food is made or served rather than what it is: "low fat milk" and
     * "low fat yogurt" are different foods, "rice" and "fried rice" may be the same.
     */
    private val GENERIC = setOf(
        "a", "an", "and", "of", "with", "in", "on", "the", "or", "w",
        "low", "fat", "free", "reduced", "light", "lite", "whole", "fresh", "plain", "homemade", "home", "made",
        "cooked", "raw", "boiled", "fried", "grilled", "baked", "steamed", "roasted", "roast", "scrambled",
        "iced", "hot", "cold", "large", "small", "medium", "sliced", "chopped", "style", "prepared",
    )

    /** The name's letters, digits and Chinese characters only, lower case and without accents. */
    fun key(name: String): String = VoiceCorrector.fold(name).filter { it.isLetterOrDigit() }

    /**
     * Words (plural "s" dropped, generic ones like "fried" or "with" left out unless there is nothing
     * else) and pairs of neighbouring Chinese characters (a lone one by itself).
     */
    fun tokens(name: String): Set<String> {
        val folded = VoiceCorrector.fold(name)
        val out = HashSet<String>()
        val words = WORD.findAll(folded).map { it.value }.filter { it.length >= 2 || !it[0].isLetter() || it[0].code > 0x7F }
            .map { w -> if (w.length > 3 && w.endsWith("s") && !w.endsWith("ss")) w.dropLast(1) else w }.toList()
        out += words.filterNot { it in GENERIC }.ifEmpty { words }
        var i = 0
        while (i < folded.length) {
            if (!VoiceCorrector.isHan(folded[i])) { i++; continue }
            var end = i
            while (end < folded.length && VoiceCorrector.isHan(folded[end])) end++
            if (end - i == 1) out += folded.substring(i, end) else for (k in i until end - 1) out += folded.substring(k, k + 2)
            i = end
        }
        return out
    }

    /** 1.0 for the same name, else how much the two names share (0..1). */
    fun score(item: String, candidate: String): Double {
        val a = key(item)
        if (a.isNotEmpty() && a == key(candidate)) return 1.0
        val x = tokens(item)
        val y = tokens(candidate)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        val common = x.count { it in y }
        val dice = 2.0 * common / (x.size + y.size)
        // Every word of the food is in the item's name ("Rice" in "rice, white, cooked").
        return if (y.all { it in x }) maxOf(dice, CONTAINED_SCORE) else dice
    }

    fun exact(names: List<String>, candidate: String): Boolean = names.any { it.isNotBlank() && key(it).isNotEmpty() && key(it) == key(candidate) }

    /**
     * Saved foods and meals that may be the item called [names] (its own name and its English one),
     * best first: at most [limit], each scoring at least [MIN_SCORE].
     */
    fun mine(names: List<String>, foods: List<FoodEntity>, meals: List<MealWithItems>, limit: Int = 4): List<FoodMatch> {
        val wanted = names.filter { it.isNotBlank() }
        if (wanted.isEmpty()) return emptyList()
        fun best(candidate: String) = wanted.maxOf { score(it, candidate) }
        val scored = foods.map { f -> FoodMatch.Mine(f, exact(wanted, f.name)) to best(f.name) } +
            meals.map { m -> FoodMatch.Meal(m, exact(wanted, m.meal.name)) to best(m.meal.name) }
        return scored.filter { it.second >= MIN_SCORE }.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    /** The match to pick for the person: the only exact one, if there is exactly one. */
    fun autoPick(options: List<FoodMatch>): FoodMatch? = options.filter { it.exact }.singleOrNull()
}
