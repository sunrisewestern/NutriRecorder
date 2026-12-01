package com.nutrirecorder.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nutrirecorder.app.ai.LlmException
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.ui.FoodEditorContent
import com.nutrirecorder.app.ui.MealEditorContent
import com.nutrirecorder.app.ui.Photos
import com.nutrirecorder.app.ui.SearchState
import com.nutrirecorder.app.ui.theme.NutriRecorderTheme
import com.nutrirecorder.app.update.ReleaseInfo
import com.nutrirecorder.app.update.UpdateSettingsContent
import com.nutrirecorder.app.update.UpdateStatus
import com.nutrirecorder.app.update.UpdateUiState
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** "AI picture" in the food and meal editors and the App updates card. Fake data only: no network or AI. */
@RunWith(AndroidJUnit4::class)
class AiPictureAndUpdatesTest {
    @get:Rule val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val made = mutableListOf<File>()
    @After fun cleanUp() { made.forEach { it.delete() } }

    /** Stands in for the AI: a small JPEG in the thumbnails folder, like [com.nutrirecorder.app.ui.FoodsViewModel.drawPicture]. */
    private fun fakeDrawn(name: String): String {
        val f = File(Photos.thumbDir(context), "test_drawn_$name.jpg")
        val bmp = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(200, 120, 40)) }
        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        made += f
        return f.absolutePath
    }

    @Test fun foodEditorDrawsAPictureFromTheName() {
        val prompts = mutableListOf<String>()
        val answer = CompletableDeferred<String>()
        var saved: FoodEntity? = null
        rule.setContent {
            NutriRecorderTheme {
                FoodEditorContent(
                    initial = FoodEntity(name = "", source = FoodSource.CUSTOM, nutrients = Nutrients()),
                    isNew = true, onClose = {}, onSave = { saved = it }, onDelete = {},
                    drawPicture = { prompt -> prompts += prompt; answer.await() },
                )
            }
        }
        // Nothing to draw before the food has a name.
        rule.onNodeWithTag("food_thumb_ai").assertIsNotEnabled()
        rule.onNodeWithTag("food_name").performTextInput("Pad thai")
        rule.onNodeWithTag("food_brand").performTextInput("Thai Kitchen")
        rule.onNodeWithTag("food_thumb_ai").assertIsEnabled().performClick()
        rule.onNodeWithText("Drawing a picture…").assertExists()
        rule.onNodeWithTag("food_thumb_take").assertIsNotEnabled()
        answer.complete(fakeDrawn("pad_thai"))
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("food_thumb"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, prompts.size)
        assertTrue(prompts[0], prompts[0].contains("Pad thai (Thai Kitchen)"))
        rule.onNodeWithTag("food_kcal").performTextInput("350")
        rule.onNodeWithTag("food_save").performScrollTo().performClick()
        assertEquals(made.single().absolutePath, saved!!.photoPath)
    }

    @Test fun aiPictureErrorIsShownAndThePictureKept() {
        val pic = fakeDrawn("kept")
        var saved: FoodEntity? = null
        rule.setContent {
            NutriRecorderTheme {
                FoodEditorContent(
                    initial = FoodEntity(id = 3, name = "Oats", nutrients = Nutrients(380.0, 13.0, 60.0, 7.0), photoPath = pic),
                    isNew = false, onClose = {}, onSave = { saved = it }, onDelete = {},
                    drawPicture = { throw LlmException("Claude can't draw pictures.") },
                )
            }
        }
        rule.onNodeWithTag("food_thumb_ai").performClick()
        rule.onNodeWithTag("food_thumb_error", useUnmergedTree = true).assertTextContains("Claude can't draw pictures.")
        rule.onNodeWithTag("food_thumb_take").assertIsEnabled()
        rule.onNodeWithTag("food_save").performScrollTo().performClick()
        assertEquals(pic, saved!!.photoPath)
    }

    @Test fun mealPictureIsDrawnFromNameAndIngredients() {
        val prompts = mutableListOf<String>()
        var saved: MealEntity? = null
        rule.setContent {
            NutriRecorderTheme {
                val list = remember {
                    mutableStateListOf(
                        MealItemEntity(mealId = 0, position = 0, name = "Rice", amountLabel = "150 g", grams = 150.0, nutrients = Nutrients(195.0, 4.0, 42.0, 0.4)),
                        MealItemEntity(mealId = 0, position = 1, name = "Salmon", amountLabel = "120 g", grams = 120.0, nutrients = Nutrients(250.0, 25.0, 0.0, 16.0)),
                    )
                }
                MealEditorContent(
                    MealWithItems(MealEntity(id = 4, name = "Salmon bowl"), emptyList()), list, SearchState(), emptyList(), {}, {}, {},
                    onSave = { m, _ -> saved = m }, onDelete = {},
                    drawPicture = { prompt -> prompts += prompt; fakeDrawn("bowl") },
                )
            }
        }
        rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("meal_thumb_row"))
        rule.onNodeWithTag("meal_thumb_ai").performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("meal_thumb"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(prompts.single(), prompts.single().contains("Salmon bowl") && prompts.single().contains("Made with: Rice, Salmon."))
        rule.onNodeWithTag("meal_editor_list").performScrollToNode(hasTestTag("meal_save"))
        rule.onNodeWithTag("meal_save").performClick()
        assertEquals(made.single().absolutePath, saved!!.photoPath)
    }

    private val release = ReleaseInfo("0.6.0", "v0.6.0", "- AI pictures", "https://github.com/x/y/releases/tag/v0.6.0", "NutriRecorder-0.6.0.apk", "https://e/apk", 9_000_000, null)

    @Test fun updatesCardShowsStatusAndActions() {
        var state by androidx.compose.runtime.mutableStateOf(UpdateUiState(autoCheck = false))
        var checks = 0
        var shown = 0
        var auto: Boolean? = null
        rule.setContent {
            NutriRecorderTheme {
                UpdateSettingsContent(state, "0.5.0-dev", devBuild = true, onCheck = { checks++ }, onShow = { shown++ }, onAutoCheck = { auto = it })
            }
        }
        rule.onNodeWithTag("updates_dev_note").assertExists()
        rule.onNodeWithTag("updates_check").performClick()
        assertEquals(1, checks)
        rule.onNodeWithTag("updates_auto").performClick()
        assertEquals(true, auto)

        state = state.copy(status = UpdateStatus.UpToDate("0.5.0"))
        rule.onNodeWithTag("updates_status").assertTextContains("You're up to date (latest v0.5.0).")

        state = state.copy(status = UpdateStatus.Available(release))
        rule.onNodeWithTag("updates_status").assertTextContains("v0.6.0 is available.")
        rule.onNodeWithTag("updates_view").performClick()
        assertEquals(1, shown)

        state = state.copy(status = UpdateStatus.Failed("GitHub rate limit reached – try again later."))
        rule.onNodeWithTag("updates_status").assertTextContains("GitHub rate limit reached – try again later.")
        rule.onNodeWithTag("updates_check").assertIsEnabled()
    }

    @Test fun releaseBuildHasNoDevNote() {
        rule.setContent {
            NutriRecorderTheme { UpdateSettingsContent(UpdateUiState(), "0.5.0", devBuild = false, onCheck = {}, onShow = {}, onAutoCheck = {}) }
        }
        rule.onNodeWithTag("updates_dev_note").assertDoesNotExist()
        rule.onNodeWithTag("updates_card").assertExists()
    }
}
