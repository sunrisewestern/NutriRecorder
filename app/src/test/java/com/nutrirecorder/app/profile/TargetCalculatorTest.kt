package com.nutrirecorder.app.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetCalculatorTest {
    private val year = 2026
    private val base = Profile(sex = Sex.MALE, birthYear = 1996, heightCm = 180.0, weightKg = 80.0, activity = ActivityLevel.MODERATE)

    @Test fun mifflinMaintenance() {
        val r = TargetCalculator.calculate(base, year)!!
        // 10*80 + 6.25*180 - 5*30 + 5 = 1780; × 1.55 = 2759
        assertEquals(1780.0, r.bmr, 0.01)
        assertEquals(2759.0, r.tdee, 0.01)
        assertEquals(2760.0, r.kcal, 0.0)
        assertEquals(96.0, r.protein, 0.0) // 1.2 g/kg, no training
        assertEquals(r.kcal, r.protein * 4 + r.carbs * 4 + r.fat * 9, 15.0)
    }

    @Test fun katchMcArdleWithBodyFat() {
        val r = TargetCalculator.calculate(base.copy(bodyFatPct = 20.0), year)!!
        assertEquals(370 + 21.6 * 64, r.bmr, 0.01)
    }

    @Test fun implausibleBodyFatIgnored() {
        val r = TargetCalculator.calculate(base.copy(bodyFatPct = 1.0), year)!!
        assertEquals(1780.0, r.bmr, 0.01)
    }

    @Test fun aggressiveLossIsCappedAndFloored() {
        val small = Profile(sex = Sex.FEMALE, birthYear = 1990, heightCm = 155.0, weightKg = 50.0, activity = ActivityLevel.SEDENTARY, goal = Goal.LOSE, rateKgPerWeek = 1.5)
        val r = TargetCalculator.calculate(small, year)!!
        assertTrue(r.kcal >= 1200.0)
        assertTrue(r.kcal >= r.bmr - 10)
        assertTrue(r.carbs >= 0)
        assertTrue(r.notes.any { "capped" in it || "minimum" in it })
    }

    @Test fun strengthLossGetsHighProteinOnReferenceWeight() {
        val heavy = base.copy(weightKg = 120.0, training = setOf(TrainingType.WEIGHTS), goal = Goal.LOSE, rateKgPerWeek = 0.5)
        val r = TargetCalculator.calculate(heavy, year)!!
        // BMI-25 weight for 180 cm = 81 kg → 2.0 g/kg ≈ 162 g, not 240 g
        assertEquals(162.0, r.protein, 1.0)
    }

    @Test fun surplusIsCapped() {
        val r = TargetCalculator.calculate(base.copy(goal = Goal.GAIN, rateKgPerWeek = 1.5), year)!!
        assertTrue(r.kcal <= r.tdee * 1.15 + 10)
    }

    @Test fun fiberClamped() {
        val r = TargetCalculator.calculate(base, year)!!
        assertTrue(r.fiber in 25.0..45.0)
    }

    @Test fun incompleteProfileGivesNull() {
        assertNull(TargetCalculator.calculate(base.copy(sex = null), year))
        assertNull(TargetCalculator.calculate(base.copy(heightCm = 20.0), year))
        assertNotNull(TargetCalculator.calculate(base, year))
    }

    @Test fun mismatchWarning() {
        assertNull(TargetCalculator.mismatch(2000.0, 150.0, 200.0, 67.0)) // 600+800+603 = 2003
        assertNotNull(TargetCalculator.mismatch(2000.0, 100.0, 100.0, 50.0))
    }
}
