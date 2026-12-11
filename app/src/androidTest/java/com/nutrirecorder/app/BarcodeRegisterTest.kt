package com.nutrirecorder.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.food.OpenFoodFactsClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Registering barcodes: a scan nobody knows can be linked to a saved food or start a new one, and the food
 * editor adds, changes or moves a food's barcode. Open Food Facts is faked to know no product; in-memory database.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class BarcodeRegisterTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<NutriApp>()
    private lateinit var db: NutriDatabase
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        // Every product lookup answers 404, so each scanned code is unknown online.
        val notFound = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                .body("{}".toResponseBody()).build()
        }.build()
        app.useOpenFoodFactsForTests(OpenFoodFactsClient(notFound))
    }

    @After fun tearDown() {
        scenario?.close()
        app.useOpenFoodFactsForTests(null)
        db.close()
    }

    private fun launch() { scenario = ActivityScenario.launch(MainActivity::class.java) }

    private fun saveFood(f: FoodEntity): Long = runBlocking { app.repository.saveFood(f) }

    private fun foodByBarcode(code: String) = runBlocking { app.repository.foodByBarcode(code) }

    private val oatBar = FoodEntity(name = "Oat bar", per100g = false, servingLabel = "bar", servingGrams = 50.0, nutrients = Nutrients(200.0, 6.0, 30.0, 7.0))

    /** Foods tab → Search → Scan → Type the number → [code] → Look up. */
    private fun typeBarcodeInSearch(code: String) {
        rule.onNodeWithTag("tab_FOODS").performClick()
        rule.onNodeWithText("Search").performClick()
        rule.onNodeWithTag("scan_barcode").performClick()
        rule.onNodeWithTag("scan_type").performClick()
        rule.onNodeWithTag("barcode_number").performTextInput(code)
        rule.onNodeWithTag("barcode_lookup").performClick()
    }

    @Test fun unknownBarcodeCanBeLinkedToASavedFood() {
        val id = saveFood(oatBar)
        saveFood(FoodEntity(name = "Rice cake", nutrients = Nutrients(380.0, 8.0, 80.0, 3.0)))
        launch()
        typeBarcodeInSearch("0012345678905")

        rule.waitUntilAtLeastOneExists(hasTestTag("barcode_not_found"), 10_000)
        rule.onNodeWithTag("not_found_link").performClick()
        rule.onNodeWithTag("link_filter").performTextInput("oat")
        rule.onNodeWithText("Rice cake").assertDoesNotExist()
        rule.onNodeWithTag("food_${id}_null").performClick()

        // Linked: the food's details open and say so, and the barcode now finds it.
        rule.waitUntilAtLeastOneExists(hasTestTag("food_detail"), 5_000)
        rule.onNodeWithText("· Barcode 0012345678905", substring = true).assertExists() // the detail line, not the snackbar
        rule.waitUntil(5_000) { foodByBarcode("0012345678905")?.id == id }
        rule.onNodeWithTag("detail_close").performClick()

        // Scanning it again goes straight to the food.
        rule.onNodeWithTag("scan_barcode").performClick()
        rule.onNodeWithTag("scan_type").performClick()
        rule.onNodeWithTag("barcode_number").performTextInput("0012345678905")
        rule.onNodeWithTag("barcode_lookup").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("portion_confirm"), 5_000)
        rule.onNodeWithText("Oat bar").assertExists()
    }

    @Test fun linkingAFoodThatHasAnotherBarcodeAsksFirst() {
        val id = saveFood(oatBar.copy(barcode = "111111"))
        launch()
        typeBarcodeInSearch("222222")

        rule.waitUntilAtLeastOneExists(hasTestTag("barcode_not_found"), 10_000)
        rule.onNodeWithTag("not_found_link").performClick()
        rule.onNodeWithTag("food_${id}_null").performClick()
        rule.onNodeWithText("Replace its barcode?").assertExists()
        rule.onNodeWithTag("confirm_replace_barcode").performClick()

        rule.waitUntil(5_000) { foodByBarcode("222222")?.id == id }
        assertNull(foodByBarcode("111111"))
    }

    @Test fun unknownBarcodeStartsANewFoodThatScanningFinds() {
        launch()
        typeBarcodeInSearch("4006381333931")

        rule.waitUntilAtLeastOneExists(hasTestTag("barcode_not_found"), 10_000)
        rule.onNodeWithTag("not_found_type").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("food_name"), 5_000)
        rule.onNodeWithTag("barcode_value").performScrollTo().assertTextContains("4006381333931")
        rule.onNodeWithTag("food_name").performScrollTo().performTextInput("Mystery bar")
        rule.onNodeWithTag("food_kcal").performScrollTo().performTextInput("250")
        rule.onNodeWithTag("food_save").performScrollTo().performClick()

        rule.waitUntil(5_000) { foodByBarcode("4006381333931")?.name == "Mystery bar" }
    }

    @Test fun editorAddsAndMovesABarcode() {
        val holder = saveFood(oatBar.copy(barcode = "5000112637922"))
        val target = saveFood(FoodEntity(name = "Granola", nutrients = Nutrients(450.0, 10.0, 60.0, 18.0)))
        launch()
        rule.onNodeWithTag("tab_FOODS").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("food_${target}_null"), 5_000)
        rule.onNodeWithTag("food_${target}_null").performTouchInput { longClick() }
        rule.onNodeWithTag("menu_edit").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("barcode_row"), 5_000)
        rule.onNodeWithTag("barcode_value").performScrollTo().assertTextContains("None", substring = true)

        // Typed in the editor: the code belongs to the oat bar, so saving moves it.
        rule.onNodeWithTag("scan_barcode").performScrollTo().performClick()
        rule.onNodeWithTag("scan_type").performClick()
        rule.onNodeWithTag("barcode_number").performTextInput("5000112637922")
        rule.onNodeWithTag("barcode_lookup").performClick()
        rule.onNodeWithTag("barcode_value").assertTextContains("5000112637922")
        rule.waitUntilAtLeastOneExists(hasTestTag("barcode_moves"), 5_000)
        rule.onNode(hasTestTag("barcode_moves") and hasText("Oat bar", substring = true)).assertExists()
        rule.onNodeWithTag("food_save").performScrollTo().performClick()

        rule.waitUntil(5_000) { foodByBarcode("5000112637922")?.id == target }
        assertNull(runBlocking { app.repository.food(holder) }!!.barcode)

        // Remove takes it off again.
        rule.waitUntilAtLeastOneExists(hasTestTag("food_${target}_null"), 5_000)
        rule.onNodeWithTag("food_${target}_null").performTouchInput { longClick() }
        rule.onNodeWithTag("menu_edit").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("barcode_remove"), 5_000)
        rule.onNodeWithTag("barcode_remove").performScrollTo().performClick()
        rule.onNodeWithTag("food_save").performScrollTo().performClick()
        rule.waitUntil(5_000) { foodByBarcode("5000112637922") == null }
        assertEquals("Granola", runBlocking { app.repository.food(target) }!!.name)
    }
}
