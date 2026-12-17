package com.nutrirecorder.app

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.ai.AiProviderEntity
import com.nutrirecorder.app.ai.GeneralPrompt
import com.nutrirecorder.app.ai.Protocol
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.voice.SpeechModels
import com.nutrirecorder.app.voice.VoiceEngine
import com.nutrirecorder.app.voice.VoiceEngineChoice
import com.nutrirecorder.app.voice.VoiceLanguage
import com.nutrirecorder.app.voice.VoiceListener
import com.nutrirecorder.app.voice.VoiceRequest
import com.nutrirecorder.app.voice.VoiceSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.util.Collections
import kotlin.concurrent.thread

/**
 * Settings → General instructions reach every AI request, and voice input fills the AI boxes with
 * mis-heard food names fixed from the user's foods. In-memory database; the AI is a fake server on
 * this device and speech comes from a fake engine (emulators have no voice to hear).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class VoiceAndGeneralPromptTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<NutriApp>()
    private lateinit var db: NutriDatabase
    private var scenario: ActivityScenario<MainActivity>? = null
    private val aiPrefs get() = app.getSharedPreferences("ai_settings", Context.MODE_PRIVATE)
    private var savedAiPrefs: Map<String, *> = emptyMap<String, Any>()
    private val speechScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val speechDir by lazy { File(app.cacheDir, "voice-test-speech-${System.nanoTime()}") }

    /** Plays [utterances] one per microphone tap and records what it was asked to listen for. */
    private class FakeEngine(private val utterances: MutableList<String>, val requests: MutableList<VoiceRequest>) : VoiceEngine {
        override val needsMicrophone = false
        override fun start(request: VoiceRequest, listener: VoiceListener) {
            requests += request
            listener.onListening()
            listener.onFinal(utterances.removeAt(0))
        }
        override fun stop() {}
        override fun cancel() {}
    }

    @Before fun setUp() {
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        // The app's own AI and voice settings are put back afterwards.
        savedAiPrefs = HashMap(aiPrefs.all)
        aiPrefs.edit().clear().commit()
        // No offline model here, whatever the app itself has downloaded.
        app.useSpeechModelsForTests(SpeechModels(File(speechDir, "speech"), File(speechDir, "downloads"), scope = speechScope))
    }

    @After fun tearDown() {
        scenario?.close()
        app.useVoiceEngineForTests(null)
        app.useSpeechModelsForTests(null)
        speechScope.cancel()
        speechDir.deleteRecursively()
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

    private fun launch() { scenario = ActivityScenario.launch(MainActivity::class.java) }

    private fun fieldText(tag: String): String =
        rule.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    /** Waits for [tag]'s text to become [expected], then fails showing what it is instead. */
    private fun awaitField(tag: String, expected: String) {
        runCatching { rule.waitUntil(5_000) { fieldText(tag) == expected } }
        assertEquals(expected, fieldText(tag))
    }

    private fun saveFood(name: String) = runBlocking { app.repository.saveFood(FoodEntity(name = name, nutrients = Nutrients(100.0))) }

    @Test fun generalInstructionsGoWithEveryAiRequest() {
        val bodies = Collections.synchronizedList(mutableListOf<String>())
        val answer = JSONObject()
            .put("items", JSONArray().put(JSONObject().put("name", "炒鸡蛋").put("grams", 120).put("kcal", 200).put("protein_g", 13).put("carbs_g", 2).put("fat_g", 15)))
            .put("notes", "两个鸡蛋")
            .toString()
        val server = ServerSocket(0)
        val worker = thread(isDaemon = true) {
            runCatching {
                while (!server.isClosed) server.accept().use { socket ->
                    // Content-Length counts bytes: read the request as bytes, not characters.
                    val input = socket.getInputStream()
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
                    val body = ByteArray(length).also { var n = 0; while (n < length) { val r = input.read(it, n, length - n); if (r < 0) break; n += r } }
                    bodies += String(body, Charsets.UTF_8)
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
            rule.onNodeWithTag("tab_SETTINGS").performClick()
            rule.onNodeWithTag("settings_GENERAL_AI").performClick()
            rule.onNodeWithTag("general_prompt").performTextInput("Answer in Simplified Chinese.")
            rule.onNodeWithTag("general_prompt_line_2").performScrollTo().performClick()
            rule.onNodeWithTag("general_prompt_save").performScrollTo().performClick()
            assertEquals("Answer in Simplified Chinese.\nKeep explanations short: two or three sentences.", GeneralPrompt.load(app))

            // The main list shows its first line.
            rule.onNodeWithTag("settings_back").performClick()
            rule.onNodeWithTag("settings_GENERAL_AI").assertTextContains("Answer in Simplified Chinese.", substring = true)

            rule.onNodeWithTag("tab_TODAY").performClick()
            rule.onNodeWithTag("fab_add").performClick()
            rule.onNodeWithTag("add_mode_PHOTO").performClick()
            rule.waitUntilAtLeastOneExists(hasTestTag("photo_provider"), 5_000)
            rule.onNodeWithTag("photo_hint").performTextInput("two scrambled eggs")
            rule.onNodeWithTag("analyze").performScrollTo().performClick()
            rule.waitUntilAtLeastOneExists(hasTestTag("estimate_item_0"), 10_000)

            val sent = JSONObject(bodies.single())
            val system = sent.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) }.first { it.getString("role") == "system" } }
                .get("content").toString()
            assertTrue(system, "Answer in Simplified Chinese.\nKeep explanations short: two or three sentences." in system)
            // After the job's own instructions, which still ask for JSON.
            assertTrue(system, system.indexOf("JSON") < system.indexOf("Answer in Simplified Chinese."))
            rule.onNodeWithTag("estimate_total").assertTextEquals("Total 200 kcal")
        } finally {
            server.close()
            worker.join(2_000)
        }
    }

    @Test fun dictationFillsTheAiBoxAndFixesFoodNames() {
        saveFood("燕麦粥")
        saveFood("Açaí bowl")
        VoiceSettings.save(app, VoiceSettings(language = VoiceLanguage.CHINESE, extraWords = "Skyr"))
        val requests = Collections.synchronizedList(mutableListOf<VoiceRequest>())
        // 艳麦粥 sounds just like 燕麦粥 (yàn mài zhōu), tones and all.
        val utterances = mutableListOf("我早上吃了艳麦粥", "and an acai bowl")
        app.useVoiceEngineForTests { FakeEngine(utterances, requests) }

        launch()
        rule.onNodeWithTag("fab_add").performClick()
        rule.onNodeWithTag("add_mode_PHOTO").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("photo_hint_mic"), 5_000)

        rule.onNodeWithTag("photo_hint_mic").performClick()
        awaitField("photo_hint", "我早上吃了燕麦粥")
        // The status line is part of the text field (its supporting text), so it is found unmerged.
        rule.onNodeWithTag("photo_hint_mic_status", useUnmergedTree = true).assertTextEquals("Fixed: 艳麦粥 → 燕麦粥")

        // It listened in Chinese, expecting the user's own word first, then their foods.
        val request = requests.single()
        assertEquals("zh-CN", request.language)
        assertEquals(emptyList<String>(), request.alsoLanguages)
        assertEquals(listOf("Skyr", "Açaí bowl", "燕麦粥"), request.biasing)

        // A second take goes on the end, with a space before English.
        rule.onNodeWithTag("photo_hint_mic").performClick()
        awaitField("photo_hint", "我早上吃了燕麦粥 and an açaí bowl")
        assertEquals(2, requests.size)
    }

    @Test fun voiceSettingsPageKeepsTheDictionary() {
        saveFood("燕麦粥")
        saveFood("Açaí bowl")
        launch()
        rule.onNodeWithTag("tab_SETTINGS").performClick()
        rule.onNodeWithTag("settings_VOICE").assertTextContains("Auto", substring = true).performClick()
        rule.waitUntilAtLeastOneExists(hasText("2 words known", substring = true), 5_000)

        rule.onNodeWithTag("voice_words").performScrollTo().performTextReplacement("Skyr\n螺蛳粉")
        rule.onNodeWithTag("voice_words_save").performScrollTo().performClick()
        rule.waitUntilAtLeastOneExists(hasText("4 words known", substring = true), 5_000)
        rule.onNodeWithTag("voice_lang_CHINESE").performScrollTo().performClick()
        rule.onNodeWithTag("voice_autocorrect").performScrollTo().performClick()
        // X-ASR isn't downloaded here: the page offers it, and the phone's recognizer is used meanwhile.
        rule.onNodeWithTag("xasr_status").performScrollTo().assertTextContains("Not downloaded", substring = true)
        rule.onNodeWithTag("voice_engine_PHONE").performScrollTo().performClick()

        val saved = VoiceSettings.load(app)
        assertEquals(VoiceEngineChoice.PHONE, saved.engine)
        assertEquals(VoiceLanguage.CHINESE, saved.language)
        assertEquals(listOf("Skyr", "螺蛳粉"), saved.ownWords)
        assertEquals(false, saved.autoCorrect)
        // Every AI box has the microphone, this page's own try-out box too.
        rule.onNodeWithTag("voice_try_mic").performScrollTo()
    }
}
