package com.nutrirecorder.app

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.ai.AiProviderEntity
import com.nutrirecorder.app.ai.Protocol
import com.nutrirecorder.app.data.EntrySource
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.Nutrients
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.time.LocalDate
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Photo (AI) offers the person's own foods under each item the AI found: an exact name is picked
 * for them, a near one is offered, and picked items are logged as those foods.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PhotoMatchChipsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<NutriApp>()
    private lateinit var db: NutriDatabase
    private var scenario: ActivityScenario<MainActivity>? = null
    private var server: ServerSocket? = null
    private val aiPrefs get() = app.getSharedPreferences("ai_settings", Context.MODE_PRIVATE)
    private var savedAiPrefs: Map<String, *> = emptyMap<String, Any>()

    @Before fun setUp() {
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        // No general instructions from the device's own settings in these requests.
        savedAiPrefs = HashMap(aiPrefs.all)
        aiPrefs.edit().clear().commit()
    }

    @After fun tearDown() {
        scenario?.close()
        server?.close()
        db.close()
        aiPrefs.edit().apply {
            clear()
            savedAiPrefs.forEach { (k, v) ->
                when (v) {
                    is String -> putString(k, v)
                    is Boolean -> putBoolean(k, v)
                    is Long -> putLong(k, v)
                    is Int -> putInt(k, v)
                    is Float -> putFloat(k, v)
                }
            }
        }.commit()
    }

    private fun item(name: String, en: String, grams: Int, kcal: Int) =
        JSONObject().put("name", name).put("en", en).put("grams", grams).put("kcal", kcal).put("protein_g", 10).put("carbs_g", 20).put("fat_g", 5)

    /** An OpenAI-style server that answers every request with [answer] as one streamed chunk. */
    private fun fakeAi(answer: String): Int {
        val socket = ServerSocket(0).also { server = it }
        thread(isDaemon = true) {
            runCatching {
                while (!socket.isClosed) socket.accept().use { client ->
                    val input = client.getInputStream()
                    fun line(): String? {
                        val out = java.io.ByteArrayOutputStream()
                        while (true) {
                            val b = input.read()
                            if (b < 0) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
                            if (b == '\n'.code) return out.toString(Charsets.UTF_8.name()).trimEnd('\r')
                            out.write(b)
                        }
                    }
                    var length = 0
                    while (true) {
                        val header = line() ?: break
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
                    }
                    ByteArray(length).also { var n = 0; while (n < length) { val r = input.read(it, n, length - n); if (r < 0) break; n += r } }
                    val chunk = JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", answer))))
                    client.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n" +
                            "data: $chunk\n\ndata: [DONE]\n\n").toByteArray(),
                    )
                }
            }
        }
        return socket.localPort
    }

    @Test fun ownFoodsArePickedOrOfferedAndLoggedAsThemselves() {
        val oatmealId = runBlocking { app.repository.saveFood(FoodEntity(name = "燕麦粥", nutrients = Nutrients(kcal = 80.0, protein = 3.0, carbs = 14.0, fat = 1.5))) }
        val eggsId = runBlocking { app.repository.saveFood(FoodEntity(name = "Eggs", nutrients = Nutrients(kcal = 150.0, protein = 12.0, carbs = 1.0, fat = 10.0))) }
        val answer = JSONObject()
            .put(
                "items",
                JSONArray()
                    .put(item("燕麦粥", "oatmeal, cooked", 250, 300))
                    .put(item("scrambled eggs", "eggs, scrambled", 120, 200))
                    // Nothing in the bundled USDA copy either, so its chips don't move under the test.
                    .put(item("Mystery stew", "zzqx mystery dish", 300, 400)),
            )
            .put("notes", "")
            .toString()
        val port = fakeAi(answer)
        runBlocking {
            db.providerDao().upsert(AiProviderEntity(name = "Fake", protocol = Protocol.OPENAI, baseUrl = "http://127.0.0.1:$port", encryptedKey = "", model = "fake-model"))
        }

        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.onNodeWithTag("fab_add").performClick()
        rule.onNodeWithTag("add_mode_PHOTO").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("photo_provider"), 5_000)
        rule.onNodeWithTag("photo_hint").performTextInput("oatmeal, eggs and a stew")
        rule.onNodeWithTag("analyze").performScrollTo().performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("estimate_item_2"), 10_000)

        // 燕麦粥 is one of the person's foods by name: picked for them (80 kcal/100 g × 250 g).
        rule.waitUntilAtLeastOneExists(hasTestTag("match_0_0") and isSelected(), 5_000)
        rule.onNodeWithTag("match_0_0").assertTextContains("Mine: 燕麦粥 · 200 kcal", substring = true)
        rule.onNodeWithTag("match_ai_0").assertTextEquals("AI estimate: 300 kcal")
        rule.onNodeWithTag("estimate_total").assertTextEquals("Total 800 kcal")

        // "Eggs" is only near "scrambled eggs": offered, not picked. Tap to use it, again to go back.
        rule.onNodeWithTag("match_1_0").assertTextContains("Mine: Eggs · 180 kcal", substring = true).assertIsNotSelected()
        rule.onNodeWithTag("match_1_0").performScrollTo().performClick()
        rule.onNodeWithTag("match_1_0").assertIsSelected()
        rule.onNodeWithTag("estimate_total").assertTextEquals("Total 780 kcal")
        rule.onNodeWithTag("match_1_0").performClick()
        rule.onNodeWithTag("match_1_0").assertIsNotSelected()
        rule.onNodeWithTag("estimate_total").assertTextEquals("Total 800 kcal")
        rule.onNodeWithTag("match_1_0").performClick()

        // Nothing of the person's own for the stew: they can look it up online.
        rule.onNodeWithTag("match_online_2").performScrollTo().assertTextEquals("Search online")

        // A new weight keeps the picked food, at the new weight.
        rule.onNodeWithTag("estimate_item_0").performScrollTo().performClick()
        rule.onNodeWithTag("est_grams").performTextReplacement("300")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithTag("match_0_0").performScrollTo().assertIsSelected()
        rule.onNodeWithTag("estimate_total").assertTextEquals("Total 820 kcal")

        rule.onNodeWithTag("log_estimate").performScrollTo().performClick()
        rule.waitUntil(5_000) { runBlocking { app.repository.observeDay(LocalDate.now()).first() }.size == 3 }
        val entries = runBlocking { app.repository.observeDay(LocalDate.now()).first() }.sortedBy { it.nutrients.kcal }
        assertEquals(listOf(EntrySource.FOOD, EntrySource.FOOD, EntrySource.PHOTO), entries.map { it.source })
        assertEquals(listOf(eggsId, oatmealId, null), entries.map { it.refId })
        assertEquals(listOf("Eggs", "燕麦粥", "Mystery stew"), entries.map { it.name })
        assertEquals(listOf(180, 240, 400), entries.map { it.nutrients.kcal.roundToInt() })
        // Logged foods count as used.
        rule.waitUntil(5_000) {
            val uses = runBlocking { db.foodDao().observeAll().first() }.associate { it.id to it.useCount }
            uses[oatmealId] == 1 && uses[eggsId] == 1
        }
    }
}
