package com.nutrirecorder.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.ai.EstimatedItem
import com.nutrirecorder.app.data.DayTotal
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.LogEntryEntity
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.PortionUnit
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.data.TargetSource
import com.nutrirecorder.app.profile.CalculatedTargets
import com.nutrirecorder.app.ui.CalculatorDialog
import com.nutrirecorder.app.ui.MealEditorContent
import com.nutrirecorder.app.ui.PhotoReviewContent
import com.nutrirecorder.app.ui.PortionDialog
import com.nutrirecorder.app.ui.QuickAddDialog
import com.nutrirecorder.app.ui.SearchState
import com.nutrirecorder.app.ui.TargetsCard
import com.nutrirecorder.app.ui.TodayContent
import com.nutrirecorder.app.ui.TodayState
import com.nutrirecorder.app.ui.TrendsContent
import com.nutrirecorder.app.ui.theme.NutriRecorderTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/** Screens with fake data: no database, network or real user data. */
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    @get:Rule val rule = createComposeRule()

    private val day = LocalDate.of(2026, 11, 26)
    private fun entry(id: Long, slot: MealSlot, name: String, kcal: Double, protein: Double = 10.0) = LogEntryEntity(
        id = id, epochDay = day.toEpochDay(), slot = slot, loggedAt = id, zoneOffsetSec = 0, name = name,
        amountLabel = "1 bowl", nutrients = Nutrients(kcal, protein, 40.0, 10.0),
    )

    @Test fun todayShowsTotalsEntriesAndRemaining() {
        var addedSlot: MealSlot? = null
        var shifted = 0L
        rule.setContent {
            NutriRecorderTheme {
                TodayContent(
                    state = TodayState(
                        day, day,
                        listOf(entry(1, MealSlot.BREAKFAST, "Oatmeal", 350.0), entry(2, MealSlot.LUNCH, "Chicken salad", 520.0)),
                        TargetEntity(0, 2000.0, 150.0, 200.0, 70.0),
                        burned = 300.0,
                    ),
                    onShiftDay = { shifted += it }, onPickDay = {}, onAdd = { addedSlot = it }, onEdit = {}, onSaveSlotAsMeal = {}, onCopySlotToToday = {},
                )
            }
        }
        rule.onNodeWithTag("day_title", useUnmergedTree = true).assertTextEquals("Today")
        rule.onNodeWithTag("kcal_eaten").assertTextEquals("870")
        rule.onNodeWithTag("kcal_remaining").assertTextEquals("1130 left")
        rule.onNodeWithText("Oatmeal").assertIsDisplayed()
        rule.onNodeWithTag("today_list").performScrollToNode(hasTestTag("add_DINNER"))
        rule.onNodeWithTag("add_DINNER").performClick()
        assertEquals(MealSlot.DINNER, addedSlot)
        rule.onNodeWithTag("today_list").performScrollToIndex(0)
        rule.onNodeWithContentDescription("Previous day").performClick()
        assertEquals(-1L, shifted)
    }

    @Test fun overTargetShowsOver() {
        rule.setContent {
            NutriRecorderTheme {
                TodayContent(
                    TodayState(day, day.plusDays(1), listOf(entry(1, MealSlot.DINNER, "Pizza", 2300.0)), TargetEntity(0, 2000.0, 150.0, 200.0, 70.0), null),
                    {}, {}, {}, {}, {}, {},
                )
            }
        }
        rule.onNodeWithTag("day_title", useUnmergedTree = true).assertTextEquals("Yesterday")
        rule.onNodeWithTag("kcal_remaining").assertTextEquals("300 over")
    }

    @Test fun quickAddComputesCaloriesFromMacros() {
        var result: Pair<Nutrients, MealSlot>? = null
        rule.setContent { NutriRecorderTheme { QuickAddDialog(MealSlot.LUNCH, onDismiss = {}) { _, n, s -> result = n to s } } }
        rule.onNodeWithTag("quick_protein").performTextInput("30")
        rule.onNodeWithTag("quick_carbs").performTextInput("40")
        rule.onNodeWithTag("quick_fat").performTextInput("10")
        rule.onNodeWithTag("slot_SNACK").performClick()
        rule.onNodeWithTag("quick_confirm").performClick()
        assertEquals(370.0, result!!.first.kcal, 0.01)
        assertEquals(MealSlot.SNACK, result!!.second)
    }

    @Test fun portionDialogScalesAndSwitchesUnits() {
        val oats = FoodEntity(id = 7, name = "Oats", nutrients = Nutrients(380.0, 13.0, 60.0, 7.0), servingGrams = 40.0, servingLabel = "cup")
        var confirmed: Pair<Double, PortionUnit>? = null
        rule.setContent {
            NutriRecorderTheme {
                PortionDialog(oats, MealSlot.BREAKFAST, "Add", onDismiss = {}, onConfirm = { a, u, _ -> confirmed = a to u })
            }
        }
        rule.onNodeWithTag("portion_kcal").assertTextEquals("152 kcal") // default: one serving's weight in grams
        rule.onNodeWithTag("portion_amount").performTextReplacement("100")
        rule.onNodeWithTag("portion_kcal").assertTextEquals("380 kcal")
        rule.onNodeWithText("cup").performClick() // switch to servings; amount converts to 2.5
        rule.onNodeWithTag("portion_kcal").assertTextEquals("380 kcal")
        rule.onNodeWithTag("portion_confirm").performClick()
        assertEquals(2.5, confirmed!!.first, 0.001)
        assertEquals(PortionUnit.SERVING, confirmed!!.second)
    }

    @Test fun photoReviewEditsAndLogs() {
        var logged = false
        rule.setContent {
            var items by mutableStateOf(
                listOf(
                    EstimatedItem("rice", 200.0, Nutrients(260.0, 5.0, 56.0, 0.6), "high"),
                    EstimatedItem("chicken curry", 180.0, Nutrients(340.0, 30.0, 10.0, 18.0), "medium"),
                ),
            )
            NutriRecorderTheme {
                PhotoReviewContent(items, "Assumed 1 tbsp oil", "Test AI", MealSlot.DINNER, {}, { items = it }, { logged = true }, {})
            }
        }
        rule.onNodeWithTag("estimate_total").assertTextEquals("Total 600 kcal")
        rule.onNodeWithContentDescription("Remove rice").performClick()
        rule.onNodeWithTag("estimate_total").assertTextEquals("Total 340 kcal")
        rule.onNodeWithTag("log_estimate").assertTextEquals("Log 1 item(s)").performClick()
        assertTrue(logged)
    }

    @Test fun photoReviewWeightChangeScalesValues() {
        rule.setContent {
            var items by mutableStateOf(listOf(EstimatedItem("rice", 200.0, Nutrients(260.0, 5.0, 56.0, 0.6))))
            NutriRecorderTheme { PhotoReviewContent(items, "", "Test AI", MealSlot.LUNCH, {}, { items = it }, {}, {}) }
        }
        rule.onNodeWithTag("estimate_item_0").performClick()
        // Typed digit by digit, like a keyboard: scaling must not compound per keystroke.
        rule.onNodeWithTag("est_grams").performTextClearance()
        listOf("3", "0", "0").forEach { rule.onNodeWithTag("est_grams").performTextInput(it) }
        rule.onNodeWithTag("est_save").performClick()
        rule.onNodeWithTag("estimate_total").assertTextEquals("Total 390 kcal")
    }

    @Test fun targetsCardShowsValuesAndActions() {
        var askedAi = false
        rule.setContent {
            NutriRecorderTheme {
                TargetsCard(TargetEntity(day.toEpochDay(), 2200.0, 160.0, 240.0, 70.0, 32.0, TargetSource.AI, "**Because** you lift."), {}, {}, { askedAi = true })
            }
        }
        rule.onNodeWithTag("target_kcal").assertTextEquals("2200")
        rule.onNodeWithTag("target_protein").assertTextEquals("160g")
        rule.onNodeWithText("Why these targets?").performClick()
        rule.onNodeWithText("you lift.", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("targets_ai").performClick()
        assertTrue(askedAi)
    }

    @Test fun emptyTargetsCard() {
        rule.setContent { NutriRecorderTheme { TargetsCard(null, {}, {}, {}) } }
        rule.onNodeWithText("Not set yet").assertIsDisplayed()
    }

    @Test fun calculatorDialogApplies() {
        var applied = false
        rule.setContent {
            NutriRecorderTheme {
                CalculatorDialog(CalculatedTargets(1780.0, 2759.0, 2760.0, 96.0, 421.0, 77.0, 39.0, listOf("BMR from Mifflin-St Jeor.")), {}, { applied = true })
            }
        }
        rule.onNodeWithTag("calc_kcal").assertTextEquals("2760 kcal")
        rule.onNodeWithTag("calc_apply").performClick()
        assertTrue(applied)
    }

    @Test fun mealEditorBuildsMealWithServings() {
        var saved: Pair<MealEntity, List<MealItemEntity>>? = null
        rule.setContent {
            NutriRecorderTheme {
                val items = remember { mutableStateListOf<MealItemEntity>() }
                MealEditorContent(null, items, SearchState(), emptyList(), {}, {}, {}, onSave = { m, i -> saved = m to i }, onDelete = {})
            }
        }
        rule.onNodeWithTag("meal_name").performTextInput("Overnight oats")
        listOf("Oats" to "300", "Milk" to "150").forEach { (name, kcal) ->
            rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("add_manual_item"))
            rule.onNodeWithTag("add_manual_item").performClick()
            rule.onNodeWithTag("item_name").performTextInput(name)
            rule.onNodeWithTag("item_kcal").performTextInput(kcal)
            rule.onNodeWithTag("item_save").performClick()
        }
        rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("meal_makes"))
        rule.onNodeWithTag("meal_makes").performTextReplacement("2")
        rule.onNodeWithTag("meal_per_serving").assertTextEquals("225 kcal / serving")
        rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("meal_save"))
        rule.onNodeWithTag("meal_save").performClick()
        assertEquals("Overnight oats", saved!!.first.name)
        assertEquals(2.0, saved!!.first.servings, 0.0)
        assertEquals(listOf("Oats", "Milk"), saved!!.second.map { it.name })
    }

    @Test fun trendsShowAveragesOfLoggedDays() {
        val totals = listOf(
            DayTotal(day.toEpochDay() - 1, 2000.0, 100.0, 200.0, 70.0, null, 3),
            DayTotal(day.toEpochDay(), 2600.0, 120.0, 300.0, 80.0, 30.0, 4),
        )
        rule.setContent { NutriRecorderTheme { TrendsContent(7, totals, listOf(TargetEntity(0, 2100.0, 120.0, 220.0, 70.0)), day, {}) } }
        rule.onNodeWithText("2300").assertIsDisplayed()
        rule.onNodeWithText("2/7").assertIsDisplayed()
        rule.onNodeWithText("1/2").assertIsDisplayed()
    }
}
