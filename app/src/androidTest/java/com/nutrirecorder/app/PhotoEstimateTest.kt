package com.nutrirecorder.app

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.ai.AiProviderEntity
import com.nutrirecorder.app.ai.Protocol
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.ui.PhotoViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.time.LocalDate
import java.util.Collections
import kotlin.concurrent.thread

/**
 * Add to meal → AI estimate with several photos of one meal: all of them go in one request, a removed one
 * is deleted, and the first one stays on the diary entries. In-memory database; the AI is a fake server.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PhotoEstimateTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<NutriApp>()
    private lateinit var db: NutriDatabase
    private var scenario: ActivityScenario<MainActivity>? = null
    private val sources = mutableListOf<File>()

    @Before fun setUp() {
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
    }

    @After fun tearDown() {
        scenario?.close()
        db.close()
        sources.forEach { it.delete() }
    }

    private fun todaysEntries() = runBlocking { app.repository.observeDay(LocalDate.now()).first() }

    /** A small solid-colour JPEG standing in for a camera or gallery photo. */
    private fun sourceImage(color: Int): File {
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val file = File(app.cacheDir, "test_meal_${sources.size}.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        sources += file
        return file
    }

    private fun <T> withPhotoVm(block: (PhotoViewModel) -> T): T {
        var result: T? = null
        scenario!!.onActivity { result = block(ViewModelProvider(it)[PhotoViewModel::class.java]) }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test fun severalPhotosOfOneMealGoInOneEstimate() {
        val bodies = Collections.synchronizedList(mutableListOf<String>())
        val answer = JSONObject()
            .put(
                "items",
                JSONArray()
                    .put(JSONObject().put("name", "Rice").put("grams", 150).put("kcal", 195).put("protein_g", 4).put("carbs_g", 42).put("fat_g", 0.4))
                    .put(JSONObject().put("name", "Chicken curry").put("grams", 200).put("kcal", 305).put("protein_g", 28).put("carbs_g", 8).put("fat_g", 18)),
            )
            .put("notes", "one plate seen from two sides")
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
                    val body = CharArray(length).also { var n = 0; while (n < length) { val read = input.read(it, n, length - n); if (read < 0) break; n += read } }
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
            scenario = ActivityScenario.launch(MainActivity::class.java)
            rule.onNodeWithTag("fab_add").performClick()
            rule.onNodeWithTag("add_mode_PHOTO").performClick()
            rule.waitUntilAtLeastOneExists(hasTestTag("photo_provider"), 5_000)
            rule.onNodeWithTag("estimate_take").assertTextEquals("Take photo")

            // Three photos of the meal (as the camera or gallery would hand them over); one is taken back.
            val images = listOf(sourceImage(Color.RED), sourceImage(Color.GREEN), sourceImage(Color.BLUE))
            images.forEach { image -> withPhotoVm { it.addPhoto(Uri.fromFile(image), null) } }
            rule.waitUntil(5_000) { withPhotoVm { it.photos.value.size } == 3 }
            rule.waitUntilAtLeastOneExists(hasTestTag("estimate_photo_2"), 5_000)
            rule.onNodeWithTag("estimate_take").assertTextEquals("Add photo")
            val added = withPhotoVm { it.photos.value }
            rule.onNodeWithTag("estimate_photo_remove_2").performClick()
            rule.waitUntil(5_000) { !File(added[2]).exists() }
            assertEquals(added.take(2), withPhotoVm { it.photos.value })
            rule.onNodeWithTag("estimate_photo_2").assertDoesNotExist()

            rule.onNodeWithTag("photo_hint").performTextInput("I ate all of it")
            rule.onNodeWithTag("analyze").performScrollTo().assertIsEnabled().assertTextEquals("Estimate from 2 photos").performClick()
            rule.waitUntilAtLeastOneExists(hasTestTag("estimate_item_1"), 10_000)
            rule.onNodeWithTag("estimate_total").assertTextEquals("Total 500 kcal")

            // One request with both photos and a prompt that counts each food once.
            val sent = bodies.single()
            assertEquals(sent, 2, Regex("\"type\":\"image_url\"").findAll(sent).count())
            assertTrue(sent, "these 2 photos" in sent)
            assertTrue(sent, "never once per photo" in sent)
            assertTrue(sent, "I ate all of it" in sent)

            rule.onNodeWithTag("log_estimate").performScrollTo().performClick()
            rule.waitUntil(5_000) { todaysEntries().size == 2 }
            // The first photo belongs to the diary entries; the second was only for the estimate.
            todaysEntries().forEach { assertEquals(added[0], it.photoPath) }
            assertTrue(File(added[0]).exists())
            rule.waitUntil(5_000) { !File(added[1]).exists() }
            assertEquals(emptyList<String>(), withPhotoVm { it.photos.value })
        } finally {
            server.close()
            worker.join(2_000)
        }
    }
}
