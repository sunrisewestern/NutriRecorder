package com.nutrirecorder.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.data.NutriDatabase
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end flows through MainActivity. The app is switched to an in-memory database before
 * the activity starts, so the tests neither need nor touch any real diary data.
 *
 * Logging without a chosen meal uses the meal for the current time, which at night is Snacks, the
 * last card on Today and off-screen on a small display. So checks on Today scroll the list to what
 * they look for ([waitOnToday], [assertEaten]) and pass at any time of day.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AppFlowTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var db: NutriDatabase
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<NutriApp>()
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun tearDown() {
        scenario.close()
        db.close()
    }

    @Test fun quickAddAppearsOnToday() {
        rule.onNodeWithTag("fab_add").performClick()
        rule.onNodeWithTag("add_mode_QUICK").performClick()
        rule.onNodeWithTag("quick_name").performTextInput("Protein shake")
        rule.onNodeWithTag("quick_kcal").performTextInput("250")
        rule.onNodeWithTag("quick_protein").performTextInput("40")
        rule.onNodeWithTag("quick_confirm").performClick()
        waitOnToday(hasText("Protein shake"))
        assertEaten("250")
    }

    @Test fun offlineUsdaResultsShowWhileTypingAndCanBeLogged() {
        rule.onNodeWithTag("tab_FOODS").performClick()
        rule.onNodeWithText("Search").performClick()
        rule.onNodeWithTag("search_field").performTextInput("bananas raw")
        rule.waitUntilAtLeastOneExists(hasText("USDA (offline)"), 15_000)
        rule.waitUntilAtLeastOneExists(hasTestTag("hit_USDA_173944"), 5_000)
        rule.onNodeWithTag("hit_USDA_173944").performClick()
        rule.onNodeWithTag("portion_confirm").performClick()
        rule.onNodeWithTag("tab_TODAY").performClick()
        waitOnToday(hasText("Bananas, raw"))
    }

    @Test fun createMealInFoodsTabAndLogIt() {
        rule.onNodeWithTag("tab_FOODS").performClick()
        rule.onNodeWithText("My meals").performClick()
        rule.onNodeWithTag("new_meal").performClick()
        rule.onNodeWithTag("meal_name").performTextInput("Breakfast bowl")
        rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("add_manual_item"))
        rule.onNodeWithTag("add_manual_item").performClick()
        rule.onNodeWithTag("item_name").performTextInput("Greek yogurt")
        rule.onNodeWithTag("item_kcal").performTextInput("180")
        rule.onNodeWithTag("item_save").performClick()
        rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("meal_save"))
        rule.onNodeWithTag("meal_save").performClick()

        // Back in the list: tap the meal and add it to lunch. (Waiting for "Breakfast bowl" alone could match the editor's name field.)
        val row = hasText("Breakfast bowl") and hasAnyAncestor(hasTestTag("meal_list"))
        rule.waitUntilAtLeastOneExists(row, 5_000)
        rule.onNode(row).performClick()
        rule.onNodeWithTag("meal_detail").assertExists()
        rule.onNodeWithTag("detail_add_LUNCH").performScrollTo().performClick()

        rule.onNodeWithTag("tab_TODAY").performClick()
        waitOnToday(hasText("Breakfast bowl"))
        assertEaten("180")
    }

    @Test fun foodCreatedFromAddScreenIsLoggedAfterSaving() {
        rule.onNodeWithTag("fab_add").performClick()
        rule.onNodeWithTag("add_mode_LABEL").assertExists() // opens the camera, so not clicked here
        rule.onNodeWithTag("add_mode_SEARCH").performClick()
        rule.onNodeWithText("My foods").performClick()
        rule.onNodeWithTag("add_from_label").assertExists()
        rule.onNodeWithTag("add_new_food").performClick()
        rule.onNodeWithTag("ai_help_card").assertExists()
        rule.onNodeWithTag("ai_take").assertExists() // one AI card: photos of the food or its label
        rule.onNodeWithTag("food_name").performScrollTo().performTextInput("Oat bar")
        rule.onNodeWithTag("food_kcal").performScrollTo().performTextInput("400")
        rule.onNodeWithTag("food_save").performScrollTo().performClick()

        // Saved, then offered for logging to the meal the add screen was opened for.
        rule.waitUntilAtLeastOneExists(hasTestTag("portion_confirm"), 5_000)
        rule.onNodeWithTag("portion_amount").performTextReplacement("50")
        rule.onNodeWithTag("portion_confirm").performClick()
        waitOnToday(hasText("Oat bar"))
        assertEaten("200")
    }

    /** [slot]: pick the meal explicitly; by default quick add uses the meal for the current time. */
    private fun quickAdd(name: String, kcal: String, slot: String? = null) {
        rule.onNodeWithTag("fab_add").performClick()
        rule.onNodeWithTag("add_mode_QUICK").performClick()
        slot?.let { rule.onNodeWithTag("slot_$it").performClick() }
        rule.onNodeWithTag("quick_name").performTextInput(name)
        rule.onNodeWithTag("quick_kcal").performTextInput(kcal)
        rule.onNodeWithTag("quick_confirm").performClick()
        waitOnToday(hasText(name))
    }

    /** Waits until Today's list holds a node matching [matcher], scrolling the list to it. */
    private fun waitOnToday(matcher: SemanticsMatcher, timeoutMs: Long = 5_000) {
        rule.waitUntil(timeoutMs) {
            runCatching { rule.onNodeWithTag("today_list").performScrollToNode(matcher) }.isSuccess
        }
    }

    /** The eaten kcal in the summary at the top of Today, scrolled back into view first. */
    private fun assertEaten(kcal: String) {
        rule.onNodeWithTag("today_list").performScrollToNode(hasTestTag("kcal_eaten"))
        rule.onNodeWithTag("kcal_eaten").assertTextEquals(kcal)
    }

    @Test fun deleteShowsUndoThatBringsTheEntryBack() {
        quickAdd("Apple", "95")
        rule.onNodeWithText("Apple").performClick()
        rule.onNodeWithTag("edit_delete").performClick()
        rule.waitUntilDoesNotExist(hasText("Apple"), 5_000)
        rule.waitUntilAtLeastOneExists(hasText("Undo"), 5_000)
        rule.onNodeWithText("Undo").performClick()
        waitOnToday(hasText("Apple"))
        assertEaten("95")
    }

    @Test fun multiSelectMovesEntriesToAnotherMeal() {
        // Not the current time's meal: between 17:00 and 21:59 that is Dinner, and moving there would be a no-op.
        quickAdd("Banana", "105", slot = "BREAKFAST")
        rule.onNodeWithText("Banana").performTouchInput { longClick() }
        rule.onNodeWithTag("selection_count").assertTextEquals("1 selected")
        rule.onNodeWithTag("sel_move").performClick()
        rule.onNodeWithTag("place_slot_DINNER").performClick()
        rule.onNodeWithTag("place_confirm").performClick()
        rule.onNodeWithTag("today_list").performScrollToNode(hasTestTag("slot_card_DINNER"))
        rule.waitUntilAtLeastOneExists(hasText("Banana") and hasAnyAncestor(hasTestTag("slot_card_DINNER")), 5_000)
        rule.onNodeWithTag("selection_bar").assertDoesNotExist()
        // The move can be undone too.
        rule.waitUntilAtLeastOneExists(hasText("Undo"), 5_000)
    }

    @Test fun settingsOpensASectionAndGoesBack() {
        rule.onNodeWithTag("tab_SETTINGS").performClick()
        rule.onNodeWithTag("settings_HEALTH").performClick()
        rule.onNodeWithTag("settings_page_title").assertTextEquals("Health Connect")
        rule.onNodeWithTag("settings_back").performClick()
        rule.onNodeWithTag("settings_hub").assertExists()
        rule.onNodeWithTag("settings_MODELS").performClick()
        rule.waitUntilAtLeastOneExists(hasText("Daily adjustment"), 5_000)
    }

    @Test fun trendsCalendarOpensADayInTheDiary() {
        quickAdd("Rice", "300")
        rule.onNodeWithTag("tab_TRENDS").performClick()
        rule.onNodeWithTag("trends").performScrollToNode(hasTestTag("compliance_calendar"))
        val today = java.time.LocalDate.now().dayOfMonth
        rule.onNodeWithTag("cal_day_${today}_NO_TARGET").performClick()
        waitOnToday(hasText("Rice"))
        rule.onNodeWithTag("today_list").performScrollToIndex(0) // the day title is the first item
        rule.onNodeWithTag("day_title", useUnmergedTree = true).assertTextEquals("Today")
    }
}
