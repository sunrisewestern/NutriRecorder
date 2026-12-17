package com.nutrirecorder.app.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/** Mono 16 kHz audio for the recognizer. */
interface AudioInput {
    /** False when the microphone can't be opened. */
    fun open(): Boolean
    /** Fills [buffer] with samples in -1..1: the count read, or -1 when the input has ended. Throws when the microphone fails. */
    fun read(buffer: FloatArray): Int
    /** From another thread: makes a waiting [read] return. */
    fun interrupt() {}
    fun close()
}

/** The phone's microphone, tuned for speech recognition. */
class MicInput : AudioInput {
    @Volatile private var record: AudioRecord? = null
    @Volatile private var interrupted = false
    private var shorts = ShortArray(0)

    @SuppressLint("MissingPermission") // VoiceInputState asks for RECORD_AUDIO before starting.
    override fun open(): Boolean {
        val rate = XAsrText.SAMPLE_RATE
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        // Two seconds of room, so a busy moment on the reading thread loses nothing.
        val r = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, rate * 4))
        }.getOrNull() ?: return false
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        runCatching { r.startRecording() }
        if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { r.release(); return false }
        record = r
        return true
    }

    override fun read(buffer: FloatArray): Int {
        val r = record ?: return -1
        if (interrupted) return -1
        if (shorts.size < buffer.size) shorts = ShortArray(buffer.size)
        val n = r.read(shorts, 0, buffer.size)
        if (interrupted) return -1
        if (n < 0) throw IOException("The microphone stopped (error $n).")
        for (i in 0 until n) buffer[i] = shorts[i] / 32768f
        return n
    }

    override fun interrupt() {
        interrupted = true
        runCatching { record?.stop() }
    }

    override fun close() {
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
    }
}

/**
 * The loaded X-ASR recognizer, shared by every text field. All work on it runs on one background
 * thread, in order. It takes about 0.6 GB, so it is freed a few minutes after the last dictation
 * ends, when the app goes to the background, and before the model's files change.
 */
object XAsrRuntime {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "x-asr").apply { priority = Thread.NORM_PRIORITY + 1 } }
    private val main = Handler(Looper.getMainLooper())
    private val idleRelease = Runnable { submit { if (active.get() == 0) release() } }
    private val active = AtomicInteger()
    @Volatile private var loaded = false

    /** Goes up whenever the model is removed or replaced; a dictation started before it stops. */
    @Volatile var removals = 0
        private set

    // Touched only on the worker thread.
    private var loadedFrom: File? = null
    private var recognizer: OfflineRecognizer? = null
    private var tokens: Set<String> = emptySet()

    /** Runs [block] on the recognizer's thread. */
    fun submit(block: () -> Unit) { worker.execute(block) }

    /** A dictation started; the recognizer stays while any is running. */
    fun begin() { active.incrementAndGet() }

    /** A dictation ended (worker thread): the last one starts the idle timer. */
    fun end() {
        if (active.decrementAndGet() == 0) {
            main.removeCallbacks(idleRelease)
            main.postDelayed(idleRelease, KEEP_LOADED_MS)
        }
    }

    /** Frees the recognizer if no dictation is running (the app went to the background). */
    fun trim() { if (loaded) submit { if (active.get() == 0) release() } }

    /**
     * The model's files are about to go or change: frees the recognizer, waiting until it is done,
     * and makes running dictations stop. Not on the main thread.
     */
    fun releaseForRemoval() {
        removals++
        worker.submit { release() }.get()
    }

    /** The recognizer for [dir], loading it if needed. Worker thread only. */
    fun recognizer(dir: File): OfflineRecognizer {
        recognizer?.let { if (loadedFrom == dir) return it }
        release()
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        fun path(name: String) = File(dir, name).absolutePath
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = XAsrText.SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(encoder = path(XAsrModel.ENCODER), decoder = path(XAsrModel.DECODER), joiner = path(XAsrModel.JOINER)),
                numThreads = threads,
                provider = "cpu",
                modelType = "transducer",
                tokens = path(XAsrModel.TOKENS),
                // X-ASR writes each Chinese character as a word ("▁燕"), so hotwords are spelled as BPE.
                modelingUnit = "bpe",
                bpeVocab = path(XAsrModel.VOCAB),
            ),
            // Only beam search takes hotwords. The encoder runs once per stretch, so a wide beam costs little
            // (16 decoded as fast as 8 on the emulator). Hotwords pull gently: at 6 and more they began to
            // drop punctuation after the person's words; name fixes are mostly the dictionary corrector's.
            decodingMethod = "modified_beam_search",
            maxActivePaths = 16,
            hotwordsScore = 2.0f,
        )
        val pieces = File(dir, XAsrModel.TOKENS).useLines { lines -> lines.map { it.substringBefore(' ') }.toHashSet() }
        val r = OfflineRecognizer(config = config)
        recognizer = r
        loadedFrom = dir
        tokens = pieces
        loaded = true
        return r
    }

    /** Whether the loaded model has this piece. Worker thread only, after [recognizer]. */
    fun hasToken(piece: String) = piece in tokens

    /** A new voice detector for [dir] (cheap; one per dictation). */
    fun vad(dir: File): Vad = Vad(
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = File(dir, XAsrModel.VAD).absolutePath,
                threshold = 0.5f,
                minSilenceDuration = 0.5f,
                minSpeechDuration = 0.25f,
                windowSize = VAD_WINDOW,
                maxSpeechDuration = 20f,
            ),
            sampleRate = XAsrText.SAMPLE_RATE,
            numThreads = 1,
        ),
    )

    private fun release() {
        recognizer?.release()
        recognizer = null
        loadedFrom = null
        tokens = emptySet()
        loaded = false
    }

    const val VAD_WINDOW = 512
    private const val KEEP_LOADED_MS = 3 * 60_000L
}

/**
 * Offline speech-to-text with the downloaded X-ASR model: English, Mandarin and the two mixed,
 * without choosing a language. The microphone is read on a thread of its own; a voice detector
 * cuts the speech into stretches at pauses, and each stretch is decoded while the next is spoken,
 * with the user's dictionary as hotwords. It stops after a pause of [TRAILING_SILENCE_S] seconds,
 * or when tapped.
 */
class XAsrVoiceEngine(
    private val modelDir: File,
    private val input: () -> AudioInput = { MicInput() },
) : VoiceEngine {
    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null

    override fun start(request: VoiceRequest, listener: VoiceListener) {
        session?.cancel()
        session = Session(request, listener).also { it.begin() }
    }

    override fun stop() { session?.stopping = true }

    override fun cancel() {
        session?.cancel()
        session = null
    }

    private inner class Session(private val request: VoiceRequest, private val listener: VoiceListener) {
        @Volatile var stopping = false
        @Volatile private var cancelled = false
        @Volatile private var failed = false
        @Volatile private var audio: AudioInput? = null
        private val removalsAtStart = XAsrRuntime.removals

        // Worker thread only.
        private var text = ""
        private var hotwords: String? = null

        private val live get() = !cancelled && !failed

        fun begin() {
            XAsrRuntime.begin()
            Thread({ record() }, "x-asr-mic").start()
        }

        fun cancel() {
            cancelled = true
            audio?.interrupt()
        }

        private fun post(block: () -> Unit) = main.post { if (session === this && !cancelled) block() }

        private fun fail(message: String) {
            if (failed || cancelled) return
            failed = true
            audio?.interrupt()
            post {
                session = null
                listener.onError(message)
            }
        }

        /** Mic thread: records until stopped, handing finished stretches to the recognizer. */
        private fun record() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            // The model starts loading at once, while the user speaks.
            XAsrRuntime.submit { if (live) load() }
            var vad: Vad? = null
            var mic: AudioInput? = null
            var micHeld = false
            try {
                vad = XAsrRuntime.vad(modelDir)
                // One dictation holds the microphone at a time: the one before may still be closing it.
                micHeld = live && MIC.tryAcquire(3, TimeUnit.SECONDS)
                if (!micHeld) {
                    fail("The microphone is still busy. Try again.")
                    return
                }
                mic = input()
                if (!mic.open()) {
                    fail("Couldn't open the microphone. Another app may be using it.")
                    return
                }
                audio = mic
                if (cancelled) return
                post { listener.onListening() }
                listen(mic, vad)
            } catch (e: Throwable) {
                fail(if (vad == null) couldNotLoad(e) else "Voice input stopped: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                audio = null
                mic?.close()
                if (micHeld) MIC.release()
                vad?.release()
                XAsrRuntime.submit {
                    try {
                        if (live) {
                            val result = text
                            post {
                                session = null
                                if (result.isBlank()) listener.onError("Didn't catch that. Try again.") else listener.onFinal(result)
                            }
                        }
                    } finally {
                        XAsrRuntime.end()
                    }
                }
            }
        }

        private fun listen(mic: AudioInput, vad: Vad) {
            val rate = XAsrText.SAMPLE_RATE
            var history = FloatArray(rate * 10)
            var length = 0
            var decodedUpTo = 0
            var lastSpeechAt = -1
            var lastLevelAt = 0
            var emptyReads = 0
            val window = FloatArray(XAsrRuntime.VAD_WINDOW)
            while (live && !stopping) {
                val n = mic.read(window)
                if (n < 0) break
                if (n == 0) {
                    if (++emptyReads > 300) throw IOException("the microphone gives no sound")
                    Thread.sleep(10)
                    continue
                }
                emptyReads = 0
                if (length + n > history.size) {
                    if (length + n > MAX_SECONDS * rate) break
                    history = history.copyOf(min(history.size * 2, MAX_SECONDS * rate))
                }
                System.arraycopy(window, 0, history, length, n)
                length += n
                vad.acceptWaveform(if (n == window.size) window else window.copyOf(n))
                if (vad.isSpeechDetected()) lastSpeechAt = length
                decodedUpTo = takeSegments(vad, history, length, decodedUpTo)
                if (length - lastLevelAt >= rate / 20) {
                    lastLevelAt = length
                    val level = levelOf(XAsrText.rms(history, length - rate / 20, rate / 20))
                    post { listener.onLevel(level) }
                }
                val heard = lastSpeechAt >= 0
                if (heard && !vad.isSpeechDetected() && length - lastSpeechAt > TRAILING_SILENCE_S * rate) break
                if (!heard && length > NOTHING_HEARD_S * rate) break
            }
            if (live) {
                vad.flush()
                takeSegments(vad, history, length, decodedUpTo)
            }
        }

        /** Hands every finished stretch to the recognizer; returns where the last one ended. */
        private fun takeSegments(vad: Vad, history: FloatArray, length: Int, decodedUpTo: Int): Int {
            var end = decodedUpTo
            while (!vad.empty()) {
                val segment = vad.front()
                vad.pop()
                val segmentEnd = min(segment.start + segment.samples.size, length)
                val start = XAsrText.onset(history, length, segment.start, end)
                if (segmentEnd - start < XAsrText.SAMPLE_RATE / 10) continue
                val samples = history.copyOfRange(start, segmentEnd)
                end = segmentEnd
                XAsrRuntime.submit { decode(samples) }
            }
            return end
        }

        /** Worker thread: the recognizer, or null after reporting why there is none. */
        private fun load(): OfflineRecognizer? {
            if (XAsrRuntime.removals != removalsAtStart) {
                fail("The speech model was deleted. Download it again in Settings → Voice input.")
                return null
            }
            return try {
                XAsrRuntime.recognizer(modelDir).also {
                    if (hotwords == null) hotwords = XAsrText.hotwords(request.biasing, XAsrRuntime::hasToken)
                }
            } catch (e: Throwable) {
                fail(couldNotLoad(e))
                null
            }
        }

        /** Worker thread. */
        private fun decode(samples: FloatArray) {
            if (!live) return
            val recognizer = load() ?: return
            try {
                val words = hotwords.orEmpty()
                val stream = if (words.isEmpty()) recognizer.createStream() else recognizer.createStream(words)
                try {
                    stream.acceptWaveform(samples, XAsrText.SAMPLE_RATE)
                    recognizer.decode(stream)
                    val heard = XAsrText.clean(recognizer.getResult(stream).text)
                    if (heard.isEmpty()) return
                    text = VoiceText.append(text, heard)
                    val partial = text
                    post { listener.onPartial(partial) }
                } finally {
                    stream.release()
                }
            } catch (e: Throwable) {
                fail("Couldn't turn the speech into text: ${e.message ?: e.javaClass.simpleName}")
            }
        }

        private fun couldNotLoad(e: Throwable) =
            "The speech model couldn't load (${e.message ?: e.javaClass.simpleName}). Delete it and download it again in Settings → Voice input."
    }

    companion object {
        const val TRAILING_SILENCE_S = 2
        const val NOTHING_HEARD_S = 8
        const val MAX_SECONDS = 120

        /** The microphone, for one dictation at a time across every text field. */
        private val MIC = Semaphore(1)

        /** Loudness for the microphone's pulse: -60 dBFS is silent, -15 dBFS full. */
        fun levelOf(rms: Float): Float = ((20f * log10(max(rms, 1e-6f)) + 60f) / 45f).coerceIn(0f, 1f)
    }
}
