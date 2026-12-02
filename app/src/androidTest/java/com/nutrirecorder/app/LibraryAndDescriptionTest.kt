package com.nutrirecorder.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.ai.AiProviderEntity
import com.nutrirecorder.app.ai.Protocol
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.ui.FoodsViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.time.LocalDate
import java.util.Collections
import kotlin.concurrent.thread

/**
 * My foods / My meals (tap for details and add to a meal, long press for edit and delete, sorting) and AI
 * estimates from a description alone. In-memory database; the AI is a fake server on this device.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LibraryAndDescriptionTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<NutriApp>()
    private lateinit var db: NutriDatabase
    private var scenario: ActivityScenario<MainActivity>? = null
    private val prefs get() = app.getSharedPreferences(FoodsViewModel.LIBRARY_PREFS, android.content.Context.MODE_PRIVATE)
    private var savedSort: String? = null

    @Before fun setUp() {
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        // Start from the default order; the app's own choice is put back afterwards.
        savedSort = prefs.getString(FoodsViewModel.KEY_SORT, null)
        prefs.edit().remove(FoodsViewModel.KEY_SORT).commit()
    }

    @After fun tearDown() {
        scenario?.close()
        db.close()
        prefs.edit().apply { if (savedSort == null) remove(FoodsViewModel.KEY_SORT) else putString(FoodsViewModel.KEY_SORT, savedSort) }.commit()
    }

    private fun launch() { scenario = ActivityScenario.launch(MainActivity::class.java) }

    private fun saveFood(f: FoodEntity): Long = runBlocking { app.repository.saveFood(f) }

    private fun todaysEntries() = runBlocking { app.repository.observeDay(LocalDate.now()).first() }

    private val oatBar = FoodEntity(
        name = "Oat bar", brand = "Trail Co", per100g = false, servingLabel = "bar", servingGrams = 50.0,
        nutrients = Nutrients(200.0, 6.0, 30.0, 7.0, fiber = 4.0, sugar = 12.0, sodiumMg = 90.0),
    )

    @Test fun tappingAFoodShowsItsDetailsAndAddsItToTheChosenMeal() {
        val id = saveFood(oatBar)
        launch()
        rule.onNodeWithTag("tab_FOODS").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("food_${id}_null"), 5_000)
        rule.onNodeWithTag("food_${id}_null").performClick()

        rule.onNodeWithTag("food_detail").assertExists()
        rule.onNodeWithText("Nutrition per bar (50 g)").assertExists()
        rule.onNodeWithText("90 mg").assertExists() // sodium: every known nutrient is listed
        rule.onNodeWithTag("portion_amount").performTextReplacement("2")
        rule.onNodeWithTag("detail_kcal").assertTextEquals("400 kcal")
        rule.onNodeWithTag("detail_add_LUNCH").performScrollTo().performClick()

        rule.waitUntil(5_000) { todaysEntries().isNotEmpty() }
        val e = todaysEntries().single()
        assertEquals("Oat bar (Trail Co)", e.name) // diary entries carry the brand
        assertEquals(MealSlot.LUNCH, e.slot)
        assertEquals(400.0, e.nutrients.kcal, 0.01)
        rule.onNodeWithTag("food_detail").assertDoesNotExist()
    }

    @Test fun longPressOnAFoodOffersEditAndDelete() {
        val id = saveFood(oatBar)
        val other = saveFood(FoodEntity(name = "Rice cake", nutrients = Nutrients(380.0, 8.0, 80.0, 3.0)))
        launch()
        rule.onNodeWithTag("tab_FOODS").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("food_${id}_null"), 5_000)

        // Edit opens the editor with the food.
        rule.onNodeWithTag("food_${id}_null").performTouchInput { longClick() }
        rule.onNodeWithTag("menu_add").assertExists()
        rule.onNodeWithTag("menu_edit").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("food_name"), 5_000)
        rule.onNodeWithTag("food_name").assertTextContains("Oat bar")
        rule.onNodeWithTag("food_save").performScrollTo().performClick()

        // "Add to meal" opens the same detail pop-up as a tap.
        rule.waitUntilAtLeastOneExists(hasTestTag("food_${other}_null"), 5_000)
        rule.onNodeWithTag("food_${other}_null").performTouchInput { longClick() }
        rule.onNodeWithTag("menu_add").performClick()
        rule.onNodeWithTag("food_detail").assertExists()
        rule.onNodeWithTag("detail_close").performClick()

        // Delete asks first.
        rule.onNodeWithTag("food_${id}_null").performTouchInput { longClick() }
        rule.onNodeWithTag("menu_delete").performClick()
        rule.onNodeWithTag("confirm_delete").performClick()
        rule.waitUntil(5_000) { runBlocking { app.repository.food(id) } == null }
        rule.onNodeWithTag("food_${id}_null").assertDoesNotExist()
        rule.onNodeWithTag("food_${other}_null").assertExists()
    }

    @Test fun mealsShowIngredientsAddServingsAndDeleteFromTheMenu() {
        val mealId = runBlocking {
            app.repository.saveMeal(
                MealEntity(name = "Porridge", servings = 2.0),
                listOf(
                    MealItemEntity(mealId = 0, position = 0, name = "Oats", amountLabel = "80 g", grams = 80.0, nutrients = Nutrients(300.0, 10.0, 54.0, 6.0)),
                    MealItemEntity(mealId = 0, position = 1, name = "Milk", amountLabel = "200 ml", nutrients = Nutrients(100.0, 7.0, 10.0, 4.0)),
                ),
            )
        }
        launch()
        rule.onNodeWithTag("tab_FOODS").performClick()
        rule.onNodeWithText("My meals").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("meal_$mealId"), 5_000)
        rule.onNodeWithTag("meal_$mealId").performClick()

        rule.onNodeWithTag("meal_detail").assertExists()
        rule.onNodeWithTag("detail_item_1").assertExists()
        rule.onNodeWithText("Ingredients (makes 2 servings)").assertExists()
        rule.onNodeWithTag("meal_servings").performTextReplacement("1.5")
        rule.onNodeWithTag("detail_kcal").assertTextEquals("300 kcal")
        rule.onNodeWithTag("detail_add_DINNER").performScrollTo().performClick()
        rule.waitUntil(5_000) { todaysEntries().isNotEmpty() }
        assertEquals(MealSlot.DINNER, todaysEntries().single().slot)
        assertEquals(300.0, todaysEntries().single().nutrients.kcal, 0.01)

        rule.onNodeWithTag("meal_$mealId").performTouchInput { longClick() }
        rule.onNodeWithTag("menu_delete").performClick()
        rule.onNodeWithTag("confirm_delete").performClick()
        rule.waitUntil(5_000) { runBlocking { app.repository.meal(mealId) } == null }
        rule.onNodeWithTag("meal_$mealId").assertDoesNotExist()
    }

    @Test fun sortByNameCreatedAndEditedTime() {
        val apple = saveFood(FoodEntity(name = "apple", nutrients = Nutrients(52.0), createdAt = 1_000))
        val banana = saveFood(FoodEntity(name = "Banana", nutrients = Nutrients(89.0), createdAt = 3_000))
        val cherry = saveFood(FoodEntity(name = "Cherry", nutrients = Nutrients(63.0), createdAt = 2_000))
        launch()
        rule.onNodeWithTag("tab_FOODS").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("food_${cherry}_null"), 5_000)

        fun assertOrder(vararg ids: Long) {
            rule.waitForIdle()
            val tops = ids.map { rule.onNodeWithTag("food_${it}_null").fetchSemanticsNode().boundsInRoot.top }
            assertEquals("order of ${ids.toList()}", tops.sorted(), tops)
        }
        fun pick(key: String) {
            rule.onNodeWithTag("sort_button").performClick()
            rule.onNodeWithTag("sort_$key").performClick()
        }

        pick("CREATED")
        assertOrder(banana, cherry, apple) // newest first
        pick("CREATED")
        assertOrder(apple, cherry, banana) // again: oldest first
        pick("NAME")
        assertOrder(apple, banana, cherry) // A–Z, ignoring case
        assertEquals("NAME:asc", prefs.getString(FoodsViewModel.KEY_SORT, null)) // kept for next time

        // Editing a food moves it to the top of "Date edited".
        pick("UPDATED")
        rule.onNodeWithTag("food_${apple}_null").performTouchInput { longClick() }
        rule.onNodeWithTag("menu_edit").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("food_name"), 5_000)
        rule.onNodeWithTag("food_kcal").performScrollTo().performTextReplacement("55")
        rule.onNodeWithTag("food_save").performScrollTo().performClick()
        rule.waitUntil(10_000) { runBlocking { app.repository.food(apple) }?.nutrients?.kcal == 55.0 }
        rule.waitUntilAtLeastOneExists(hasTestTag("food_list"), 10_000)
        assertOrder(apple, cherry, banana) // the others by when they were saved, newest first
    }

    @Test fun typedBarcodeFindsASavedFood() {
        val id = saveFood(oatBar.copy(sourceId = "3017620422003"))
        launch()
        rule.onNodeWithTag("tab_FOODS").performClick()
        rule.onNodeWithText("Search").performClick()
        rule.onNodeWithTag("scan_barcode").performClick()
        rule.onNodeWithTag("scan_camera").assertExists()
        rule.onNodeWithTag("scan_gallery").assertExists()
        rule.onNodeWithTag("scan_type").performClick()

        rule.onNodeWithTag("barcode_number").performTextInput("12345")
        rule.onNodeWithTag("barcode_lookup").assertIsNotEnabled() // too short
        rule.onNodeWithTag("barcode_number").performTextReplacement("3017 6204 22003")
        rule.onNodeWithTag("barcode_lookup").assertIsEnabled().performClick()

        // Found in My foods (no network needed): the portion dialog for it opens.
        rule.waitUntilAtLeastOneExists(hasTestTag("portion_confirm"), 5_000)
        rule.onNodeWithText("Oat bar").assertExists()
        rule.onNodeWithTag("portion_confirm").performClick()
        rule.waitUntil(5_000) { todaysEntries().isNotEmpty() }
        assertEquals(id, todaysEntries().single().refId)
    }

    @Test fun photoAiEstimatesFromADescriptionWithoutAPhoto() {
        val bodies = Collections.synchronizedList(mutableListOf<String>())
        val answer = JSONObject()
            .put("items", JSONArray().put(JSONObject().put("name", "Scrambled eggs").put("grams", 120).put("kcal", 200).put("protein_g", 13).put("carbs_g", 2).put("fat_g", 15)))
            .put("notes", "two large eggs")
            .toString()
        val server = ServerSocket(0)
        val worker = thread(isDaemon = true) {
            runCatching {
                while (!server.isClosed) server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    var length = 0
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
                    }
                    val body = CharArray(length).also { var n = 0; while (n < length) { val r = input.read(it, n, length - n); if (r < 0) break; n += r } }
                    bodies += String(body)
                    val chunk = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", answer))))
                    socket.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n" +
                            "data: $chunk\n\ndata: [DONE]\n\n").toByteArray(),
                    )
                }
            }
        }
        try {
            runBlocking {
                db.providerDao().upsert(AiProviderEntity(name = "Fake", protocol = Protocol.OPENAI, baseUrl = "http://127.0.0.1:${server.localPort}", encryptedKey = "", model = "fake-model"))
            }
            launch()
            rule.onNodeWithTag("fab_add").performClick()
            rule.onNodeWithTag("add_mode_PHOTO").performClick()
            rule.waitUntilAtLeastOneExists(hasTestTag("photo_provider"), 5_000)

            // No photo and no description yet: nothing to estimate.
            rule.onNodeWithTag("analyze").assertIsNotEnabled()
            rule.onNodeWithTag("photo_hint").performTextInput("two scrambled eggs")
            rule.onNodeWithTag("analyze").assertIsEnabled().assertTextEquals("Estimate from description").performClick()

            rule.waitUntilAtLeastOneExists(hasTestTag("estimate_item_0"), 10_000)
            rule.onNodeWithTag("estimate_total").assertTextEquals("Total 200 kcal")
            val sent = bodies.single()
            assertTrue(sent, "two scrambled eggs" in sent)
            assertFalse("no image is sent", "image_url" in sent)

            rule.onNodeWithTag("log_estimate").performScrollTo().performClick()
            rule.waitUntil(5_000) { todaysEntries().isNotEmpty() }
            val e = todaysEntries().single()
            assertEquals("Scrambled eggs", e.name)
            assertEquals(null, e.photoPath)
            rule.waitUntilAtLeastOneExists(hasText("Scrambled eggs"), 5_000)
            rule.onNodeWithTag("kcal_eaten").assertTextEquals("200")
        } finally {
            server.close()
            worker.join(2_000)
        }
    }
}
