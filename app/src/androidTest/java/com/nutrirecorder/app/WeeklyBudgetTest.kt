package com.nutrirecorder.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.NewEntry
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.DayTargetEntity
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.data.TargetSource
import com.nutrirecorder.app.data.WeeklySettings
import com.nutrirecorder.app.widget.WidgetDay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * The weekly budget end to end, on an in-memory database. The week is set to start three days ago,
 * so whatever today is there are three earlier days: 1,880 + 1,900 + 1,860 kcal against 2,000 a day
 * is 360 under, which over the 4 days left makes today +90 kcal.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class WeeklyBudgetTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var db: NutriDatabase
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val app = ApplicationProvider.getApplicationContext<NutriApp>()
    private val today = LocalDate.now()
    private val first = today.minusDays(3)
    private lateinit var savedWeekly: WeeklySettings

    @Before fun setUp() {
        savedWeekly = app.prefs.weekly
        app.prefs.weekly = WeeklySettings(enabled = true, weekStart = first.dayOfWeek)
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        runBlocking {
            db.targetDao().upsert(TargetEntity(effectiveFromDay = 0, kcal = 2000.0, protein = 140.0, carbs = 220.0, fat = 65.0))
            listOf(1880.0, 1900.0, 1860.0).forEachIndexed { i, kcal ->
                app.repository.log(first.plusDays(i.toLong()), MealSlot.LUNCH, listOf(NewEntry("Day ${i + 1}", Nutrients(kcal, 100.0, 200.0, 70.0))))
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun tearDown() {
        scenario.close()
        db.close()
        app.prefs.weekly = savedWeekly
    }

    @Test fun todayShowsTheChangeAndTheWeekExplainsIt() {
        rule.waitUntilAtLeastOneExists(hasTestTag("weekly_note"), 5_000)
        rule.onNodeWithTag("weekly_note").assertTextContains("+90 kcal: 360 under so far this week")
        rule.onNodeWithTag("kcal_target").assertTextEquals("of 2090")
        assertEquals(2090.0, runBlocking { WidgetDay.load(app, today).target!!.kcal }, 0.01)

        rule.onNodeWithTag("weekly_note").performClick()
        rule.onNodeWithTag("week_budget").assertTextContains("14,000 kcal budget", substring = true)
        rule.onNode(hasText("+90") and hasAnyAncestor(hasTestTag("week_breakdown"))).assertExists()

        // Leaving the first day out: 100 + 140 = 240 under, so +60.
        val firstTag = "week_day_${first.dayOfWeek.name.lowercase()}"
        rule.onNodeWithTag("${firstTag}_toggle").performScrollTo().performClick()
        rule.waitUntilAtLeastOneExists(hasText("left out", substring = true), 5_000)
        rule.onNodeWithTag("week_close").performClick()
        rule.waitUntilAtLeastOneExists(hasText("+60 kcal: 240 under so far this week"), 5_000)
        rule.onNodeWithTag("kcal_target").assertTextEquals("of 2060")

        // Leaving today out puts it back on the plan.
        rule.onNodeWithTag("weekly_note").performClick()
        rule.onNodeWithTag("week_day_${today.dayOfWeek.name.lowercase()}_toggle").performScrollTo().performClick()
        rule.onNodeWithTag("week_close").performClick()
        rule.waitUntilAtLeastOneExists(hasText("Left out of the weekly budget"), 5_000)
        rule.onNodeWithTag("kcal_target").assertTextEquals("of 2000")
    }

    @Test fun adjustDialogStartsFromThePlanPlusTheWeeksShare() {
        rule.waitUntilAtLeastOneExists(hasTestTag("adjust_day_target"), 5_000)
        rule.onNodeWithTag("adjust_day_target").performClick()
        rule.onNodeWithTag("day_plan").assertTextContains("2090", substring = true)
        rule.onNodeWithTag("day_plan").assertTextContains("360 under so far this week", substring = true)
    }

    @Test fun anAiChangeForTodayFollowsTheWeekAndIsGivenBack() {
        // The AI set today to 2,290 from 2,090 (plan + the week's 90): +200 for the day, of which the 4 days left give back 50 each.
        runBlocking {
            app.repository.setDayTarget(DayTargetEntity(today.toEpochDay(), 2290.0, 150.0, 260.0, 70.0, source = TargetSource.AI, weeklyKcal = 90.0))
        }
        rule.waitUntilAtLeastOneExists(hasText("+40 kcal: 360 under so far this week, this day's +200 kcal spread over the week"), 5_000)
        rule.onNodeWithTag("kcal_target").assertTextEquals("of 2240")
        assertEquals(2240.0, runBlocking { WidgetDay.load(app, today).target!!.kcal }, 0.01)

        rule.onNodeWithTag("weekly_note").performClick()
        rule.onNodeWithTag("week_budget").assertTextContains("14,000 kcal budget", substring = true)
        rule.onNodeWithTag("week_day_${today.dayOfWeek.name.lowercase()}_detail").assertTextEquals("Target 2,240 kcal · changed +200")
        rule.onNode(hasText("Changed for this day") and hasAnyAncestor(hasTestTag("week_breakdown"))).assertExists()
        rule.onNodeWithTag("week_close").performClick()

        // Typing a day of its own shows what the week leaves of it.
        rule.onNodeWithTag("adjust_day_target").performClick()
        rule.onNodeWithTag("day_plan").assertTextContains("2090", substring = true)
        rule.onNodeWithTag("day_manual").performClick()
        rule.onNodeWithTag("day_kcal").performTextReplacement("2490")
        // +400: (360 − 400) / 4 = −10, so 2,490 − 90 − 10.
        rule.onNodeWithTag("day_weekly_outcome").assertTextContains("2390 kcal for this day", substring = true)
    }

    @Test fun profileSwitchesItOffAndSetsTheFirstDay() {
        rule.onNodeWithTag("tab_PROFILE").performClick()
        rule.onNodeWithTag("weekly_switch").performScrollTo().performClick()
        rule.waitUntil(5_000) { !app.prefs.weekly.enabled }
        rule.onNodeWithTag("week_start").assertExists() // still there: the Trends calendar uses it too
        rule.onNodeWithTag("weekly_switch").performClick()
        rule.waitUntil(5_000) { app.prefs.weekly.enabled }
        rule.onNodeWithTag("week_start").performScrollTo().performClick()
        rule.onNodeWithTag("week_start_monday").performClick()
        rule.waitUntil(5_000) { app.prefs.weekly.weekStart == DayOfWeek.MONDAY }
        rule.onNodeWithTag("week_start").assertTextContains("Monday", substring = true)
    }

    @Test fun offByDefaultShowsNoWeeklyLine() {
        app.prefs.weekly = WeeklySettings()
        assertEquals(DayOfWeek.MONDAY, app.prefs.weekly.weekStart)
        rule.waitUntilAtLeastOneExists(hasTestTag("kcal_target"), 5_000)
        rule.onNodeWithTag("kcal_target").assertTextEquals("of 2000")
        assertEquals(0, rule.onAllNodesWithTagCount("weekly_note"))
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size
}
