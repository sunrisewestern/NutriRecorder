package com.nutrirecorder.app.data

/** One way to type the amount of a logged portion: [base] is the amount it was logged with. */
data class AmountUnit(val kind: Kind, val chip: String, val suffix: String, val base: Double) {
    enum class Kind { COUNT, GRAMS, PORTION }

    fun amountFor(factor: Double): Double = base * factor
}

/**
 * The amount of something already logged (a diary entry or a meal ingredient): its [label] ("150 g",
 * "2 servings", "1.5 × cup (240 g)") and [grams]. Changing the amount gives a factor that everything
 * else (nutrients, grams, the label) scales by.
 */
class PortionAmount(val label: String, val grams: Double?) {
    private val gramsMatch = GRAMS_LABEL.matchEntire(label)
    private val countMatch = if (gramsMatch == null) COUNT_LABEL.matchEntire(label) else null

    /** "2 servings": count 2, unit "servings"; "1.5 × cup (240 g)": count 1.5, "× cup". Null if the label has no leading number. */
    private val count: Double? = countMatch?.groupValues?.get(1)?.number()?.takeIf { it > 0 }
    private val countTimes = countMatch?.groupValues?.get(2).orEmpty().isNotBlank()
    private val countUnit = countMatch?.groupValues?.get(3)?.replace(GRAMS_SUFFIX, "")?.trim().orEmpty()
    private val countShowsGrams = countMatch?.groupValues?.get(3)?.let { GRAMS_SUFFIX.containsMatchIn(it) } == true

    private val gramsBase: Double? = grams?.takeIf { it > 0 } ?: gramsMatch?.groupValues?.get(1)?.number()?.takeIf { it > 0 }

    /** The units the amount can be typed in, the one it was logged in first. */
    val units: List<AmountUnit> = buildList {
        if (count != null) {
            val chip = countUnit.ifBlank { "servings" }
            add(AmountUnit(AmountUnit.Kind.COUNT, chip, if (countTimes || countUnit.isBlank()) "×" else countUnit, count))
        }
        if (gramsBase != null) add(AmountUnit(AmountUnit.Kind.GRAMS, "grams", "g", gramsBase))
        if (isEmpty()) add(AmountUnit(AmountUnit.Kind.PORTION, "portion", "×", 1.0))
    }

    /** The grams at [factor] times the logged amount, when known. */
    fun gramsFor(factor: Double): Double? = grams?.let { it * factor }

    /** The label at [factor] times the logged amount, in the same words as the original where possible. */
    fun labelFor(factor: Double): String {
        if (kotlin.math.abs(factor - 1.0) < 1e-9) return label
        val newGrams = gramsBase?.let { it * factor }
        if (count != null) {
            val n = count * factor
            val unit = when (countUnit.lowercase()) {
                "serving", "servings" -> if (n == 1.0) "serving" else "servings"
                else -> countUnit
            }
            val text = when {
                countTimes -> "${fmt(n)} × $unit"
                unit.isBlank() -> fmt(n)
                else -> "${fmt(n)} $unit"
            }
            return if (countShowsGrams && newGrams != null) "$text (${fmt(newGrams)} g)" else text
        }
        if (newGrams != null) return "${fmt(newGrams)} g" + gramsMatch?.groupValues?.get(2).orEmpty()
        return if (label.isBlank()) "× ${fmt(factor)}" else "$label × ${fmt(factor)}"
    }

    private companion object {
        private const val NUM = """(\d+(?:[.,]\d+)?)"""
        /** "150 g", "150g (AI estimate)". */
        val GRAMS_LABEL = Regex("""^\s*$NUM\s*g\b(.*)$""", RegexOption.IGNORE_CASE)
        /** "2 servings", "1 × slice (30 g)", "250 ml". */
        val COUNT_LABEL = Regex("""^\s*$NUM\s*(×|x(?=\s))?\s*(.*)$""", RegexOption.IGNORE_CASE)
        /** The weight a serving label ends with: " (30 g)". */
        val GRAMS_SUFFIX = Regex("""\s*\(\s*\d+(?:[.,]\d+)?\s*g\s*\)\s*$""", RegexOption.IGNORE_CASE)

        fun String.number(): Double? = replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    }
}
