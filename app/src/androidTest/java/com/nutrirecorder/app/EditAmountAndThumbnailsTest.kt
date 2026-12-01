package com.nutrirecorder.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nutrirecorder.app.ai.EstimatedItem
import com.nutrirecorder.app.ai.FoodSuggestion
import com.nutrirecorder.app.data.EntrySource
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.LibraryThumbs
import com.nutrirecorder.app.data.LogEntryEntity
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.ui.AiHelpState
import com.nutrirecorder.app.ui.EntryEditDialog
import com.nutrirecorder.app.ui.FoodEditorContent
import com.nutrirecorder.app.ui.FoodRow
import com.nutrirecorder.app.ui.LocalLibraryThumbs
import com.nutrirecorder.app.ui.MealEditorContent
import com.nutrirecorder.app.ui.MealRow
import com.nutrirecorder.app.ui.PhotoAttachments
import com.nutrirecorder.app.ui.PhotoReviewContent
import com.nutrirecorder.app.ui.Photos
import com.nutrirecorder.app.ui.SearchState
import com.nutrirecorder.app.ui.TodayContent
import com.nutrirecorder.app.ui.TodayState
import com.nutrirecorder.app.ui.theme.NutriRecorderTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/** Changing the amount of logged food, the Photo (AI) adjust box, and food / meal thumbnails. Fake data only. */
@RunWith(AndroidJUnit4::class)
class EditAmountAndThumbnailsTest {
    @get:Rule val rule = createComposeRule()

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val day = LocalDate.of(2026, 11, 26)
    private val made = mutableListOf<File>()

    @After fun cleanUp() { made.forEach { it.delete() } }

    private fun testPhoto(name: String): String {
        val f = File(ctx.cacheDir, "thumbs_test_$name.jpg")
        val bmp = android.graphics.Bitmap.createBitmap(64, 48, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(90, 160, 60)) }
        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        made += f
        return f.absolutePath
    }

    private fun entry(label: String, grams: Double?, n: Nutrients, source: EntrySource = EntrySource.FOOD, refId: Long? = 7) = LogEntryEntity(
        id = 1, epochDay = day.toEpochDay(), slot = MealSlot.LUNCH, loggedAt = 1, zoneOffsetSec = 0, name = "Bread",
        amountLabel = label, grams = grams, nutrients = n, source = source, refId = refId,
    )

    @Test fun entryAmountChangeScalesEverything() {
        var saved: LogEntryEntity? = null
        val e = entry("1 × slice (30 g)", 30.0, Nutrients(80.0, 3.0, 15.0, 1.0, fiber = 1.2, sugar = 2.0, sodiumMg = 150.0))
        rule.setContent { NutriRecorderTheme { EntryEditDialog(e, onDismiss = {}, onSave = { saved = it }, onDelete = {}) } }
        rule.onNodeWithTag("edit_amount").assertTextContains("1")
        // Typed like a keyboard: cleared, then the new amount.
        rule.onNodeWithTag("edit_amount").performTextClearance()
        rule.onNodeWithTag("edit_amount").performTextInput("2")
        rule.onNodeWithTag("edit_kcal").assertTextContains("160")
        rule.onNodeWithTag("edit_protein").assertTextContains("6")
        // The same amount in grams.
        rule.onNodeWithTag("edit_amount_unit_GRAMS").performClick()
        rule.onNodeWithTag("edit_amount").assertTextContains("60")
        rule.onNodeWithTag("edit_amount").performTextReplacement("90")
        rule.onNodeWithTag("edit_kcal").assertTextContains("240")
        rule.onNodeWithTag("edit_save").performClick()
        val s = saved!!
        assertEquals(240.0, s.nutrients.kcal, 0.01)
        assertEquals(9.0, s.nutrients.protein, 0.01)
        assertEquals(6.0, s.nutrients.sugar!!, 0.01)
        assertEquals(450.0, s.nutrients.sodiumMg!!, 0.01)
        assertEquals(90.0, s.grams!!, 0.01)
        assertEquals("3 × slice (90 g)", s.amountLabel)
    }

    @Test fun handEditedValueFollowsTheAmountAndScaleChips() {
        var saved: LogEntryEntity? = null
        val e = entry("150 g", 150.0, Nutrients(300.0, 10.0, 50.0, 5.0))
        rule.setContent { NutriRecorderTheme { EntryEditDialog(e, onDismiss = {}, onSave = { saved = it }, onDelete = {}) } }
        rule.onNodeWithTag("edit_kcal").performTextReplacement("330") // corrected by hand
        rule.onNodeWithTag("edit_amount").performTextReplacement("300")
        rule.onNodeWithTag("edit_kcal").assertTextContains("660")
        rule.onNodeWithTag("edit_scale_0.5").performClick()
        rule.onNodeWithTag("edit_amount").assertTextContains("150")
        rule.onNodeWithTag("edit_kcal").assertTextContains("330")
        rule.onNodeWithTag("edit_save").performClick()
        assertEquals(330.0, saved!!.nutrients.kcal, 0.01)
        assertEquals("150 g", saved!!.amountLabel)
    }

    @Test fun mealServingsEntryScalesByServings() {
        var saved: LogEntryEntity? = null
        val e = entry("1 serving", null, Nutrients(500.0, 30.0, 50.0, 20.0), EntrySource.MEAL, 3)
        rule.setContent { NutriRecorderTheme { EntryEditDialog(e, onDismiss = {}, onSave = { saved = it }, onDelete = {}) } }
        rule.onNodeWithTag("edit_amount").performTextReplacement("1.5")
        rule.onNodeWithTag("edit_kcal").assertTextContains("750")
        rule.onNodeWithTag("edit_save").performClick()
        assertEquals("1.5 servings", saved!!.amountLabel)
        assertEquals(750.0, saved!!.nutrients.kcal, 0.01)
    }

    @Test fun ingredientAmountChangeScalesItsValues() {
        var items: List<MealItemEntity>? = null
        rule.setContent {
            NutriRecorderTheme {
                val list = remember {
                    mutableStateListOf(MealItemEntity(mealId = 0, position = 0, name = "Rice", amountLabel = "150 g", grams = 150.0, nutrients = Nutrients(195.0, 4.0, 42.0, 0.4)))
                }
                MealEditorContent(null, list, SearchState(), emptyList(), {}, {}, {}, onSave = { _, i -> items = i }, onDelete = {})
            }
        }
        rule.onNodeWithTag("meal_name").performTextInput("Rice bowl")
        rule.onNodeWithTag("meal_item_0").performClick()
        rule.onNodeWithTag("item_amount").performTextReplacement("300")
        rule.onNodeWithTag("item_kcal").assertTextContains("390")
        rule.onNodeWithTag("item_save").performClick()
        rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("meal_save"))
        rule.onNodeWithTag("meal_save").performClick()
        val rice = items!!.single()
        assertEquals(390.0, rice.nutrients.kcal, 0.01)
        assertEquals(300.0, rice.grams!!, 0.01)
        assertEquals("300 g", rice.amountLabel)
    }

    @Test fun photoEstimateTakesAdjustInstructions() {
        val asked = mutableListOf<String>()
        rule.setContent {
            val items = listOf(EstimatedItem("rice", 150.0, Nutrients(195.0, 4.0, 42.0, 0.4)))
            NutriRecorderTheme { PhotoReviewContent(items, "", "Test AI", MealSlot.LUNCH, {}, {}, {}, {}, onAdjust = { asked += it }) }
        }
        rule.onNodeWithTag("photo_adjust").assertIsNotEnabled()
        rule.onNodeWithTag("photo_adjust_text").performTextInput("the rice was about 200 g")
        rule.onNodeWithTag("photo_adjust").performClick()
        assertEquals(listOf("the rice was about 200 g"), asked)
        rule.onNodeWithTag("photo_adjust").assertIsNotEnabled() // cleared for the next change
    }

    @Test fun foodsMealsAndDiaryEntriesShowThumbnails() {
        val pic = testPhoto("row")
        val food = FoodEntity(id = 7, name = "Sourdough", nutrients = Nutrients(250.0, 9.0, 48.0, 1.5), photoPath = pic)
        val meal = MealWithItems(MealEntity(id = 3, name = "Toast", photoPath = pic), emptyList())
        rule.setContent {
            NutriRecorderTheme {
                androidx.compose.foundation.layout.Column {
                    FoodRow(food, onClick = {})
                    MealRow(meal, onClick = {})
                    CompositionLocalProvider(LocalLibraryThumbs provides LibraryThumbs(foods = mapOf(7L to pic))) {
                        TodayContent(
                            TodayState(day, day, listOf(entry("1 × slice (30 g)", 30.0, Nutrients(75.0, 3.0, 14.0, 0.5))), null, null),
                            {}, {}, {}, {}, {}, {},
                        )
                    }
                }
            }
        }
        rule.onNodeWithTag("food_thumb_7", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("meal_thumb_3", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("entry_thumb_1", useUnmergedTree = true).assertExists()
    }

    @Test fun foodEditorKeepsRemovesAndTakesAPictureFromAi() {
        val pic = testPhoto("existing")
        var saved: FoodEntity? = null
        rule.setContent {
            NutriRecorderTheme {
                FoodEditorContent(
                    initial = FoodEntity(id = 7, name = "Sourdough", nutrients = Nutrients(250.0, 9.0, 48.0, 1.5), photoPath = pic),
                    isNew = false, onClose = {}, onSave = { saved = it }, onDelete = {},
                )
            }
        }
        rule.onNodeWithTag("food_thumb", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("food_thumb_remove").performClick()
        rule.onNodeWithTag("food_thumb", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag("food_save").performScrollTo().performClick()
        assertNull(saved!!.photoPath)
    }

    @Test fun aiPhotoBecomesTheNewFoodsPicture() {
        val photo = testPhoto("ai_food")
        var ai by mutableStateOf<AiHelpState>(AiHelpState.Idle)
        var done = 0
        var saved: FoodEntity? = null
        rule.setContent {
            NutriRecorderTheme {
                FoodEditorContent(
                    initial = FoodEntity(name = "", source = FoodSource.CUSTOM, nutrients = Nutrients()),
                    isNew = true, onClose = {}, onSave = { saved = it }, onDelete = {},
                    aiHelp = ai, onAskAi = { _, _, _ -> }, onAiDone = { done++; ai = AiHelpState.Idle },
                    aiPhotos = PhotoAttachments(listOf(photo)),
                )
            }
        }
        ai = AiHelpState.Food(FoodSuggestion("Banana", "", false, "1 medium", 118.0, Nutrients(105.0, 1.3, 27.0, 0.4), ""), "Test AI")
        rule.waitUntil(10_000) { done == 1 }
        rule.onNodeWithTag("food_thumb", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("food_save").performScrollTo().performClick()
        val thumb = saved!!.photoPath
        assertNotNull(thumb)
        val f = File(thumb!!)
        made += f
        assertTrue(f.isFile && f.parentFile == Photos.thumbDir(ctx))
    }

    @Test fun tappingAPictureShowsItLarge() {
        val pic = testPhoto("viewer")
        rule.setContent {
            NutriRecorderTheme {
                FoodEditorContent(
                    initial = FoodEntity(id = 7, name = "Sourdough", nutrients = Nutrients(250.0, 9.0, 48.0, 1.5), photoPath = pic),
                    isNew = false, onClose = {}, onSave = {}, onDelete = {},
                )
            }
        }
        rule.onNodeWithTag("photo_viewer").assertDoesNotExist()
        rule.onNodeWithTag("food_thumb_box").performClick()
        rule.onNodeWithTag("photo_viewer_image").assertIsDisplayed()
        rule.onNodeWithTag("photo_viewer_close").performClick()
        rule.onNodeWithTag("photo_viewer").assertDoesNotExist()
        // A tap on the picture closes it too.
        rule.onNodeWithTag("food_thumb_box").performClick()
        rule.onNodeWithTag("photo_viewer_image").performClick()
        rule.onNodeWithTag("photo_viewer").assertDoesNotExist()
        // Still a picture after viewing it (nothing was retaken or removed).
        rule.onNodeWithTag("food_thumb", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun tappingAnEntrysPhotoShowsItLarge() {
        val pic = testPhoto("entry_viewer")
        rule.setContent {
            NutriRecorderTheme {
                CompositionLocalProvider(LocalLibraryThumbs provides LibraryThumbs(foods = mapOf(7L to pic))) {
                    EntryEditDialog(entry("1 × slice (30 g)", 30.0, Nutrients(75.0, 3.0, 14.0, 0.5)), onDismiss = {}, onSave = {}, onDelete = {})
                }
            }
        }
        rule.onNodeWithTag("edit_photo").performClick()
        rule.onNodeWithTag("photo_viewer_image").assertIsDisplayed()
        rule.onNodeWithTag("photo_viewer_close").performClick()
        rule.onNodeWithTag("photo_viewer").assertDoesNotExist()
        rule.onNodeWithTag("edit_name").assertIsDisplayed()
    }
}
