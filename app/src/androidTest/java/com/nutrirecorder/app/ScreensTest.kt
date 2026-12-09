package com.nutrirecorder.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertTextContains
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
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.PortionUnit
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.data.TargetSource
import com.nutrirecorder.app.profile.CalculatedTargets
import com.nutrirecorder.app.ui.CalculatorDialog
import com.nutrirecorder.app.ui.MAX_AI_PHOTOS
import com.nutrirecorder.app.ui.MealEditorContent
import com.nutrirecorder.app.ui.PhotoAttachments
import com.nutrirecorder.app.ui.PhotoReviewContent
import com.nutrirecorder.app.ui.PortionDialog
import com.nutrirecorder.app.ui.QuickAddDialog
import com.nutrirecorder.app.ui.SearchState
import com.nutrirecorder.app.ui.ComplianceCalendar
import com.nutrirecorder.app.ui.WeekdayPlanDialog
import com.nutrirecorder.app.ui.AiWeekdayUi
import com.nutrirecorder.app.ui.DayTargetDialog
import com.nutrirecorder.app.ui.DayAiUi
import com.nutrirecorder.app.ui.SettingsHub
import com.nutrirecorder.app.ui.SettingsPage
import com.nutrirecorder.app.data.WeekdayPlan
import com.nutrirecorder.app.data.resolve
import com.nutrirecorder.app.ai.DailySuggestion
import com.nutrirecorder.app.ui.AiHelpState
import com.nutrirecorder.app.ui.FoodEditorContent
import com.nutrirecorder.app.ui.PlaceDialog
import com.nutrirecorder.app.ui.SelectionActions
import com.nutrirecorder.app.ui.searchResults
import com.nutrirecorder.app.ai.FoodSuggestion
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.ui.TargetsCard
import com.nutrirecorder.app.ui.TodayContent
import com.nutrirecorder.app.ui.TodayState
import com.nutrirecorder.app.ui.TrendsContent
import com.nutrirecorder.app.ui.theme.NutriRecorderTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    // ---- Selection, copy / move ----

    @Test fun longPressStartsSelectionAndTapTogglesWhileSelecting() {
        val toggled = mutableListOf<Long>()
        var edited = 0
        var selection by mutableStateOf(emptySet<Long>())
        rule.setContent {
            NutriRecorderTheme {
                TodayContent(
                    TodayState(day, day, listOf(entry(1, MealSlot.BREAKFAST, "Oatmeal", 350.0), entry(2, MealSlot.BREAKFAST, "Coffee", 5.0)), null, null),
                    {}, {}, {}, { edited++ }, {}, {},
                    selection = selection,
                    selectionActions = SelectionActions(toggle = { toggled += it.id; selection = if (it.id in selection) selection - it.id else selection + it.id }),
                )
            }
        }
        rule.onNodeWithTag("entry_1").performTouchInput { longClick() }
        assertEquals(listOf(1L), toggled)
        rule.onNodeWithTag("selection_count").assertTextEquals("1 selected")
        // While selecting, a tap selects instead of opening the editor.
        rule.onNodeWithTag("entry_2").performClick()
        assertEquals(listOf(1L, 2L), toggled)
        assertEquals(0, edited)
        rule.onNodeWithTag("selection_count").assertTextEquals("2 selected")
    }

    @Test fun selectionBarRunsItsActions() {
        val done = mutableListOf<String>()
        rule.setContent {
            NutriRecorderTheme {
                TodayContent(
                    TodayState(day, day, listOf(entry(1, MealSlot.LUNCH, "Soup", 200.0), entry(2, MealSlot.LUNCH, "Bread", 150.0)), null, null),
                    {}, {}, {}, {}, {}, {},
                    selection = setOf(1L),
                    selectionActions = SelectionActions(
                        selectAll = { done += "all" }, clear = { done += "clear" }, copy = { done += "copy" },
                        move = { done += "move" }, saveAsMeal = { done += "meal" }, delete = { done += "delete" },
                    ),
                )
            }
        }
        listOf("sel_all", "sel_copy", "sel_move", "sel_meal", "sel_delete", "sel_clear").forEach { rule.onNodeWithTag(it).performClick() }
        assertEquals(listOf("all", "copy", "move", "meal", "delete", "clear"), done)
    }

    @Test fun placeDialogReturnsDayAndMeal() {
        val today = LocalDate.of(2026, 11, 27)
        var result: Pair<LocalDate, MealSlot?>? = null
        rule.setContent { NutriRecorderTheme { PlaceDialog("Move 2 items to…", "Move", today, onDismiss = {}) { d, s -> result = d to s } } }
        // Default: today, each entry keeps its meal.
        rule.onNodeWithTag("place_confirm").performClick()
        assertEquals(today to null, result)
        rule.onNodeWithTag("place_day_1").performClick()
        rule.onNodeWithTag("place_slot_DINNER").performClick()
        rule.onNodeWithTag("place_confirm").performClick()
        assertEquals(today.plusDays(1) to MealSlot.DINNER, result)
    }

    // ---- Search: local first ----

    @Test fun searchShowsLocalResultsAndGoesOnlineOnlyOnTap() {
        var submitted = 0
        var state by mutableStateOf(
            SearchState(query = "oat", local = listOf(FoodEntity(id = 7, name = "Oat flakes", source = FoodSource.CUSTOM, nutrients = Nutrients(370.0, 13.0, 59.0, 7.0)))),
        )
        rule.setContent { NutriRecorderTheme { LazyColumn { searchResults(state, onPick = {}, onSubmit = { submitted++ }) } } }
        rule.onNodeWithText("Oat flakes").assertIsDisplayed()
        rule.onNodeWithTag("local_count").assertTextEquals("1 on this phone")
        rule.onNodeWithText("Open Food Facts").assertDoesNotExist()
        rule.onNodeWithTag("search_online").performClick()
        assertEquals(1, submitted)
        state = state.copy(submitted = "oat")
        rule.onNodeWithTag("search_online").assertDoesNotExist()
        rule.onNodeWithText("Open Food Facts").assertIsDisplayed()
    }

    // ---- AI help ----

    @Test fun foodEditorFillsFromAiAnswer() {
        var ai by mutableStateOf<AiHelpState>(AiHelpState.Idle)
        var asked: Pair<String, Boolean>? = null
        var current: FoodSuggestion? = FoodSuggestion("x", "", true, "", null, Nutrients(), "")
        var done = 0
        rule.setContent {
            NutriRecorderTheme {
                FoodEditorContent(
                    initial = FoodEntity(name = "", source = FoodSource.CUSTOM, nutrients = Nutrients()),
                    isNew = true, onClose = {}, onSave = {}, onDelete = {},
                    aiHelp = ai, onAskAi = { d, per100, cur -> asked = d to per100; current = cur }, onAiDone = { done++; ai = AiHelpState.Idle },
                )
            }
        }
        // A new food shows the AI card open at the top.
        rule.onNodeWithTag("ai_help_open").assertDoesNotExist()
        rule.onNodeWithTag("ai_help_text").performTextInput("plain greek yogurt")
        rule.onNodeWithTag("ai_help_ask").assertTextContains("Fill in").performClick()
        assertEquals("plain greek yogurt" to true, asked)
        assertNull(current) // nothing filled in yet
        ai = AiHelpState.Food(FoodSuggestion("Greek yogurt", "", true, "", null, Nutrients(73.0, 9.9, 3.9, 2.0), "USDA."), "Test AI · model")
        rule.waitForIdle()
        assertEquals(1, done)
        rule.onNodeWithTag("food_name").assertTextContains("Greek yogurt")
        rule.onNodeWithTag("food_kcal").assertTextContains("73")
        rule.onNodeWithTag("food_protein").assertTextContains("9.9")
        rule.onNodeWithTag("ai_help_note").assertTextContains("Test AI", substring = true)
    }

    @Test fun foodEditorFillsFromNutritionLabelPhotos() {
        var ai by mutableStateOf<AiHelpState>(AiHelpState.Idle)
        var done = 0
        val table = testPhoto("label_table")
        val side = testPhoto("label_side")
        val photos = mutableStateListOf<String>()
        var preparing by mutableStateOf(0)
        var asked: String? = null
        rule.setContent {
            NutriRecorderTheme {
                FoodEditorContent(
                    initial = FoodEntity(name = "", source = FoodSource.CUSTOM, nutrients = Nutrients()),
                    isNew = true, onClose = {}, onSave = {}, onDelete = {},
                    aiHelp = ai, onAskAi = { d, _, _ -> asked = d }, onAiDone = { done++; ai = AiHelpState.Idle },
                    aiPhotos = PhotoAttachments(photos.toList(), preparing, onRemove = { photos.remove(it) }),
                )
            }
        }
        // One card: camera and gallery first, then the instructions.
        rule.onNodeWithTag("label_card").assertDoesNotExist()
        rule.onNodeWithTag("ai_take").assertIsDisplayed().assertTextContains("Take photo")
        rule.onNodeWithTag("ai_pick").assertIsDisplayed()
        rule.onNodeWithTag("food_name").performTextInput("Oat bar")

        // The table and the side with the serving size go out together.
        photos += table
        preparing = 1
        rule.onNodeWithTag("ai_help_ask").assertIsNotEnabled() // waits for the second photo
        rule.onNodeWithTag("ai_take").assertTextContains("Add photo")
        photos += side
        preparing = 0
        rule.onNodeWithTag("ai_photo_0").assertIsDisplayed()
        rule.onNodeWithTag("ai_photo_1").assertIsDisplayed()
        rule.onNodeWithTag("ai_help_text").performTextInput("per 1 bar")
        rule.onNodeWithTag("ai_help_ask").assertIsEnabled().assertTextContains("Fill in from 2 photos").performClick()
        assertEquals("per 1 bar", asked)

        ai = AiHelpState.Loading(120)
        rule.onNodeWithTag("ai_help_loading").assertIsDisplayed()
        rule.onNodeWithTag("ai_photo_remove_0").assertDoesNotExist() // photos are locked while it runs

        ai = AiHelpState.Error("The AI couldn't use the photos: a photo of a cat")
        rule.onNodeWithTag("ai_help_error").assertTextContains("a photo of a cat", substring = true)
        rule.onNodeWithTag("ai_photo_1").assertIsDisplayed() // kept to retry or swap
        rule.onNodeWithTag("ai_photo_remove_1").performClick()
        rule.onNodeWithTag("ai_photo_1").assertDoesNotExist()

        // The typed name stays even when the label shows one; the printed values fill in.
        ai = AiHelpState.Food(
            FoodSuggestion("OATY BAR", "", false, "1 bar", 40.0, Nutrients(164.0, 3.2, 24.0, 6.0, fiber = 2.4, sugar = 8.0, sodiumMg = 48.0), "Per-serving column.", fromLabel = true),
            "Test AI · vision",
        )
        rule.waitForIdle()
        assertEquals(1, done)
        rule.onNodeWithTag("food_name").assertTextContains("Oat bar")
        rule.onNodeWithTag("food_kcal").performScrollTo().assertTextContains("164")
        rule.onNodeWithTag("food_fat").assertTextContains("6")
        rule.onNodeWithTag("basis_serving").assertIsSelected()
        rule.onNodeWithTag("ai_help_note").assertTextContains("Read from the label by Test AI", substring = true)
    }

    @Test fun foodEditorAdjustsAnExistingFood() {
        var ai by mutableStateOf<AiHelpState>(AiHelpState.Idle)
        var asked: Triple<String, Boolean, FoodSuggestion?>? = null
        rule.setContent {
            NutriRecorderTheme {
                FoodEditorContent(
                    initial = FoodEntity(id = 5, name = "Banana bread", source = FoodSource.CUSTOM, per100g = true, nutrients = Nutrients(326.0, 4.3, 54.6, 10.5)),
                    isNew = false, onClose = {}, onSave = {}, onDelete = {},
                    aiHelp = ai, onAskAi = { d, per100, cur -> asked = Triple(d, per100, cur) }, onAiDone = { ai = AiHelpState.Idle },
                    aiPhotos = PhotoAttachments(),
                )
            }
        }
        // Editing: the card waits behind "Use AI" and offers to adjust what's there.
        rule.onNodeWithTag("ai_help_text").assertDoesNotExist()
        rule.onNodeWithTag("ai_help_open").performClick()
        rule.onNodeWithTag("ai_help_text").performTextInput("make it per 1 slice (60 g)")
        rule.onNodeWithTag("ai_help_ask").assertTextContains("Adjust").performClick()
        val (text, per100, cur) = asked!!
        assertEquals("make it per 1 slice (60 g)", text)
        assertTrue(per100)
        assertEquals("Banana bread", cur!!.name)
        assertEquals(326.0, cur.nutrients.kcal, 0.0)
        assertEquals(10.5, cur.nutrients.fat, 0.0)

        ai = AiHelpState.Food(
            FoodSuggestion("Banana bread", "", false, "1 slice", 60.0, Nutrients(196.0, 2.6, 32.8, 6.3), "Scaled to one 60 g slice."),
            "Test AI · model",
            adjusted = true,
        )
        rule.waitForIdle()
        rule.onNodeWithTag("basis_serving").performScrollTo().assertIsSelected()
        rule.onNodeWithTag("food_kcal").performScrollTo().assertTextContains("196")
        rule.onNodeWithTag("ai_help_note").performScrollTo().assertTextContains("Adjusted by Test AI", substring = true)
    }

    /** A small real JPEG in the test app's cache, standing in for a downscaled camera photo. */
    private fun testPhoto(name: String = "photo"): String {
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val f = java.io.File(ctx.cacheDir, "screens_test_$name.jpg")
        val bmp = android.graphics.Bitmap.createBitmap(64, 48, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(200, 120, 40)) }
        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        return f.absolutePath
    }

    @Test fun foodEditorAsksAiWithPhotosAndNoDescription() {
        val paths = (0 until MAX_AI_PHOTOS).map { testPhoto("food_$it") }
        val photos = mutableStateListOf<String>()
        var asked: Pair<String, Boolean>? = null
        rule.setContent {
            NutriRecorderTheme {
                FoodEditorContent(
                    initial = FoodEntity(name = "", source = FoodSource.CUSTOM, nutrients = Nutrients()),
                    isNew = true, onClose = {}, onSave = {}, onDelete = {},
                    onAskAi = { d, per100, _ -> asked = d to per100 },
                    aiPhotos = PhotoAttachments(photos.toList(), onRemove = { photos.remove(it) }),
                )
            }
        }
        rule.onNodeWithTag("ai_take").assertIsDisplayed()
        rule.onNodeWithTag("ai_pick").assertIsDisplayed()
        rule.onNodeWithTag("ai_help_ask").assertIsNotEnabled() // nothing to go on yet

        photos += paths[0]
        rule.onNodeWithTag("ai_photo_0").assertIsDisplayed()
        rule.onNodeWithTag("ai_help_ask").assertIsEnabled().assertTextContains("Fill in from photo")
        photos += paths[1]
        rule.onNodeWithTag("ai_help_ask").assertTextContains("Fill in from 2 photos").performClick()
        assertEquals("" to true, asked)

        // At the limit the camera and gallery buttons give way to a note.
        photos += paths.drop(2)
        rule.onNodeWithTag("ai_photo_${MAX_AI_PHOTOS - 1}").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("ai_take").assertDoesNotExist()
        rule.onNodeWithTag("ai_photos_full").assertIsDisplayed()

        repeat(MAX_AI_PHOTOS) { rule.onNodeWithTag("ai_photo_remove_0").performClick() }
        rule.onNodeWithTag("ai_photos").assertDoesNotExist()
        rule.onNodeWithTag("ai_take").assertIsDisplayed()
        rule.onNodeWithTag("ai_help_ask").assertIsNotEnabled()
    }

    @Test fun mealEditorBuildsIngredientsFromPhotos() {
        val path = testPhoto("meal_top")
        val path2 = testPhoto("meal_side")
        val items = mutableStateListOf<MealItemEntity>()
        var ai by mutableStateOf<AiHelpState>(AiHelpState.Idle)
        var asked: String? = null
        rule.setContent {
            NutriRecorderTheme {
                MealEditorContent(
                    null, items, SearchState(), emptyList(), {}, {}, {}, onSave = { _, _ -> }, onDelete = {},
                    aiHelp = ai, onAskAi = { d, _, _, _ -> asked = d }, onAiDone = { ai = AiHelpState.Idle },
                    aiPhotos = PhotoAttachments(listOf(path, path2)),
                )
            }
        }
        // With photos attached the card is already open.
        rule.onNodeWithTag("ai_photo_0").assertIsDisplayed()
        rule.onNodeWithTag("ai_photo_1").assertIsDisplayed()
        rule.onNodeWithTag("ai_help_ask").assertTextContains("Fill in from 2 photos")
        rule.onNodeWithTag("ai_help_text").performTextInput("cooked in olive oil")
        rule.onNodeWithTag("ai_help_ask").performClick()
        assertEquals("cooked in olive oil", asked)

        ai = AiHelpState.Meal(
            com.nutrirecorder.app.ai.MealSuggestion(
                "Salmon rice bowl", 1.0,
                listOf(
                    EstimatedItem("salmon fillet", 120.0, Nutrients(250.0, 25.0, 0.0, 16.0)),
                    EstimatedItem("white rice", 180.0, Nutrients(234.0, 4.3, 51.0, 0.5)),
                ),
                "Assumed one tablespoon of oil.",
            ),
            "Test AI · vision",
        )
        rule.waitForIdle()
        assertEquals(2, items.size)
        rule.onNodeWithTag("meal_name").assertTextContains("Salmon rice bowl")
        rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("meal_per_serving"))
        rule.onNodeWithTag("meal_per_serving").assertTextContains("484", substring = true)
    }

    @Test fun mealEditorUpdatesItsIngredientsWithInstructions() {
        val oats = MealItemEntity(id = 11, mealId = 3, position = 0, name = "oats", amountLabel = "1 cup", grams = 80.0, nutrients = Nutrients(300.0, 10.0, 54.0, 5.0), foodId = 7)
        val milk = MealItemEntity(id = 12, mealId = 3, position = 1, name = "milk", amountLabel = "300 g", grams = 300.0, nutrients = Nutrients(190.0, 10.0, 15.0, 10.0))
        val items = mutableStateListOf(oats, milk)
        var ai by mutableStateOf<AiHelpState>(AiHelpState.Idle)
        var asked: Pair<String, List<MealItemEntity>>? = null
        rule.setContent {
            NutriRecorderTheme {
                MealEditorContent(
                    MealWithItems(MealEntity(id = 3, name = "Porridge", servings = 2.0), listOf(oats, milk)), items, SearchState(), emptyList(), {}, {}, {},
                    onSave = { _, _ -> }, onDelete = {},
                    aiHelp = ai, onAskAi = { d, _, _, cur -> asked = d to cur }, onAiDone = { ai = AiHelpState.Idle },
                    aiPhotos = PhotoAttachments(),
                )
            }
        }
        rule.onNodeWithTag("ai_help_open").performClick()
        rule.onNodeWithTag("ai_help_text").performTextInput("oat milk instead, add a banana")
        rule.onNodeWithTag("ai_help_ask").assertTextContains("Update").performClick()
        assertEquals("oat milk instead, add a banana", asked!!.first)
        assertEquals(listOf("oats", "milk"), asked!!.second.map { it.name })

        ai = AiHelpState.Meal(
            com.nutrirecorder.app.ai.MealSuggestion(
                "Porridge", 1.0,
                listOf(
                    EstimatedItem("oats", 80.0, Nutrients(300.0, 10.0, 54.0, 5.0), ref = 1),
                    EstimatedItem("oat milk", 300.0, Nutrients(135.0, 3.0, 20.0, 4.5), ref = 2),
                    EstimatedItem("banana", 100.0, Nutrients(89.0, 1.1, 23.0, 0.3)),
                ),
                "",
                servingsGiven = false,
            ),
            "Test AI · model",
            base = listOf(oats, milk),
        )
        rule.waitForIdle()
        assertEquals(listOf("oats", "oat milk", "banana"), items.map { it.name })
        assertEquals(oats, items[0]) // unchanged: kept as it was, with its food link and amount
        assertEquals(300.0, items[1].grams!!, 0.0)
        assertEquals(135.0, items[1].nutrients.kcal, 0.0)
        assertEquals(2, items[2].position)
        rule.onNodeWithTag("meal_makes").assertTextContains("2") // the AI didn't give servings
        rule.onNodeWithTag("ai_help_note").assertTextContains("Updated by Test AI", substring = true)
    }

    // ---- Targets: calendar, weekday plan, one day ----

    @Test fun calendarColoursDaysByTarget() {
        val month = java.time.YearMonth.of(2026, 11)
        val target = TargetEntity(LocalDate.of(2026, 11, 1).toEpochDay(), 2000.0, 120.0, 220.0, 70.0)
        fun t(d: Int, kcal: Double, protein: Double = 50.0) = DayTotal(month.atDay(d).toEpochDay(), kcal, protein, 200.0, 60.0, null, 3)
        val totals = listOf(t(2, 2050.0, 130.0), t(3, 1500.0), t(4, 2600.0))
        var opened: LocalDate? = null
        rule.setContent {
            NutriRecorderTheme { ComplianceCalendar(month, totals, listOf(target), emptyMap(), LocalDate.of(2026, 11, 27), {}, { opened = it }) }
        }
        rule.onNodeWithTag("cal_day_2_ON_TARGET").assertIsDisplayed()
        rule.onNodeWithTag("cal_day_3_UNDER").assertIsDisplayed()
        rule.onNodeWithTag("cal_day_4_OVER").assertIsDisplayed()
        rule.onNodeWithTag("cal_day_5_NOT_LOGGED").assertIsDisplayed()
        rule.onNodeWithText("1 of 3 logged days on target (±10 % kcal)").assertIsDisplayed()
        rule.onNodeWithTag("cal_day_3_UNDER").performClick()
        assertEquals(LocalDate.of(2026, 11, 3), opened)
    }

    @Test fun calendarStartsTheWeekOnTheChosenDay() {
        // 1 November 2026 is a Sunday, 2 November a Monday.
        val month = java.time.YearMonth.of(2026, 11)
        var first by mutableStateOf(java.time.DayOfWeek.MONDAY)
        rule.setContent {
            NutriRecorderTheme { ComplianceCalendar(month, emptyList(), emptyList(), emptyMap(), LocalDate.of(2026, 11, 27), {}, {}, first) }
        }
        fun left(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.left
        fun head(i: Int) = rule.onNodeWithTag("cal_head_$i").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString()
        // Monday first: Sunday the 1st sits in the last column, Monday the 2nd starts the next row.
        assertEquals(java.time.DayOfWeek.MONDAY.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.getDefault()), head(0))
        assertTrue(left("cal_day_1_NOT_LOGGED") > left("cal_day_2_NOT_LOGGED"))
        assertEquals(left("cal_day_2_NOT_LOGGED"), left("cal_day_9_NOT_LOGGED"), 0.5f)

        first = java.time.DayOfWeek.SUNDAY
        rule.waitForIdle()
        assertEquals(java.time.DayOfWeek.SUNDAY.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.getDefault()), head(0))
        assertTrue(left("cal_day_1_NOT_LOGGED") < left("cal_day_2_NOT_LOGGED"))
        assertEquals(left("cal_day_1_NOT_LOGGED"), left("cal_day_8_NOT_LOGGED"), 0.5f)
    }

    @Test fun weekdayPlanDialogEditsADayAndUsesAiPlan() {
        val base = TargetEntity(0, 2400.0, 160.0, 270.0, 75.0)
        var ai by mutableStateOf<AiWeekdayUi>(AiWeekdayUi.Idle)
        var saved: WeekdayPlan? = null
        var asked: String? = null
        rule.setContent {
            NutriRecorderTheme { WeekdayPlanDialog(base, WeekdayPlan(), ai, onAskAi = { asked = it }, onSave = { saved = it }, onDismiss = {}) }
        }
        rule.onNodeWithTag("weekday_SUNDAY").performClick()
        rule.onNodeWithTag("adj_kcal").performTextInput("600")
        rule.onNodeWithTag("adj_carbs").performTextInput("130")
        rule.onNodeWithTag("adj_save").performClick()
        rule.onNodeWithTag("weekday_week_total").assertTextEquals("Week: +600 kcal compared with the same every day")
        rule.onNodeWithTag("weekday_save").performClick()
        assertEquals(600.0, saved!![java.time.DayOfWeek.SUNDAY].kcal, 0.0)
        assertEquals(130.0, saved!![java.time.DayOfWeek.SUNDAY].carbs, 0.0)

        rule.onNodeWithTag("weekday_ai_request").performTextInput("Monday rest")
        rule.onNodeWithTag("weekday_ai_ask").performClick()
        assertEquals("Monday rest", asked)
        ai = AiWeekdayUi.Result(com.nutrirecorder.app.ai.WeekdaySuggestion(WeekdayPlan().with(java.time.DayOfWeek.MONDAY, com.nutrirecorder.app.data.DayAdjust(kcal = -300.0)), "Less on rest days."), "Test AI")
        rule.onNodeWithTag("weekday_ai_use").performClick()
        rule.onNodeWithTag("weekday_save").performClick()
        assertTrue(saved!![java.time.DayOfWeek.SUNDAY].isZero)
        assertEquals(-300.0, saved!![java.time.DayOfWeek.MONDAY].kcal, 0.0)
    }

    @Test fun dayTargetDialogAppliesAiAdjustment() {
        val base = TargetEntity(0, 2400.0, 160.0, 270.0, 75.0)
        val resolved = listOf(base).resolve(day)!!
        var ai by mutableStateOf<DayAiUi>(DayAiUi.Idle)
        var note: String? = null
        var set: List<Any?>? = null
        rule.setContent {
            NutriRecorderTheme {
                DayTargetDialog(day, resolved, ai, onAskAi = { note = it }, onSet = { k, p, c, f, fib, src, n, _ -> set = listOf(k, p, c, f, fib, src, n) }, onBackToPlan = {}, onDismiss = {})
            }
        }
        rule.onNodeWithTag("day_ai_note").performTextInput("ran 25 km")
        rule.onNodeWithTag("day_ai_ask").performClick()
        assertEquals("ran 25 km", note)
        ai = DayAiUi.Result(DailySuggestion(2700.0, 165.0, 340.0, 75.0, null, "Refuel after the long run.", capped = false), "Test AI")
        rule.onNodeWithTag("day_ai_values").assertTextEquals("2700 kcal · P 165 · C 340 · F 75 g")
        rule.onNodeWithTag("day_ai_apply").performClick()
        assertEquals(listOf(2700.0, 165.0, 340.0, 75.0, null, TargetSource.AI, "Refuel after the long run."), set)
    }

    @Test fun settingsHubOpensSections() {
        val opened = mutableListOf<SettingsPage>()
        rule.setContent { NutriRecorderTheme { SettingsHub(mapOf(SettingsPage.PROVIDERS to "Claude"), onOpen = { opened += it }) } }
        rule.onNodeWithText("Claude").assertIsDisplayed()
        rule.onNodeWithTag("settings_BACKUP").performClick()
        rule.onNodeWithTag("settings_PROVIDERS").performClick()
        assertEquals(listOf(SettingsPage.BACKUP, SettingsPage.PROVIDERS), opened)
    }
}
