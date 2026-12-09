package com.nutrirecorder.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.data.BodyMeasurementEntity
import com.nutrirecorder.app.data.BodySource
import com.nutrirecorder.app.data.DayTotal
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.ui.TrendsContent
import com.nutrirecorder.app.ui.theme.NutriRecorderTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/** 28 days losing 0.5 kg a week on 2000 kcal: fake data only. */
private fun losingWeek(today: LocalDate): Pair<List<BodyMeasurementEntity>, List<DayTotal>> {
    val days = (0L..27L).map { today.minusDays(27 - it) }
    val body = days.mapIndexed { i, d ->
        BodyMeasurementEntity("hc:w:test$i", BodySource.HEALTH_CONNECT, d.toEpochDay() * 86_400_000L + 7 * 3_600_000L, d.toEpochDay(), 80.0 - 0.5 / 7 * i, 20.0 - 0.02 * i, 35.0)
    }
    val totals = days.map { DayTotal(it.toEpochDay(), 2000.0, 150.0, 200.0, 65.0, null, 3) }
    return body to totals
}

@RunWith(AndroidJUnit4::class)
class WeightTrendsScreenTest {
    @get:Rule val rule = createComposeRule()
    private val today = LocalDate.of(2026, 12, 7)
    private val target = TargetEntity(0, 2000.0, 150.0, 200.0, 65.0)

    @Test fun weightCardShowsWeighInsBodyCompositionAndThePlanCheck() {
        val (body, totals) = losingWeek(today)
        var synced = 0
        rule.setContent {
            NutriRecorderTheme {
                TrendsContent(
                    30, totals, listOf(target), today, {},
                    body = body, checkTotals = totals, plannedKgPerWeek = -0.5, onSyncBody = { synced++ },
                )
            }
        }
        rule.onNodeWithTag("trends").performScrollToNode(hasTestTag("plan_check"))
        rule.onNodeWithTag("intake_weight_chart").assertExists()
        rule.onNodeWithTag("body_weight").assertExists()
        rule.onNodeWithText("78.1 kg  −1.9").assertExists()
        rule.onNodeWithText("skeletal muscle").assertExists()
        rule.onNodeWithTag("plan_verdict").assertTextEquals("On track")
        rule.onNodeWithText("Trend −0.50 kg/week (planned −0.50)").assertIsDisplayed()
        rule.onNodeWithText("Estimated maintenance 2550 kcal/day").assertIsDisplayed()
        rule.onNodeWithTag("trends").performScrollToNode(hasTestTag("body_sync"))
        rule.onNodeWithTag("body_sync").performClick()
        assertEquals(1, synced)
    }

    @Test fun withoutWeighInsTheCardSaysWhy() {
        rule.setContent {
            NutriRecorderTheme {
                TrendsContent(7, emptyList(), emptyList(), today, {}, body = emptyList(), bodyNote = "Switch on Health Connect or Samsung Health in Profile to see your weight here.")
            }
        }
        rule.onNodeWithTag("trends").performScrollToNode(hasTestTag("body_trend"))
        rule.onNodeWithTag("body_empty").assertTextEquals("Switch on Health Connect or Samsung Health in Profile to see your weight here.")
        rule.onNodeWithTag("plan_check").assertDoesNotExist()
    }
}

/** Weigh-ins stored in the (in-memory) database show up on Trends next to the diary. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class WeightTrendsFlowTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun storedWeighInsAppearOnTrends() {
        val app = ApplicationProvider.getApplicationContext<NutriApp>()
        val db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        val today = LocalDate.now()
        val (body, _) = losingWeek(today)
        // Stored as Health Connect weigh-ins: the emulator's Health Connect has no weight access, so the
        // sync on opening Trends keeps them (a switched-off Samsung Health copy would be cleared).
        runBlocking { app.repository.replaceBody("hc:w:", 0, Long.MAX_VALUE, body) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            rule.onNodeWithTag("tab_TRENDS").performClick()
            rule.onNodeWithTag("trends").performScrollToNode(hasTestTag("body_trend"))
            rule.waitUntilAtLeastOneExists(hasTestTag("intake_weight_chart"), 5_000)
            rule.onNodeWithTag("body_weight").assertExists()
        } finally {
            scenario.close()
            db.close()
        }
    }
}
