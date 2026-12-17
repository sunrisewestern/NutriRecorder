package com.nutrirecorder.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/** What to listen for: the language to start in, others it may switch to, and words to expect. */
data class VoiceRequest(
    val language: String,
    val alsoLanguages: List<String> = emptyList(),
    val biasing: List<String> = emptyList(),
)

/** Callbacks from a [VoiceEngine], on the main thread. After [onFinal] or [onError] nothing more arrives. */
interface VoiceListener {
    fun onListening() {}
    /** Loudness, 0..1. */
    fun onLevel(level: Float) {}
    fun onPartial(text: String) {}
    fun onFinal(text: String)
    fun onError(message: String)
    /** Something the user should know about how it is heard (e.g. not offline). */
    fun onNotice(message: String) {}
}

/** A speech-to-text engine for one text field. Call everything on the main thread. */
interface VoiceEngine {
    /** Whether the app must hold RECORD_AUDIO before [start]. */
    val needsMicrophone: Boolean get() = true
    fun start(request: VoiceRequest, listener: VoiceListener)
    /** Stops listening; what was heard so far still arrives as [VoiceListener.onFinal]. */
    fun stop()
    /** Stops without a result and frees the recognizer; no callback arrives after it. */
    fun cancel()
}

/**
 * The phone's own recognizer. On-device first (Google's, the one Live Caption and Gboard use), with
 * the user's food names as biasing words and automatic punctuation; if this language isn't on the
 * phone, the phone's default speech service instead, which may go online.
 */
class SystemVoiceEngine(private val context: Context) : VoiceEngine {
    private var recognizer: SpeechRecognizer? = null
    /** Bumped whenever a recognizer is done with, so its late callbacks are ignored. */
    private var session = 0
    private val main = Handler(Looper.getMainLooper())
    /** Gives up waiting for the language check (Android 13+). */
    private var supportTimeout: Runnable? = null

    override fun start(request: VoiceRequest, listener: VoiceListener) {
        cancel()
        val onDevice = Build.VERSION.SDK_INT >= 31 && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        if (!onDevice) {
            startService(request, listener, notice = null)
            return
        }
        val id = session
        val r = create(onDevice = true, listener) ?: return
        if (Build.VERSION.SDK_INT < 33) {
            listen(r, request, listener, Stage.ON_DEVICE, request.language, emptyList())
            return
        }
        // Which languages are on the phone; a recognizer that never answers is used as it is.
        var answered = false
        fun proceed(support: RecognitionSupport?) {
            if (answered || id != session) return
            answered = true
            supportTimeout?.let(main::removeCallbacks)
            supportTimeout = null
            val plan = OfflineSpeech.plan(support, request)
            when {
                plan == null -> {
                    finish()
                    startService(request, listener, notice = OfflineSpeech.missingNotice(request.language))
                }
                Build.VERSION.SDK_INT >= 34 && plan.second.size > 1 ->
                    listen(r, request, listener, Stage.ON_DEVICE_SWITCHING, plan.first, plan.second)
                else -> listen(r, request, listener, Stage.ON_DEVICE, plan.first, emptyList())
            }
        }
        supportTimeout = Runnable { proceed(null) }.also { main.postDelayed(it, SUPPORT_TIMEOUT_MS) }
        runCatching {
            r.checkRecognitionSupport(intent(request, request.language, emptyList()), context.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(recognitionSupport: RecognitionSupport) = proceed(recognitionSupport)
                override fun onError(error: Int) = proceed(null)
            })
        }.onFailure { proceed(null) }
    }

    override fun stop() {
        recognizer?.let { runCatching { it.stopListening() } }
    }

    override fun cancel() {
        recognizer?.let { runCatching { it.cancel() } }
        finish()
    }

    /** Lets go of the recognizer; its callbacks from now on are ignored. */
    private fun finish() {
        session++
        supportTimeout?.let(main::removeCallbacks)
        supportTimeout = null
        recognizer?.let { runCatching { it.destroy() } }
        recognizer = null
    }

    private enum class Stage { ON_DEVICE_SWITCHING, ON_DEVICE, SERVICE }

    private fun create(onDevice: Boolean, listener: VoiceListener): SpeechRecognizer? = runCatching {
        if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
    }.onFailure {
        listener.onError("Couldn't start the speech recognizer.")
    }.getOrNull()?.also { recognizer = it }

    private fun startService(request: VoiceRequest, listener: VoiceListener, notice: String?) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onError("This phone has no speech recognizer. Install Google's \"Speech Recognition & Synthesis\" app.")
            return
        }
        val r = create(onDevice = false, listener) ?: return
        notice?.let(listener::onNotice)
        listen(r, request, listener, Stage.SERVICE, request.language, emptyList())
    }

    private fun listen(r: SpeechRecognizer, request: VoiceRequest, listener: VoiceListener, stage: Stage, language: String, switch: List<String>) {
        val id = session
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { if (id == session) listener.onListening() }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { if (id == session) listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                if (id == session) best(partialResults).takeIf { it.isNotBlank() }?.let(listener::onPartial)
            }

            override fun onResults(results: Bundle?) {
                if (id != session) return
                val text = best(results)
                finish()
                if (text.isBlank()) listener.onError("Didn't catch that. Try again.") else listener.onFinal(text)
            }

            override fun onError(error: Int) {
                if (id != session) return
                finish()
                when {
                    error in LANGUAGE_ERRORS && stage == Stage.ON_DEVICE_SWITCHING -> {
                        // One of the languages isn't ready for switching: listen in the first one only.
                        val again = create(onDevice = true, listener) ?: return
                        listen(again, request, listener, Stage.ON_DEVICE, language, emptyList())
                    }
                    error in LANGUAGE_ERRORS && stage != Stage.SERVICE ->
                        startService(request, listener, OfflineSpeech.missingNotice(request.language))
                    error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED && stage != Stage.SERVICE ->
                        startService(request, listener, "The on-device recognizer stopped, so the phone's speech service was used (it may go online).")
                    else -> listener.onError(message(error))
                }
            }
        })
        runCatching { r.startListening(intent(request, language, switch)) }.onFailure {
            if (id != session) return
            finish()
            listener.onError("Couldn't start listening.")
        }
    }

    private fun intent(request: VoiceRequest, language: String, switch: List<String>) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        if (Build.VERSION.SDK_INT >= 33) {
            if (request.biasing.isNotEmpty()) putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(request.biasing))
            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
        }
        if (Build.VERSION.SDK_INT >= 34 && switch.size > 1) {
            putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
            putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, ArrayList(switch))
        }
    }

    private companion object {
        const val SUPPORT_TIMEOUT_MS = 3_000L
        val LANGUAGE_ERRORS = listOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)

        fun best(results: Bundle?): String = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()

        fun message(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Try again."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Voice input needs the microphone permission."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "The speech service needs a connection. ${OfflineSpeech.whereToDownload()}"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The speech recognizer is busy. Try again."
            SpeechRecognizer.ERROR_AUDIO -> "Couldn't record from the microphone."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "The speech recognizer doesn't support this language."
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "This language isn't downloaded for speech yet. ${OfflineSpeech.whereToDownload()}"
            else -> "Speech recognition failed (error $error)."
        }
    }
}

/** Which languages the on-device recognizer has, and downloading more (Android 13+). */
object OfflineSpeech {
    enum class State(val label: String) { INSTALLED("offline"), DOWNLOADING("downloading"), AVAILABLE("can download"), MISSING("not offline"), UNKNOWN("unknown") }

    /** Where offline speech is downloaded: this app's settings on Android 13+, else the phone's. */
    fun whereToDownload(): String =
        if (Build.VERSION.SDK_INT >= 33) "Download offline speech in Settings → Voice input."
        else "Download offline speech in the phone's settings (Google → Speech, or the keyboard's voice typing languages)."

    fun missingNotice(tag: String) =
        "Offline ${languageName(tag)} speech isn't on this phone, so the phone's speech service was used (it may go online). ${whereToDownload()}"

    fun languageName(tag: String): String = when {
        base(tag) != "zh" -> Locale.forLanguageTag(tag).getDisplayLanguage(Locale.ENGLISH)
        traditional(tag) -> "中文（繁體）"
        else -> "中文"
    }

    /** "cmn-Hans-CN" and "zh-CN" are the same language here; Traditional and Simplified are not. */
    fun sameLanguage(a: String, b: String): Boolean = base(a) == base(b) && (base(a) != "zh" || traditional(a) == traditional(b))

    private fun base(tag: String) = Locale.forLanguageTag(tag).language.let { if (it == "cmn") "zh" else it }
    private fun traditional(tag: String) = Locale.forLanguageTag(tag).let { it.script == "Hant" || it.country in setOf("TW", "HK", "MO") }

    /**
     * The on-device language to start in and the ones to switch between, or null when the language
     * isn't installed but the recognizer says what is (so the phone's service should be used).
     */
    @RequiresApi(33)
    fun plan(support: RecognitionSupport?, request: VoiceRequest): Pair<String, List<String>>? {
        val installed = support?.installedOnDeviceLanguages.orEmpty()
        val known = installed + support?.supportedOnDeviceLanguages.orEmpty() + support?.pendingOnDeviceLanguages.orEmpty()
        if (known.isEmpty()) return request.language to emptyList()
        val first = installed.firstOrNull { sameLanguage(it, request.language) } ?: return null
        val others = request.alsoLanguages.mapNotNull { want -> installed.firstOrNull { sameLanguage(it, want) } }.filterNot { it == first }
        return first to if (others.isEmpty()) emptyList() else listOf(first) + others
    }

    /** Destroys [r] on the main thread, wherever this is called from (a timeout cancels from another thread). */
    private fun release(context: Context, r: SpeechRecognizer) {
        if (Looper.myLooper() == Looper.getMainLooper()) runCatching { r.destroy() }
        else context.mainExecutor.execute { runCatching { r.destroy() } }
    }

    /** The on-device recognizer, or null when there is none (some phones throw instead of saying so). */
    @RequiresApi(33)
    private fun onDeviceRecognizer(context: Context): SpeechRecognizer? = runCatching {
        if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else null
    }.getOrNull()

    /** State of each of [tags] on the on-device recognizer; null when there's none or Android is older than 13. */
    suspend fun status(context: Context, tags: List<String>): Map<String, State>? = withContext(Dispatchers.Main.immediate) {
        if (Build.VERSION.SDK_INT < 33) return@withContext null
        val r = onDeviceRecognizer(context) ?: return@withContext null
        val support = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine<RecognitionSupport?> { cont ->
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                fun finish(s: RecognitionSupport?) { release(context, r); if (cont.isActive) cont.resume(s) }
                cont.invokeOnCancellation { release(context, r) }
                runCatching {
                    r.checkRecognitionSupport(intent, context.mainExecutor, object : RecognitionSupportCallback {
                        override fun onSupportResult(recognitionSupport: RecognitionSupport) = finish(recognitionSupport)
                        override fun onError(error: Int) = finish(null)
                    })
                }.onFailure { finish(null) }
            }
        } ?: return@withContext tags.associateWith { State.UNKNOWN }
        tags.associateWith { tag ->
            when {
                support.installedOnDeviceLanguages.any { sameLanguage(it, tag) } -> State.INSTALLED
                support.pendingOnDeviceLanguages.any { sameLanguage(it, tag) } -> State.DOWNLOADING
                support.supportedOnDeviceLanguages.any { sameLanguage(it, tag) } -> State.AVAILABLE
                else -> State.MISSING
            }
        }
    }

    enum class Download { DONE, SCHEDULED, STARTED, FAILED }

    /**
     * Asks the on-device recognizer to download [tag] (it may ask the user first). On Android 14+
     * waits for the outcome (up to 10 minutes) and reports progress; on 13 it only starts it.
     */
    suspend fun download(context: Context, tag: String, onProgress: (Int) -> Unit = {}): Download = withContext(Dispatchers.Main.immediate) {
        if (Build.VERSION.SDK_INT < 33) return@withContext Download.FAILED
        val r = onDeviceRecognizer(context) ?: return@withContext Download.FAILED
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        if (Build.VERSION.SDK_INT < 34) {
            val ok = runCatching { r.triggerModelDownload(intent) }.isSuccess
            // The request goes out once the service is bound: give it time before letting go.
            if (ok) Handler(Looper.getMainLooper()).postDelayed({ runCatching { r.destroy() } }, 30_000) else release(context, r)
            return@withContext if (ok) Download.STARTED else Download.FAILED
        }
        withTimeoutOrNull(10 * 60_000L) {
            suspendCancellableCoroutine { cont ->
                fun finish(result: Download) { release(context, r); if (cont.isActive) cont.resume(result) }
                cont.invokeOnCancellation { release(context, r) }
                runCatching {
                    r.triggerModelDownload(intent, context.mainExecutor, object : android.speech.ModelDownloadListener {
                        override fun onProgress(completedPercent: Int) { if (cont.isActive) onProgress(completedPercent) }
                        override fun onSuccess() = finish(Download.DONE)
                        override fun onScheduled() = finish(Download.SCHEDULED)
                        override fun onError(error: Int) = finish(Download.FAILED)
                    })
                }.onFailure { finish(Download.FAILED) }
            }
        } ?: Download.STARTED
    }
}

/**
 * Picks the engine anew at each [start] ([choose]), so a model downloaded while a screen is open is
 * used from the next tap on.
 */
class ChoosingVoiceEngine(private val choose: () -> VoiceEngine) : VoiceEngine {
    private var current: VoiceEngine? = null

    override fun start(request: VoiceRequest, listener: VoiceListener) {
        current?.cancel()
        current = choose().also { it.start(request, listener) }
    }

    override fun stop() { current?.stop() }

    override fun cancel() {
        current?.cancel()
        current = null
    }
}
