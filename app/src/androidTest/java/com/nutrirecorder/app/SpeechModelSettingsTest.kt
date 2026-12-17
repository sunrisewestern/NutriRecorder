package com.nutrirecorder.app

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.voice.SpeechModelSource
import com.nutrirecorder.app.voice.SpeechModels
import com.nutrirecorder.app.voice.XAsrRuntime
import com.nutrirecorder.app.voice.VoiceEngineChoice
import com.nutrirecorder.app.voice.VoiceSettings
import com.nutrirecorder.app.voice.XAsrModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest

/**
 * Settings → Voice input downloads the X-ASR model, switches voice input to it, and deletes it. The
 * "model" is a small stand-in served from this device, installed into a folder of the test's own,
 * so a real downloaded model is never touched.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SpeechModelSettingsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<NutriApp>()
    private lateinit var db: NutriDatabase
    private var scenario: ActivityScenario<MainActivity>? = null
    private val aiPrefs get() = app.getSharedPreferences("ai_settings", Context.MODE_PRIVATE)
    private var savedAiPrefs: Map<String, *> = emptyMap<String, Any>()
    private lateinit var work: File
    private lateinit var server: ServerSocket
    private lateinit var serverThread: Thread
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vad = "silero".toByteArray()
    private val root = "x-asr-test"

    /** One SentencePiece piece, "▁a" with score -1. */
    private val bpeModel = byteArrayOf(0x0A, 0x0B, 0x0A, 0x04) + "▁a".toByteArray() + byteArrayOf(0x15, 0x00, 0x00, 0x80.toByte(), 0xBF.toByte())

    private val archive: ByteArray by lazy {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(out)).use { tar ->
            val files = listOf(
                XAsrModel.ENCODER to "encoder".toByteArray(),
                XAsrModel.DECODER to "decoder".toByteArray(),
                XAsrModel.JOINER to "joiner".toByteArray(),
                XAsrModel.TOKENS to "<blk> 0\n".toByteArray(),
                "bpe.model" to bpeModel,
            )
            for ((name, data) in files) {
                tar.putArchiveEntry(TarArchiveEntry("$root/$name").apply { size = data.size.toLong() })
                tar.write(data)
                tar.closeArchiveEntry()
            }
        }
        out.toByteArray()
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Before fun setUp() {
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        savedAiPrefs = HashMap(aiPrefs.all)
        aiPrefs.edit().clear().commit()
        work = File(app.cacheDir, "speech-settings-test-${System.nanoTime()}")
        server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        serverThread = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { s ->
                    val reader = s.getInputStream().bufferedReader()
                    val path = reader.readLine()?.split(' ')?.getOrNull(1).orEmpty()
                    while (reader.readLine()?.isNotEmpty() == true) Unit
                    val body = if (path.endsWith("vad.onnx")) vad else archive
                    val out = s.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(body)
                    out.flush()
                }
            }
        }.apply { isDaemon = true; start() }
    }

    @After fun tearDown() {
        scenario?.close()
        app.useSpeechModelsForTests(null)
        scope.cancel()
        server.close()
        serverThread.join(5_000)
        work.deleteRecursively()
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

    private fun useModels(archiveSha: String = sha(archive)) {
        val source = SpeechModelSource(
            archiveUrl = "http://127.0.0.1:${server.localPort}/model.tar.bz2",
            archiveSha256 = archiveSha,
            archiveBytes = archive.size.toLong(),
            archiveRoot = root,
            vadUrl = "http://127.0.0.1:${server.localPort}/vad.onnx",
            vadSha256 = sha(vad),
            vadBytes = vad.size.toLong(),
            installedBytes = 1_000,
        )
        app.useSpeechModelsForTests(SpeechModels(File(work, "speech"), File(work, "downloads"), source, scope, onRemoved = { XAsrRuntime.releaseForRemoval() }))
    }

    private fun openVoicePage() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.onNodeWithTag("tab_SETTINGS").performClick()
        rule.onNodeWithTag("settings_VOICE").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("xasr_status"), 5_000)
    }

    @Test fun downloadSwitchesVoiceInputToTheModelAndDeleteGoesBack() {
        useModels()
        assertEquals(VoiceEngineChoice.PHONE, app.chosenSpeechEngine())
        openVoicePage()
        rule.onNodeWithTag("xasr_status").assertTextContains("Not downloaded", substring = true)
        // Until the model is here, the phone's recognizer and its languages are offered.
        rule.onNodeWithTag("voice_lang_AUTO").performScrollTo()

        rule.onNodeWithTag("xasr_download").performScrollTo().performClick()
        rule.waitUntilAtLeastOneExists(hasText("Installed", substring = true), 10_000)
        rule.onNodeWithTag("xasr_status").assertTextContains("in use", substring = true)
        assertTrue(app.speechModels.isInstalled())
        assertEquals(VoiceEngineChoice.XASR, app.chosenSpeechEngine())
        // X-ASR needs no language: the phone recognizer's settings step aside.
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("voice_lang_AUTO")).fetchSemanticsNodes().isEmpty() }

        // Choosing the phone's recognizer keeps the model but stops using it.
        rule.onNodeWithTag("voice_engine_PHONE").performScrollTo().performClick()
        assertEquals(VoiceEngineChoice.PHONE, VoiceSettings.load(app).engine)
        assertEquals(VoiceEngineChoice.PHONE, app.chosenSpeechEngine())
        rule.onNodeWithTag("xasr_status").assertTextContains("not in use", substring = true)
        rule.onNodeWithTag("voice_engine_XASR").performScrollTo().performClick()

        rule.onNodeWithTag("xasr_delete").performScrollTo().performClick()
        rule.onNodeWithTag("xasr_delete_confirm").performClick()
        rule.waitUntilAtLeastOneExists(hasText("Not downloaded", substring = true), 5_000)
        assertFalse(app.speechModels.isInstalled())
        assertEquals(VoiceEngineChoice.PHONE, app.chosenSpeechEngine())
    }

    @Test fun aDamagedDownloadSaysSoAndInstallsNothing() {
        useModels(archiveSha = "0".repeat(64))
        openVoicePage()
        rule.onNodeWithTag("xasr_download").performScrollTo().performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("xasr_error"), 10_000)
        rule.onNodeWithTag("xasr_error").assertTextContains("checksum", substring = true)
        rule.onNodeWithTag("xasr_status").assertTextContains("Not downloaded", substring = true)
        assertFalse(app.speechModels.isInstalled())
    }
}
