package com.nutrirecorder.app.data

import com.nutrirecorder.app.ai.NutritionAi
import com.nutrirecorder.app.profile.Goal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BodyTrendTest {
    private val today = LocalDate.of(2026, 12, 7)
    private val target = TargetEntity(effectiveFromDay = 0, kcal = 2000.0, protein = 150.0, carbs = 200.0, fat = 65.0)

    private fun weighIn(day: LocalDate, kg: Double, source: BodySource = BodySource.SAMSUNG, fat: Double? = null, muscle: Double? = null, hour: Int = 7) =
        BodyMeasurementEntity("${source.name}:$day:$hour", source, day.toEpochDay() * 86_400_000L + hour * 3_600_000L, day.toEpochDay(), kg, fat, muscle)

    /** 28 days losing 0.5 kg a week on 2000 kcal, every day logged. */
    private fun losing(): Pair<List<BodyDay>, List<DayTotal>> {
        val days = (0L..27L).map { today.minusDays(27 - it) }
        val body = days.map { d -> weighIn(d, 80.0 - 0.5 / 7 * (d.toEpochDay() - days.first().toEpochDay()), fat = 20.0 - 0.02 * (d.toEpochDay() - days.first().toEpochDay())) }
        val totals = days.map { DayTotal(it.toEpochDay(), 2000.0, 150.0, 200.0, 65.0, null, 3) }
        return BodyTrend.daily(body) to totals
    }

    @Test fun dailyAveragesReadingsOfTheSameDayAcrossSources() {
        val d = today
        val days = BodyTrend.daily(
            listOf(
                weighIn(d, 80.0, BodySource.SAMSUNG, fat = 20.0, muscle = 35.0),
                weighIn(d, 80.4, BodySource.HEALTH_CONNECT, hour = 20),
                weighIn(d.minusDays(1), 81.0),
            ),
        )
        assertEquals(2, days.size)
        assertEquals(d.minusDays(1).toEpochDay(), days.first().epochDay)
        assertEquals(80.2, days.last().weightKg!!, 1e-9)
        assertEquals(20.0, days.last().bodyFatPct!!, 1e-9)
        assertEquals(35.0, days.last().muscleKg!!, 1e-9)
    }

    @Test fun oneWeighInCopiedToBothSourcesCountsOnce() {
        val d = today
        val days = BodyTrend.daily(
            listOf(
                weighIn(d, 80.0, BodySource.SAMSUNG),
                weighIn(d, 80.0, BodySource.HEALTH_CONNECT), // Samsung Health's copy in Health Connect
                weighIn(d, 81.2, BodySource.SAMSUNG, hour = 20),
            ),
        )
        assertEquals(80.6, days.single().weightKg!!, 1e-9)
    }

    @Test fun measuredLossGivesRateMaintenanceAndIntakeForTheGoal() {
        val (body, totals) = losing()
        val c = BodyTrend.check(body, totals, listOf(target), emptyMap(), today.minusDays(27), today, BodyTrend.plannedKgPerWeek(Goal.LOSE, 0.5))!!
        assertEquals(-0.5, c.kgPerWeek!!, 1e-6)
        assertEquals(2000.0, c.avgIntake!!, 1e-6)
        assertEquals(2000.0, c.avgTarget!!, 1e-6)
        assertEquals(2550.0, c.maintenance!!, 1e-3)
        assertEquals(2000.0, c.intakeForGoal!!, 1e-3)
        assertEquals("On track", c.verdict)
        assertEquals(-0.54, c.bodyFatChange!!, 1e-6)
    }

    @Test fun verdictComparesWithThePlannedRate() {
        val (body, totals) = losing()
        fun verdict(goal: Goal, rate: Double) = BodyTrend.check(body, totals, listOf(target), emptyMap(), today.minusDays(27), today, BodyTrend.plannedKgPerWeek(goal, rate))!!.verdict
        assertEquals("Losing faster than planned", verdict(Goal.LOSE, 0.25))
        assertEquals("Losing slower than planned", verdict(Goal.LOSE, 1.0))
        assertEquals("Losing while aiming to maintain", verdict(Goal.MAINTAIN, 0.0))
        assertEquals("Losing while aiming to gain", verdict(Goal.GAIN, 0.25))
    }

    @Test fun aShortSpanGivesATrendButNoMaintenance() {
        val (body, totals) = losing()
        val c = BodyTrend.check(body, totals, listOf(target), emptyMap(), today.minusDays(9), today, -0.5)!!
        assertNotNull(c.kgPerWeek)
        assertNull(c.maintenance)
    }

    @Test fun fewWeighInsOrAThinDiaryGiveNoTrendOrNoMaintenance() {
        val two = BodyTrend.daily(listOf(weighIn(today.minusDays(3), 80.0), weighIn(today, 79.8)))
        val c = BodyTrend.check(two, emptyList(), emptyList(), emptyMap(), today.minusDays(27), today, -0.5)!!
        assertNull(c.kgPerWeek)
        assertEquals("Need more weigh-ins for a trend", c.verdict)
        assertNull(BodyTrend.check(BodyTrend.daily(listOf(weighIn(today, 80.0))), emptyList(), emptyList(), emptyMap(), today.minusDays(27), today, null))

        // Weight trend, but only 5 of 28 days logged: no maintenance estimate.
        val (body, totals) = losing()
        val thin = BodyTrend.check(body, totals.take(5), listOf(target), emptyMap(), today.minusDays(27), today, -0.5)!!
        assertNotNull(thin.kgPerWeek)
        assertNull(thin.maintenance)
    }

    @Test fun describeGivesWeeklyRowsAndTheCheckForTheAi() {
        val (body, totals) = losing()
        val text = BodyTrend.describe(body, totals, listOf(target), emptyMap(), today, -0.5, weeks = 4)!!
        assertTrue(text.contains("| Week from | Logged days | Avg intake kcal |"))
        assertEquals(4, text.lines().count { Regex("^\\| \\d+ \\w+ \\d{4} \\| \\d+/\\d+ \\|").containsMatchIn(it) })
        assertTrue(text.contains("over 27 days"))
        assertTrue(text.contains("Weight trend: −0.50 kg per week"))
        assertTrue(text.contains("Maintenance estimated from intake and weight trend: 2550 kcal/day"))
        assertTrue(text.contains("Assessment: On track"))
        assertNull(BodyTrend.describe(emptyList(), totals, listOf(target), emptyMap(), today, -0.5))
    }

    @Test fun targetPromptCarriesBodyDataOnlyWhenGiven() {
        val with = NutritionAi.targetPrompt("me", "", "", "", bodyText = "- Weight trend: −0.50 kg per week")
        assertTrue(with.contains("## My weight and body composition against what I ate"))
        assertTrue(with.contains("−0.50 kg per week"))
        assertFalse(NutritionAi.targetPrompt("me", "", "", "").contains("body composition"))
    }
}
