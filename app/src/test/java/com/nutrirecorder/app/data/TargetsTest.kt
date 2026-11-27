package com.nutrirecorder.app.data

import com.nutrirecorder.app.ai.LlmException
import com.nutrirecorder.app.ai.NutritionAi
import com.nutrirecorder.app.ui.DayStatus
import com.nutrirecorder.app.ui.dayStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class TargetsTest {
    private val sunday = LocalDate.of(2026, 11, 29)
    private val plan = WeekdayPlan().with(DayOfWeek.SUNDAY, DayAdjust(kcal = 600.0, carbs = 130.0, fat = 5.0))
        .with(DayOfWeek.MONDAY, DayAdjust(kcal = -200.0, carbs = -50.0))
    private val base = TargetEntity(sunday.minusDays(30).toEpochDay(), 2400.0, 160.0, 270.0, 75.0, 32.0, weekdays = plan.encode())

    @Test fun weekdayPlanRoundTrips() {
        val back = WeekdayPlan.decode(plan.encode())
        assertEquals(plan.days, back.days)
        assertTrue(WeekdayPlan.decode("").isEmpty)
        assertTrue(WeekdayPlan.decode("not json").isEmpty)
        assertEquals("", WeekdayPlan().encode())
        // Zero changes are dropped.
        assertTrue(plan.with(DayOfWeek.SUNDAY, DayAdjust()).days.keys == setOf(DayOfWeek.MONDAY))
    }

    @Test fun resolvesWeekdayAndDayTargets() {
        val targets = listOf(base)
        val sun = targets.resolve(sunday)!!
        assertEquals(TargetBasis.WEEKDAY, sun.basis)
        assertEquals(3000.0, sun.kcal, 0.0)
        assertEquals(400.0, sun.carbs, 0.0)
        assertEquals(160.0, sun.protein, 0.0)

        val tue = targets.resolve(sunday.plusDays(2))!!
        assertEquals(TargetBasis.PLAN, tue.basis)
        assertEquals(2400.0, tue.kcal, 0.0)
        assertNull(tue.label(sunday.plusDays(2)))

        val own = DayTargetEntity(sunday.toEpochDay(), 3200.0, 165.0, 450.0, 70.0, source = TargetSource.AI)
        val adjusted = targets.resolve(sunday, mapOf(own.epochDay to own))!!
        assertEquals(TargetBasis.DAY, adjusted.basis)
        assertEquals(3200.0, adjusted.kcal, 0.0)
        assertEquals(32.0, adjusted.fiber!!, 0.0) // the day's own target keeps the base fibre when it has none
        assertEquals(3000.0, adjusted.planned(sunday).kcal, 0.0) // what the AI changed it from
        assertEquals("Adjusted for this day by AI", adjusted.label(sunday))

        assertNull(targets.resolve(sunday.minusDays(40))) // before any targets
    }

    @Test fun pastDaysKeepTheirPlan() {
        val newer = base.copy(effectiveFromDay = sunday.plusDays(1).toEpochDay(), weekdays = "")
        val targets = listOf(base, newer)
        assertEquals(3000.0, targets.resolve(sunday)!!.kcal, 0.0)
        assertEquals(2400.0, targets.resolve(sunday.plusDays(7))!!.kcal, 0.0)
    }

    @Test fun parsesAiWeekdayPlanWithNegativeChanges() {
        val text = """
            Long run on Sunday, rest on Monday.
            ```json
            {"SUNDAY": {"kcal": 600, "protein_g": 0, "carbs_g": "130 g", "fat_g": 5}, "monday": {"kcal": "-200", "carbs_g": -50}}
            ```
        """.trimIndent()
        val s = NutritionAi.parseWeekdays(text, 2400.0)
        assertEquals(600.0, s.plan[DayOfWeek.SUNDAY].kcal, 0.0)
        assertEquals(130.0, s.plan[DayOfWeek.SUNDAY].carbs, 0.0)
        assertEquals(-200.0, s.plan[DayOfWeek.MONDAY].kcal, 0.0)
        assertEquals(-50.0, s.plan[DayOfWeek.MONDAY].carbs, 0.0)
        assertTrue(s.plan[DayOfWeek.TUESDAY].isZero)
        assertEquals("Long run on Sunday, rest on Monday.", s.rationale)
    }

    @Test(expected = LlmException::class)
    fun weekdayPlanBelowSafeIntakeIsRejected() {
        NutritionAi.parseWeekdays("""{"FRIDAY": {"kcal": -1600}}""", 2400.0)
    }

    @Test fun dailyAdjustmentIsCappedToAMinorChange() {
        val plan = Nutrients(2400.0, 160.0, 270.0, 75.0, 32.0)
        val ok = NutritionAi.parseDaily("""{"kcal": 2650, "protein_g": 160, "carbs_g": 330, "fat_g": 72, "reason": "Long run done."}""", plan)
        assertEquals(2650.0, ok.kcal, 0.0)
        assertFalse(ok.capped)
        assertEquals("Long run done.", ok.reason)
        assertEquals(32.0, ok.fiber!!, 0.0) // kept from the plan

        val big = NutritionAi.parseDaily("""{"kcal": 4000, "protein_g": 160, "carbs_g": 600, "fat_g": 75}""", plan)
        assertEquals(2400.0 * 1.2, big.kcal, 0.01)
        assertEquals(270.0 * 1.35, big.carbs, 0.01)
        assertTrue(big.capped)
    }

    @Test fun dayStatusAgainstTarget() {
        val t = listOf(base).resolve(sunday.plusDays(2))!! // 2400 kcal
        fun total(kcal: Double, n: Int = 3) = DayTotal(0, kcal, 100.0, 200.0, 60.0, null, n)
        assertEquals(DayStatus.NOT_LOGGED, dayStatus(null, t))
        assertEquals(DayStatus.NOT_LOGGED, dayStatus(total(0.0, 0), t))
        assertEquals(DayStatus.NO_TARGET, dayStatus(total(2000.0), null))
        assertEquals(DayStatus.ON_TARGET, dayStatus(total(2200.0), t))
        assertEquals(DayStatus.UNDER, dayStatus(total(2100.0), t))
        assertEquals(DayStatus.OVER, dayStatus(total(2700.0), t))
    }

    @Test fun aiParsingEdgeCases() {
        // En dash minus, TitleCase keys, a trailing object without day blocks, bare JSON stripped from the text.
        val text = """Rest on Monday. {"Sunday": {"kcal": "+500"}, "Monday": {"kcal": "–200 kcal"}} {"SUNDAY": "long run"}"""
        val s = NutritionAi.parseWeekdays(text, 2400.0)
        assertEquals(500.0, s.plan[DayOfWeek.SUNDAY].kcal, 0.0)
        assertEquals(-200.0, s.plan[DayOfWeek.MONDAY].kcal, 0.0)
        assertFalse(s.rationale.contains("{"))
    }

    @Test(expected = LlmException::class)
    fun weekdayAbsoluteValuesAreRejected() {
        NutritionAi.parseWeekdays("""{"SUNDAY": {"kcal": 2800}}""", 2400.0)
    }

    @Test(expected = LlmException::class)
    fun implausibleDayCaloriesAreRejectedNotCapped() {
        NutritionAi.parseDaily("""{"kcal": 200}""", Nutrients(2400.0, 160.0, 270.0, 75.0))
    }

    @Test fun dayValuesNeverGoNegativeAndFibreIsCapped() {
        val d = NutritionAi.parseDaily("""{"kcal": 2400, "protein_g": -20, "carbs_g": 270, "fat_g": 0, "fiber_g": 500}""", Nutrients(2400.0, 160.0, 270.0, 0.0, 30.0))
        assertEquals(160.0 * 0.65, d.protein, 0.01)
        assertEquals(0.0, d.fat, 0.0) // planned 0 stays 0
        assertEquals(30.0 * 1.35, d.fiber!!, 0.01)
    }

    @Test fun dayTargetWithoutFibreUsesTheWeekdayFibre() {
        val plan = WeekdayPlan().with(DayOfWeek.SUNDAY, DayAdjust(fiber = 8.0))
        val b = base.copy(weekdays = plan.encode())
        val own = DayTargetEntity(sunday.toEpochDay(), 3000.0, 160.0, 400.0, 75.0, fiber = null, source = TargetSource.AI, note = "long run")
        val r = listOf(b).resolve(sunday, mapOf(own.epochDay to own))!!
        assertEquals(40.0, r.fiber!!, 0.0)
        val e = r.asEntity()
        assertEquals(TargetSource.AI, e.source)
        assertEquals("long run", e.note)
        assertEquals("", e.weekdays)
    }
}
