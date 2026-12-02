package com.nutrirecorder.app.data

import kotlin.math.roundToInt

/**
 * Energy and macros for some amount of food. Fibre, sugar and sodium are optional: a value that
 * the source didn't give stays null (and is left out of Health Connect) instead of becoming 0.
 */
data class Nutrients(
    val kcal: Double = 0.0,
    val protein: Double = 0.0,
    val carbs: Double = 0.0,
    val fat: Double = 0.0,
    val fiber: Double? = null,
    val sugar: Double? = null,
    val sodiumMg: Double? = null,
) {
    operator fun plus(o: Nutrients) = Nutrients(
        kcal = kcal + o.kcal,
        protein = protein + o.protein,
        carbs = carbs + o.carbs,
        fat = fat + o.fat,
        fiber = addOpt(fiber, o.fiber),
        sugar = addOpt(sugar, o.sugar),
        sodiumMg = addOpt(sodiumMg, o.sodiumMg),
    )

    fun scale(f: Double): Nutrients {
        val k = if (f.isFinite() && f > 0) f else 0.0
        return Nutrients(kcal * k, protein * k, carbs * k, fat * k, fiber?.times(k), sugar?.times(k), sodiumMg?.times(k))
    }

    /** Negative, NaN or infinite values (bad data from a database or a model) become 0 / null. */
    fun sanitized() = Nutrients(
        kcal = kcal.clean(), protein = protein.clean(), carbs = carbs.clean(), fat = fat.clean(),
        fiber = fiber?.cleanOpt(), sugar = sugar?.cleanOpt(), sodiumMg = sodiumMg?.cleanOpt(),
    )

    /** Energy implied by the macros (4/4/9 kcal per gram). */
    val macroKcal: Double get() = protein * 4 + carbs * 4 + fat * 9

    /**
     * How the macro energy splits between protein, carbs and fat (each 0..1, together 1), for the
     * calorie ring's macro colours. Null when the food has no macros (calories only).
     */
    val macroShares: Triple<Double, Double, Double>? get() {
        val p = protein.coerceAtLeast(0.0) * 4
        val c = carbs.coerceAtLeast(0.0) * 4
        val f = fat.coerceAtLeast(0.0) * 9
        val total = p + c + f
        if (!total.isFinite() || total <= 0) return null
        return Triple(p / total, c / total, f / total)
    }

    val isEmpty: Boolean get() = kcal <= 0 && protein <= 0 && carbs <= 0 && fat <= 0

    companion object {
        val ZERO = Nutrients()
        private fun addOpt(a: Double?, b: Double?): Double? = if (a == null && b == null) null else (a ?: 0.0) + (b ?: 0.0)
        private fun Double.clean() = if (isFinite() && this > 0) this else 0.0
        private fun Double.cleanOpt(): Double? = if (isFinite() && this >= 0) this else null

        fun sum(list: Iterable<Nutrients>): Nutrients = list.fold(ZERO) { a, b -> a + b }
    }
}

/** "12" / "12.5" / "0.4": whole numbers without decimals, small numbers with one. */
fun fmt(v: Double): String = when {
    !v.isFinite() -> "–"
    v >= 100 || v == v.roundToInt().toDouble() -> v.roundToInt().toString()
    else -> "%.1f".format(v)
}

fun fmtKcal(v: Double): String = v.roundToInt().toString()
