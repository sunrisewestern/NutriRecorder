package com.nutrirecorder.app.data

import com.nutrirecorder.app.export.NutritionExportProvider
import com.nutrirecorder.app.ui.TrendStats
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class DataModelTest {
    private val oats = FoodEntity(name = "Oats", nutrients = Nutrients(380.0, 13.0, 60.0, 7.0, fiber = 10.0), servingGrams = 40.0, servingLabel = "1 cup")

    @Test fun per100gFoodScalesByGramsAndServings() {
        assertEquals(152.0, oats.nutrientsFor(40.0, PortionUnit.GRAM).kcal, 0.001)
        assertEquals(304.0, oats.nutrientsFor(2.0, PortionUnit.SERVING).kcal, 0.001)
        assertEquals(8.0, oats.nutrientsFor(2.0, PortionUnit.SERVING).fiber!!, 0.001)
        assertEquals(listOf(PortionUnit.GRAM, PortionUnit.SERVING), oats.units)
        assertEquals("2 × 1 cup (80 g)", oats.portionLabel(2.0, PortionUnit.SERVING))
    }

    @Test fun perServingFoodWithoutWeightOnlyHasServings() {
        val bar = FoodEntity(name = "Bar", per100g = false, nutrients = Nutrients(200.0, 20.0, 20.0, 7.0))
        assertEquals(listOf(PortionUnit.SERVING), bar.units)
        assertEquals(300.0, bar.nutrientsFor(1.5, PortionUnit.SERVING).kcal, 0.001)
        assertEquals(0.0, bar.nutrientsFor(50.0, PortionUnit.GRAM).kcal, 0.0) // unknown weight → nothing, no crash
        assertNull(bar.gramsFor(1.0, PortionUnit.SERVING))
    }

    @Test fun perServingFoodWithWeightConvertsGrams() {
        val bar = FoodEntity(name = "Bar", per100g = false, nutrients = Nutrients(200.0), servingGrams = 50.0)
        assertEquals(100.0, bar.nutrientsFor(25.0, PortionUnit.GRAM).kcal, 0.001)
    }

    @Test fun optionalNutrientsStayNullWhenBothMissing() {
        val sum = Nutrients(100.0, fiber = null) + Nutrients(50.0, fiber = null)
        assertNull(sum.fiber)
        val mixed = Nutrients(100.0, fiber = 2.0) + Nutrients(50.0)
        assertEquals(2.0, mixed.fiber!!, 0.0)
    }

    @Test fun versionsAlwaysIncrease() {
        assertEquals(1001L, LogEntryEntity.nextVersion(1000, now = 500))
        assertEquals(5000L, LogEntryEntity.nextVersion(1000, now = 5000))
    }

    @Test fun pastDaysUseSlotTime() {
        val zone = ZoneId.of("America/Toronto")
        val now = Instant.parse("2026-11-26T15:00:00Z")
        val today = now.atZone(zone).toLocalDate()
        assertEquals(now, LogEntryEntity.timeFor(today, MealSlot.DINNER, zone, now))
        val yesterday = LogEntryEntity.timeFor(today.minusDays(1), MealSlot.BREAKFAST, zone, now).atZone(zone)
        assertEquals(today.minusDays(1), yesterday.toLocalDate())
        assertEquals(8, yesterday.hour)
    }

    @Test fun targetHistoryLookup() {
        val list = listOf(TargetEntity(10, 2000.0, 100.0, 200.0, 60.0), TargetEntity(20, 2500.0, 150.0, 250.0, 70.0))
        assertNull(list.targetFor(5))
        assertEquals(2000.0, list.targetFor(15)!!.kcal, 0.0)
        assertEquals(2500.0, list.targetFor(20)!!.kcal, 0.0)
    }

    @Test fun trendStatsCountOnlyLoggedDays() {
        val totals = listOf(
            DayTotal(100, 2000.0, 100.0, 200.0, 70.0, null, 3),
            DayTotal(101, 2600.0, 120.0, 300.0, 80.0, 30.0, 4),
        )
        val stats = TrendStats.of(totals, listOf(TargetEntity(0, 2100.0, 120.0, 220.0, 70.0)), 7)
        assertEquals(2, stats.logged)
        assertEquals(2300.0, stats.avgKcal, 0.0)
        assertEquals(1, stats.onTarget) // 2000 within 10 % of 2100, 2600 isn't
        assertEquals(2, stats.withTarget)
    }

    @Test fun exportJsonHasDaysEntriesAndTargets() {
        val day = LocalDate.of(2026, 11, 26)
        val e = LogEntryEntity(id = 1, epochDay = day.toEpochDay(), slot = MealSlot.LUNCH, loggedAt = 0, zoneOffsetSec = 0, name = "Salad", nutrients = Nutrients(300.0, 10.0, 20.0, 15.0))
        val json = NutritionExportProvider.build(
            day.minusDays(1), day,
            listOf(DayTotal(day.toEpochDay(), 300.0, 10.0, 20.0, 15.0, null, 1)),
            listOf(e),
            listOf(TargetEntity(day.toEpochDay() - 3, 2200.0, 150.0, 230.0, 70.0, source = TargetSource.AI)),
        )
        val root = JSONObject(json)
        assertEquals(1, root.getInt("schemaVersion"))
        val days = root.getJSONArray("days")
        assertEquals(1, days.length())
        val d0 = days.getJSONObject(0)
        assertEquals("2026-11-26", d0.getString("date"))
        assertEquals("lunch", d0.getJSONArray("entries").getJSONObject(0).getString("meal"))
        assertEquals("ai", root.getJSONObject("currentTarget").getString("source"))
        assertTrue(d0.has("target"))
    }
}
