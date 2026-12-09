package com.nutrirecorder.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class WeeklyBudgetTest {
    // Monday 2026-11-30 … Sunday 2026-12-06; Thursday is 2026-12-03.
    private val mon = LocalDate.of(2026, 11, 30)
    private val thu = mon.plusDays(3)
    private val on = WeeklySettings(enabled = true)
    // 2,000 kcal: 140 g protein, 220 g carbs (880 kcal), 65 g fat (585 kcal).
    private val base = TargetEntity(effectiveFromDay = 0, kcal = 2000.0, protein = 140.0, carbs = 220.0, fat = 65.0)
    private val targets = listOf(base)

    private fun eaten(vararg kcal: Double): Map<Long, Double> = kcal.withIndex().associate { (i, k) -> mon.plusDays(i.toLong()).toEpochDay() to k }

    private fun budget(
        day: LocalDate = thu,
        eaten: Map<Long, Double> = emptyMap(),
        statuses: Map<Long, DayCount> = emptyMap(),
        settings: WeeklySettings = on,
        dayTargets: Map<Long, DayTargetEntity> = emptyMap(),
        t: List<TargetEntity> = targets,
    ) = WeeklyBudget.compute(day, thu, settings, t, dayTargets, eaten, statuses)

    @Test fun offOrWithoutTargetsGivesNothing() {
        assertNull(budget(settings = WeeklySettings(enabled = false)))
        assertNull(budget(t = emptyList()))
    }

    @Test fun underSoFarIsSpreadOverTheDaysLeft() {
        val b = budget(eaten = eaten(1880.0, 1900.0, 1860.0))!! // 360 under, 4 days left
        assertEquals(360.0, b.balance, 0.01)
        assertEquals(4, b.daysLeft)
        assertEquals(90.0, b.adjust, 0.0)
        assertEquals(2090.0, b.target.kcal, 0.01)
        assertEquals(140.0, b.target.protein, 0.0) // protein stays
        // 90 kcal split 880:585 between carbs and fat
        assertEquals(220.0 + 90 * 880.0 / 1465 / 4, b.target.carbs, 0.01)
        assertEquals(65.0 + 90 * 585.0 / 1465 / 9, b.target.fat, 0.01)
        assertEquals("+90 kcal: 360 under so far this week", b.note())
        assertEquals(14000.0, b.budget, 0.01)
        assertEquals(8000.0 + 360.0, b.leftForRest, 0.01)
    }

    @Test fun overIsCappedAtThreeHundredOrFifteenPercent() {
        val b = budget(eaten = eaten(3500.0, 3500.0, 3000.0))!! // 4,000 over
        assertEquals(-300.0, b.adjust, 0.0)
        assertTrue(b.capped)
        assertEquals("−300 kcal (the most for a day): 4,000 over so far this week", b.note())
        val small = budget(eaten = eaten(3500.0), t = listOf(base.copy(kcal = 1500.0)))!!
        assertEquals(-220.0, small.adjust, 0.0) // 15 % of 1,500 = 225, rounded to 10
    }

    @Test fun barelyLoggedDaysDontCountUnlessMarked() {
        // Monday forgotten (300 kcal), Tuesday and Wednesday on plan.
        val auto = budget(eaten = eaten(300.0, 2000.0, 2000.0))!!
        assertFalse(auto.days[0].counted)
        assertEquals(0.0, auto.adjust, 0.0)
        val marked = budget(eaten = eaten(1200.0, 2000.0, 2000.0), statuses = mapOf(mon.toEpochDay() to DayCount.COUNTED))!!
        assertTrue(marked.days[0].counted)
        assertEquals(200.0, marked.adjust, 0.0) // 800 under over 4 days
        val leftOut = budget(eaten = eaten(2800.0, 2000.0, 2000.0), statuses = mapOf(mon.toEpochDay() to DayCount.LEFT_OUT))!!
        assertEquals(0.0, leftOut.adjust, 0.0)
    }

    @Test fun ownDayTargetFollowsTheWeekAndLeavingTodayOutKeepsThePlan() {
        val e = eaten(1500.0, 1500.0, 1500.0)
        // 1,500 under, less today's own +500, over 4 days: +250.
        val own = budget(eaten = e, dayTargets = mapOf(thu.toEpochDay() to DayTargetEntity(thu.toEpochDay(), 2500.0, 150.0, 300.0, 70.0)))!!
        assertNull(own.heldBy)
        assertEquals(500.0, own.change, 0.0)
        assertEquals(250.0, own.adjust, 0.0)
        assertEquals(2750.0, own.target.kcal, 0.01)
        assertEquals(150.0, own.target.protein, 0.0)
        assertEquals("+250 kcal: 1,500 under so far this week, this day's +500 kcal spread over the week", own.note())
        val out = budget(eaten = e, statuses = mapOf(thu.toEpochDay() to DayCount.LEFT_OUT))!!
        assertEquals(2000.0, out.target.kcal, 0.0)
        assertNull(out.note())
    }

    @Test fun futureDaysShowThePlanAndTreatTodayAsToCome() {
        // Saturday seen from Thursday: Thursday and Friday (even pre-logged) are not earlier days yet.
        val b = budget(day = thu.plusDays(2), eaten = eaten(1500.0, 1500.0, 1500.0, 1800.0, 2000.0))!!
        assertEquals(0.0, b.adjust, 0.0)
        assertFalse(b.days[3].past)
        assertFalse(b.days[4].counted)
        assertEquals(1500.0, b.balance, 0.01)
        assertEquals(4, b.daysLeft)
    }

    @Test fun roundingIsSymmetricAndNeverPassesTheCap() {
        val t = listOf(base.copy(kcal = 1500.0)) // cap 225 → 220
        assertEquals(130.0, budget(eaten = eaten(1100.0, 1400.0, 1500.0), t = t)!!.adjust, 0.0) // 500 under / 4 = 125 → 130
        val under = budget(eaten = eaten(1050.0, 1050.0, 1050.0), t = t)!! // 1,350 under / 4 = 337 → 220
        assertEquals(220.0, under.adjust, 0.0)
        assertTrue(under.capped)
        val over = budget(eaten = eaten(1950.0, 1950.0, 1950.0), t = t)!!
        assertEquals(-220.0, over.adjust, 0.0)
        assertEquals(10.0, budget(eaten = eaten(2020.0 - 40.0, 2000.0, 2000.0))!!.adjust, 0.0) // +20 / 4 = 5 → 10
        assertEquals(-10.0, budget(eaten = eaten(2020.0, 2000.0, 2000.0))!!.adjust, 0.0) // −20 / 4 = −5 → −10
    }

    @Test fun weekStartFollowsTheSetting() {
        val sunday = WeeklySettings(enabled = true, weekStart = DayOfWeek.SUNDAY)
        assertEquals(mon.minusDays(1), WeeklyBudget.weekStart(thu, DayOfWeek.SUNDAY))
        // Sunday 1,000 under counts; Monday is the second day.
        val e = mapOf(mon.minusDays(1).toEpochDay() to 1600.0) + eaten(2000.0, 2000.0, 2000.0)
        val b = budget(eaten = e, settings = sunday)!!
        assertEquals(5, b.days.count { it.past } + 1) // Sun–Wed past, Thu is day 5
        assertEquals(400.0, b.balance, 0.01)
        assertEquals(130.0, b.adjust, 0.0) // 400 / 3 days left = 133 → 130
        assertEquals(mon, WeeklyBudget.weekStart(mon, DayOfWeek.MONDAY))
    }

    @Test fun weekdayPlanFeedsTheBudget() {
        val plan = WeekdayPlan(mapOf(DayOfWeek.SUNDAY to DayAdjust(kcal = 600.0)))
        val b = budget(t = listOf(base.copy(weekdays = plan.encode())))!!
        assertEquals(14600.0, b.budget, 0.01)
    }

    @Test fun onPlanDaysSayOnTrack() {
        val b = budget(eaten = eaten(2000.0, 2010.0, 1995.0))!!
        assertEquals(0.0, b.adjust, 0.0)
        assertEquals("On track this week", b.note())
    }

    @Test fun ownDayTargetKeepsTheWeeksShareForTheAiAndTheDialog() {
        val own = DayTargetEntity(thu.toEpochDay(), 2500.0, 150.0, 300.0, 70.0)
        val b = budget(eaten = eaten(1880.0, 1900.0, 1860.0), dayTargets = mapOf(thu.toEpochDay() to own))!!
        // (360 − 500) / 4 = −35 → −40
        assertEquals(2460.0, b.target.kcal, 0.01)
        assertEquals(90.0, b.share, 0.0)
        assertEquals(2090.0, b.weeklyPlan.kcal, 0.01)
        assertEquals(140.0, b.weeklyPlan.protein, 0.0)
        assertEquals("+90 kcal: 360 under so far this week", b.weeklyPlan.weeklyNote)
    }

    @Test fun anAiChangeFollowsTheWeekAndIsGivenBack() {
        // The AI set today to 2,290 from 2,090 (plan + 90): +200 for the day.
        val ai = DayTargetEntity(thu.toEpochDay(), 2290.0, 150.0, 260.0, 70.0, source = TargetSource.AI, weeklyKcal = 90.0)
        val dt = mapOf(thu.toEpochDay() to ai)
        val b = budget(eaten = eaten(1880.0, 1900.0, 1860.0), dayTargets = dt)!!
        assertEquals(200.0, b.change, 0.01)
        assertEquals(2200.0, b.planned.kcal, 0.01)
        assertEquals(40.0, b.adjust, 0.0) // (360 − 200) / 4
        assertEquals(2240.0, b.target.kcal, 0.01)
        assertEquals(150.0, b.target.protein, 0.0)
        assertEquals(14000.0, b.budget, 0.01) // the week's budget doesn't grow
        // What the dialog says the AI's 2,290 ends up as.
        assertEquals(2240.0, b.dayKcalWith(2290.0), 0.01)
        // Logging an earlier day differently moves the day with the week: 520 under → (520 − 200) / 4 = +80.
        val later = budget(eaten = eaten(1880.0, 1900.0, 1700.0), dayTargets = dt)!!
        assertEquals(2280.0, later.target.kcal, 0.01)
    }

    @Test fun savingTheEditStartUnchangedKeepsTheDay() {
        // A typed +700 over 2,090 (plan + 90): the day shows 2,610, but an edit starts from 2,790 and saves with the 90.
        val e = eaten(1880.0, 1900.0, 1860.0)
        val own = DayTargetEntity(thu.toEpochDay(), 2790.0, 140.0, 400.0, 70.0, weeklyKcal = 90.0)
        val first = budget(eaten = e, dayTargets = mapOf(thu.toEpochDay() to own))!!
        assertEquals(2610.0, first.target.kcal, 0.01) // (360 − 700) / 4 = −85 → −90
        val from = first.editFrom
        assertEquals(2790.0, from.kcal, 0.01)
        val again = DayTargetEntity(thu.toEpochDay(), from.kcal, from.protein, from.carbs, from.fat, weeklyKcal = first.share)
        val second = budget(eaten = e, dayTargets = mapOf(thu.toEpochDay() to again))!!
        assertEquals(first.target.kcal, second.target.kcal, 0.01)
        assertEquals(first.target.carbs, second.target.carbs, 0.01)
        assertEquals(first.target.fat, second.target.fat, 0.01)
    }

    @Test fun theWeeksShareComesOffInThePlansProportion() {
        // Saved with +90 from the plan's 880:585 split, then the AI moved only carbs (+50 g, +200 kcal).
        val carbs = 220.0 + 90 * 880.0 / 1465 / 4 + 50
        val fat = 65.0 + 90 * 585.0 / 1465 / 9
        val own = DayTargetEntity(thu.toEpochDay(), 2290.0, 140.0, carbs, fat, weeklyKcal = 90.0)
        val b = budget(eaten = eaten(1880.0, 1900.0, 1860.0), dayTargets = mapOf(thu.toEpochDay() to own))!!
        assertEquals(270.0, b.planned.carbs, 0.01)
        assertEquals(65.0, b.planned.fat, 0.01)
    }

    @Test fun aLowerOwnTargetEatenInFullCounts() {
        // Monday set to 1,300 (−700) and eaten: 1,300 is under 70 % of the 2,000 plan, but all of the day's own target.
        val mondayOwn = DayTargetEntity(mon.toEpochDay(), 1300.0, 140.0, 100.0, 40.0)
        val b = budget(eaten = eaten(1300.0, 2000.0, 2000.0), dayTargets = mapOf(mon.toEpochDay() to mondayOwn))!!
        assertTrue(b.days[0].counted)
        assertEquals(700.0, b.balance, 0.01)
    }

    @Test fun cappedMatchesTheRoundedChange() {
        // 2 days left, 610 under: 305 a day rounds to 310, so the 300 cap applies.
        val sat = thu.plusDays(2)
        val b = WeeklyBudget.compute(sat, sat, on, targets, emptyMap(), eaten(2000.0, 2000.0, 2000.0, 1700.0, 1690.0), emptyMap())!!
        assertEquals(300.0, b.adjust, 0.0)
        assertTrue(b.capped)
    }

    @Test fun aPastDayChangeCountsAgainstThePlainPlan() {
        // Monday was set to 2,290 (90 of it the week's share, +200 the day's own) and eaten in full: 290 over a 2,000 plan.
        val mondayOwn = DayTargetEntity(mon.toEpochDay(), 2290.0, 140.0, 280.0, 66.0, weeklyKcal = 90.0)
        val b = budget(eaten = eaten(2290.0, 2000.0, 2000.0), dayTargets = mapOf(mon.toEpochDay() to mondayOwn))!!
        assertEquals(2000.0, b.days[0].planned!!, 0.01)
        assertEquals(200.0, b.days[0].change, 0.01)
        assertEquals(-290.0, b.balance, 0.01)
        assertEquals(0.0, b.reserved, 0.0)
        assertEquals(-70.0, b.adjust, 0.0) // −290 / 4 = −72.5 → −70
        assertEquals(14000.0, b.budget, 0.01)
    }

    @Test fun aLaterDaysChangeIsGivenBackFromToday() {
        // Saturday has its own +500; the week is on plan so far.
        val sat = thu.plusDays(2)
        val dt = mapOf(sat.toEpochDay() to DayTargetEntity(sat.toEpochDay(), 2500.0, 140.0, 330.0, 70.0))
        val b = budget(eaten = eaten(2000.0, 2000.0, 2000.0), dayTargets = dt)!!
        assertEquals(500.0, b.reserved, 0.0)
        assertEquals(-130.0, b.adjust, 0.0) // −500 / 4 = −125 → −130
        assertEquals(1870.0, b.target.kcal, 0.01)
        assertEquals("−130 kcal: +500 kcal of day changes spread over the week", b.note())
        assertTrue(b.describe(), b.describe().contains("Sat 5 Dec +500 kcal"))
        // Saturday itself, seen from Thursday: no weekly change yet, its own +500 stands.
        val ahead = budget(day = sat, eaten = eaten(2000.0, 2000.0, 2000.0), dayTargets = dt)!!
        assertEquals(2500.0, ahead.target.kcal, 0.01)
        assertEquals(0.0, ahead.share, 0.0)
    }

    @Test fun describeTellsTheAiTheWeekSoFar() {
        val text = budget(eaten = eaten(1880.0, 300.0, 1860.0))!!.describe()
        assertTrue(text, text.contains("weekly calorie budget is on"))
        assertTrue(text, text.contains("Mon 30 Nov: ate 1,880 of 2,000 kcal planned (counted)"))
        assertTrue(text, text.contains("Tue 1 Dec: ate 300 of 2,000 kcal planned (not counted, looks unfinished)"))
        assertTrue(text, text.contains("Counted days so far: 260 kcal under. 4 days left"))
        assertTrue(text, text.contains("already include +70 kcal from the weekly budget"))
    }

    @Test fun historySummarisesEarlierWeeksAndWeekdays() {
        // Two weeks back, Saturdays run 500 over and Mondays 200 under; one week with nothing logged.
        val e = mutableMapOf<Long, Double>()
        listOf(2L, 3L).forEach { w ->
            val start = mon.minusWeeks(w)
            (0L until 7L).forEach { i -> e[start.plusDays(i).toEpochDay()] = 2000.0 }
            e[start.toEpochDay()] = 1800.0
            e[start.plusDays(5).toEpochDay()] = 2500.0
        }
        val text = WeeklyBudget.history(thu, on, targets, e, emptyMap(), weeks = 4)!!
        assertTrue(text, text.contains("weeks start on Monday"))
        assertTrue(text, text.contains("Week from Mon 9 Nov: 7 days, 14,300 of 14,000 kcal (+300, +43 a day)"))
        assertTrue(text, text.contains("Week from Mon 23 Nov: no fully logged days"))
        assertTrue(text, text.contains("Mon −200 (2)"))
        assertTrue(text, text.contains("Sat +500 (2)"))
        assertNull(WeeklyBudget.history(thu, WeeklySettings(), targets, e, emptyMap()))
    }
}
