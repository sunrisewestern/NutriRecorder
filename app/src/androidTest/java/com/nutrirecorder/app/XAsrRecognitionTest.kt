package com.nutrirecorder.app

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nutrirecorder.app.voice.AudioInput
import com.nutrirecorder.app.voice.SpeechModelInstaller
import com.nutrirecorder.app.voice.SpeechModels
import com.nutrirecorder.app.voice.VoiceDictionary
import com.nutrirecorder.app.voice.VoiceListener
import com.nutrirecorder.app.voice.VoiceRequest
import com.nutrirecorder.app.voice.XAsrModel
import com.nutrirecorder.app.voice.XAsrRuntime
import com.nutrirecorder.app.voice.XAsrVoiceEngine
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The real X-ASR model on recordings with known words, run through the same engine dictation uses
 * (voice detector, stretches, hotwords), with a WAV file in place of the microphone.
 *
 * Needs the model archive, silero_vad.onnx and the WAV files in /data/local/tmp/xasr-test/ on the
 * device (pushed by hand, 137 MB); without them every test here is skipped. The model is installed
 * into a folder of the test's own, never the app's.
 */
@RunWith(AndroidJUnit4::class)
class XAsrRecognitionTest {
    private val app get() = ApplicationProvider.getApplicationContext<NutriApp>()

    /** 16-bit mono 16 kHz PCM from a WAV file. */
    private class WavInput(private val file: File) : AudioInput {
        private var input: DataInputStream? = null
        private var left = 0L

        override fun open(): Boolean {
            val stream = DataInputStream(file.inputStream().buffered())
            fun int32() = Integer.reverseBytes(stream.readInt())
            fun int16() = java.lang.Short.reverseBytes(stream.readShort()).toInt()
            check(stream.readInt() == 0x52494646) { "Not RIFF" }
            int32()
            check(stream.readInt() == 0x57415645) { "Not WAVE" }
            while (true) {
                val id = stream.readInt()
                val size = int32().toLong() and 0xFFFFFFFFL
                when (id) {
                    0x666d7420 -> { // "fmt "
                        check(int16() == 1 && int16() == 1) { "Not mono PCM" }
                        check(int32() == 16_000) { "Not 16 kHz" }
                        stream.skipBytes(6)
                        check(int16() == 16) { "Not 16-bit" }
                        stream.skipBytes((size - 16).toInt())
                    }
                    0x64617461 -> { left = size / 2; break } // "data"
                    else -> stream.skipBytes(size.toInt())
                }
            }
            input = stream
            return true
        }

        override fun read(buffer: FloatArray): Int {
            val stream = input ?: return -1
            if (left <= 0) return -1
            val n = minOf(buffer.size.toLong(), left).toInt()
            try {
                for (i in 0 until n) buffer[i] = java.lang.Short.reverseBytes(stream.readShort()) / 32768f
            } catch (e: EOFException) {
                return -1
            }
            left -= n
            return n
        }

        override fun close() { input?.close(); input = null }
    }

    private class Heard(val text: String, val partials: Int, val millis: Long)

    private fun transcribe(wav: String, words: List<String> = emptyList()): Heard {
        val done = CountDownLatch(1)
        var final: String? = null
        var error: String? = null
        var partials = 0
        val engine = XAsrVoiceEngine(model) { WavInput(File(fixtures, wav)) }
        val started = SystemClock.elapsedRealtime()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            engine.start(
                VoiceRequest(language = "", biasing = words),
                object : VoiceListener {
                    override fun onPartial(text: String) { partials++ }
                    override fun onFinal(text: String) { final = text; done.countDown() }
                    override fun onError(message: String) { error = message; done.countDown() }
                },
            )
        }
        assertTrue("$wav took too long", done.await(180, TimeUnit.SECONDS))
        val millis = SystemClock.elapsedRealtime() - started
        val text = final ?: throw AssertionError("$wav: $error")
        Log.i(TAG, "$wav words=$words → \"$text\" ($partials partials, $millis ms)")
        return Heard(text, partials, millis)
    }

    @Before fun installOnce() {
        assumeTrue("X-ASR test files aren't on the device", available)
        if (installed) return
        val archive = File(fixtures, "model.tar.bz2")
        val vad = File(fixtures, XAsrModel.VAD)
        assertEquals(XAsrModel.SOURCE.archiveSha256, SpeechModels.sha256(archive))
        assertEquals(XAsrModel.SOURCE.vadSha256, SpeechModels.sha256(vad))
        val started = SystemClock.elapsedRealtime()
        SpeechModelInstaller.install(archive, vad, XAsrModel.SOURCE, model)
        Log.i(TAG, "installed in ${SystemClock.elapsedRealtime() - started} ms")
        // 136 MB the emulator needn't keep while the model runs.
        archive.delete()
        installed = true
    }

    @Test fun vocabIsBuiltFromTheModelsPieces() {
        val lines = File(model, XAsrModel.VOCAB).readLines()
        assertEquals(5000, lines.size)
        assertEquals(listOf("<blk>\t0.0", "<sos/eos>\t0.0", "▁,\t0.0"), lines.take(3))
        assertTrue(lines.any { it.startsWith("▁the\t-3.41") })
        // Every piece the recognizer can write, in the same order as its tokens.
        val tokens = File(model, XAsrModel.TOKENS).readLines().map { it.substringBefore(' ') }
        assertEquals(tokens, lines.map { it.substringBefore('\t') })
    }

    @Test fun english() {
        val heard = transcribe("en_breakfast.wav").text.lowercase()
        assertTrue(heard, "blueberries" in heard && "coffee" in heard && "breakfast" in heard)
    }

    @Test fun chinese() {
        val heard = transcribe("zh_breakfast.wav").text
        assertTrue(heard, "燕麦" in heard && "鸡蛋" in heard)
    }

    @Test fun chineseWithEnglishWords() {
        val heard = transcribe("mixed_lunch.wav").text
        assertTrue(heard, "拿铁" in heard && "salad" in heard.lowercase())
    }

    @Test fun aPauseSplitsTheSpeechButItArrivesAsOneText() {
        val heard = transcribe("zh_two_parts.wav")
        assertTrue(heard.text, "燕麦粥" in heard.text && "牛肉面" in heard.text)
        assertTrue("${heard.partials} partials", heard.partials >= 2)
    }

    @Test fun theDictionaryDoesNotPutWordsIntoOtherSpeech() {
        val words = listOf("Caesar salad", "Skyr", "Greek yogurt", "oatmeal", "螺蛳粉", "牛肉面", "燕麦粥")
        assertEquals(
            "For breakfast I had oatmeal with blueberries and a cup of coffee.",
            transcribe("en_breakfast.wav", words).text,
        )
        assertEquals("我早上吃了一碗燕麦粥和两个鸡蛋。", transcribe("zh_breakfast.wav", words).text)
        assertEquals("I had a bowl of skyr with honey.", transcribe("en_skyr.wav", words).text)
    }

    @Test fun aWordTheModelCannotWriteIsPutRightByTheDictionary() {
        // X-ASR has no 蛳, so 螺蛳粉 can't be a hotword: it hears the sound-alike 螺丝粉, and the
        // dictionary's pinyin match puts the person's own word back.
        val words = listOf("螺蛳粉", "Skyr")
        val heard = transcribe("zh_luosifen.wav", words).text
        val corrected = VoiceDictionary(words).corrector().correct(heard).text
        assertTrue("heard: $heard, corrected: $corrected", "螺蛳粉" in corrected)
    }

    companion object {
        private const val TAG = "XAsrTest"
        private const val ON_DEVICE = "/data/local/tmp/xasr-test"
        private val FILES = listOf("model.tar.bz2", XAsrModel.VAD, "en_breakfast.wav", "zh_breakfast.wav", "mixed_lunch.wav", "zh_luosifen.wav", "en_skyr.wav", "zh_two_parts.wav")
        private val context get() = ApplicationProvider.getApplicationContext<NutriApp>()
        private val fixtures by lazy { File(context.noBackupFilesDir, "xasr-test-files") }
        private val model by lazy { File(context.noBackupFilesDir, "xasr-test-model") }
        private var installed = false

        /** Copies the files from /data/local/tmp (readable by the shell only) into the app's own folder. */
        private val available: Boolean by lazy {
            fixtures.mkdirs()
            FILES.all { name ->
                val size = shellCat("stat -c %s $ON_DEVICE/$name").use { it.readBytes().decodeToString().trim().toLongOrNull() } ?: return@all false
                val target = File(fixtures, name)
                if (target.length() != size) shellCat("cat $ON_DEVICE/$name").use { input -> target.outputStream().use { input.copyTo(it) } }
                assertEquals("copy of $name", size, target.length())
                true
            }
        }

        private fun shellCat(command: String): InputStream =
            ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))

        @AfterClass @JvmStatic fun cleanUp() {
            // Frees the 0.6 GB recognizer before the next test class runs.
            XAsrRuntime.releaseForRemoval()
            fixtures.deleteRecursively()
            model.deleteRecursively()
        }
    }
}
