package com.nutrirecorder.app.profile

import kotlin.math.abs
import kotlin.math.roundToInt

data class CalculatedTargets(
    val bmr: Double,
    val tdee: Double,
    val kcal: Double,
    val protein: Double,
    val carbs: Double,
    val fat: Double,
    val fiber: Double,
    val notes: List<String>,
)

/**
 * Evidence-based starting targets:
 * - BMR: Katch-McArdle when a plausible body-fat % is known, else Mifflin-St Jeor.
 * - TDEE = BMR × activity factor; goal adjusts by rate × 7700 kcal/kg, capped at −25 % / +15 % of TDEE
 *   and never below BMR (or 1200 / 1500 kcal) when losing.
 * - Protein in g/kg of a reference weight (lean-mass based, or BMI-25 weight for high BMI).
 * - Fat ≥ 25 % of energy and ≥ 0.6 g/kg; carbohydrate fills the rest (never negative).
 * - Fibre 14 g per 1000 kcal, 25–45 g.
 */
object TargetCalculator {
    const val KCAL_PER_KG = 7700.0

    fun calculate(p: Profile, currentYear: Int): CalculatedTargets? {
        val sex = p.sex ?: return null
        val age = currentYear - (p.birthYear ?: return null)
        val h = p.heightCm?.takeIf { it in 100.0..250.0 } ?: return null
        val w = p.weightKg?.takeIf { it in 30.0..300.0 } ?: return null
        if (age !in 14..100) return null
        val notes = mutableListOf<String>()

        val bf = p.bodyFatPct?.takeIf { it in 3.0..60.0 }
        val lbm = bf?.let { w * (1 - it / 100) }
        val bmr = if (lbm != null) {
            notes += "BMR from lean mass (Katch-McArdle, ${bf.roundToInt()} % body fat)."
            370 + 21.6 * lbm
        } else {
            notes += "BMR from Mifflin-St Jeor (add body fat % for a lean-mass estimate)."
            10 * w + 6.25 * h - 5 * age + if (sex == Sex.MALE) 5 else -161
        }
        val tdee = bmr * p.activity.factor

        val rate = p.rateKgPerWeek.coerceIn(0.0, 1.5)
        var delta = when (p.goal) {
            Goal.LOSE -> -rate * KCAL_PER_KG / 7
            Goal.GAIN -> rate * KCAL_PER_KG / 7
            Goal.MAINTAIN -> 0.0
        }
        val maxDeficit = -0.25 * tdee
        val maxSurplus = 0.15 * tdee
        if (delta < maxDeficit) {
            delta = maxDeficit
            notes += "Deficit capped at 25 % of maintenance; the planned rate is too fast to do safely."
        }
        if (delta > maxSurplus) {
            delta = maxSurplus
            notes += "Surplus capped at 15 % of maintenance to limit fat gain."
        }
        var kcal = tdee + delta
        if (p.goal == Goal.LOSE) {
            val floor = maxOf(bmr, if (sex == Sex.FEMALE) 1200.0 else 1500.0)
            if (kcal < floor) {
                kcal = floor
                notes += "Calories kept at ${floor.roundToInt()} kcal, the minimum for your BMR."
            }
        }

        // Reference weight for protein: lean-mass based if known, else cap at a BMI-25 weight.
        val bmi25 = 25 * (h / 100) * (h / 100)
        val refWeight = when {
            lbm != null -> minOf(w, lbm / 0.85)
            w > bmi25 -> bmi25
            else -> w
        }
        val strength = p.training.any { it.strength }
        val endurance = p.training.any { it.endurance }
        val gPerKg = when {
            strength && p.goal == Goal.LOSE -> 2.0
            strength -> 1.8
            endurance && p.goal == Goal.LOSE -> 1.8
            endurance -> 1.5
            p.goal == Goal.LOSE -> 1.6
            else -> 1.2
        }
        val protein = gPerKg * refWeight
        notes += "Protein ${"%.1f".format(gPerKg)} g/kg of ${refWeight.roundToInt()} kg" +
            (if (refWeight < w - 0.5) " (reference weight)" else "") + "."

        val fatFloor = 0.6 * refWeight
        var fat = maxOf(0.25 * kcal / 9, fatFloor)
        var carbs = (kcal - protein * 4 - fat * 9) / 4
        if (carbs < 0) {
            fat = fatFloor
            carbs = (kcal - protein * 4 - fat * 9) / 4
            if (carbs < 0) {
                carbs = 0.0
                kcal = protein * 4 + fat * 9
                notes += "Calories raised to cover the protein and fat minimums."
            }
        }
        if (endurance && carbs / w < 3) notes += "Carbohydrate is under 3 g/kg; long or hard sessions may need more on training days."
        val fiber = (14 * kcal / 1000).coerceIn(25.0, 45.0)

        return CalculatedTargets(
            bmr = bmr,
            tdee = tdee,
            kcal = roundTo(kcal, 10),
            protein = protein.roundToInt().toDouble(),
            carbs = carbs.roundToInt().toDouble(),
            fat = fat.roundToInt().toDouble(),
            fiber = fiber.roundToInt().toDouble(),
            notes = notes,
        )
    }

    /** Warns when manually entered macros don't add up to the calorie target (more than 10 % apart). */
    fun mismatch(kcal: Double, protein: Double, carbs: Double, fat: Double): String? {
        if (kcal <= 0) return null
        val macro = protein * 4 + carbs * 4 + fat * 9
        return if (abs(macro - kcal) / kcal > 0.10) "Macros add up to ${macro.roundToInt()} kcal, not ${kcal.roundToInt()}." else null
    }

    private fun roundTo(v: Double, step: Int) = (v / step).roundToInt() * step.toDouble()
}
