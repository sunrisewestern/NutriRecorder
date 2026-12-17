package com.nutrirecorder.app.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Where a speech model comes from: the archive with the recognizer, and the voice detector. */
data class SpeechModelSource(
    val archiveUrl: String,
    val archiveSha256: String,
    val archiveBytes: Long,
    /** The archive's top folder. */
    val archiveRoot: String,
    val vadUrl: String,
    val vadSha256: String,
    val vadBytes: Long,
    /** About what the unpacked files take on the phone. */
    val installedBytes: Long,
)

/**
 * X-ASR zh-en (offline, int8, with punctuation): one model for Mandarin, English and the two mixed.
 * It isn't in the APK; Settings → Voice input downloads it from the sherpa-onnx releases on GitHub.
 * X-ASR is Apache-2.0 (converted to ONNX by the k2-fsa/sherpa-onnx project); Silero VAD is MIT.
 */
object XAsrModel {
    const val ID = "x-asr-zh-en-2026-06-03"
    const val ENCODER = "encoder-epoch-99-avg-1.int8.onnx"
    const val DECODER = "decoder-epoch-99-avg-1.onnx"
    const val JOINER = "joiner-epoch-99-avg-1.int8.onnx"
    const val TOKENS = "tokens.txt"
    const val VOCAB = "bpe.vocab"
    const val VAD = "silero_vad.onnx"
    internal const val BPE_MODEL = "bpe.model"
    internal const val MARKER = "installed"

    /** The files a working install has. */
    val FILES = listOf(ENCODER, DECODER, JOINER, TOKENS, VOCAB, VAD)
    /** What is taken from the archive (bpe.model only to make [VOCAB]). */
    internal val FROM_ARCHIVE = setOf(ENCODER, DECODER, JOINER, TOKENS, BPE_MODEL)

    private const val RELEASES = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"
    val SOURCE = SpeechModelSource(
        archiveUrl = "$RELEASES/sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2",
        archiveSha256 = "5d02c36d7b44e886b7c8f0d8e051f8713acab96c264bb6ef9e718be39a6a2224",
        archiveBytes = 136_396_739L,
        archiveRoot = "sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03",
        vadUrl = "$RELEASES/silero_vad.onnx",
        vadSha256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
        vadBytes = 643_854L,
        installedBytes = 175_700_000L,
    )
}

/** Unpacks a downloaded, checked model into place. */
object SpeechModelInstaller {

    /**
     * Installs [archive] (X-ASR's .tar.bz2) and [vad] into [target], replacing what is there. Both
     * must already match their checksums. Works in a folder next to [target] and swaps it in at
     * the end, so a failure leaves the old install (or none) as it was.
     */
    fun install(archive: File, vad: File, source: SpeechModelSource, target: File, checkCancelled: () -> Unit = {}) {
        val parent = target.parentFile ?: throw IOException("No folder for the model")
        parent.mkdirs()
        val staging = File(parent, ".${target.name}.staging")
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("Couldn't make ${staging.name}")
        try {
            unpack(archive, source.archiveRoot, staging, checkCancelled)
            val missing = XAsrModel.FROM_ARCHIVE.filterNot { File(staging, it).isFile }
            if (missing.isNotEmpty()) throw IOException("The archive has no ${missing.joinToString()}")
            val bpe = File(staging, XAsrModel.BPE_MODEL)
            File(staging, XAsrModel.VOCAB).writeText(BpeVocab.export(bpe.readBytes()), Charsets.UTF_8)
            bpe.delete()
            vad.copyTo(File(staging, XAsrModel.VAD), overwrite = true)
            File(staging, XAsrModel.MARKER).writeText(XAsrModel.ID)
            checkCancelled()
            val old = File(parent, ".${target.name}.old")
            old.deleteRecursively()
            if (target.exists() && !target.renameTo(old)) throw IOException("Couldn't replace the old model")
            if (!staging.renameTo(target)) {
                old.renameTo(target)
                throw IOException("Couldn't move the model into place")
            }
            old.deleteRecursively()
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Copies the files X-ASR needs out of the archive; entries elsewhere or with odd paths are ignored. */
    private fun unpack(archive: File, root: String, into: File, checkCancelled: () -> Unit) {
        TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(archive.inputStream(), 1 shl 16), true)).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                checkCancelled()
                if (!entry.isFile) continue
                val name = entry.name.removePrefix("./")
                if (name.substringBeforeLast('/', "") != root) continue
                val file = name.substringAfterLast('/')
                if (file !in XAsrModel.FROM_ARCHIVE) continue
                if (entry.size !in 1..MAX_FILE_BYTES) throw IOException("Unexpected size for $file")
                FileOutputStream(File(into, file)).use { out ->
                    val buffer = ByteArray(1 shl 16)
                    var copied = 0L
                    while (true) {
                        val n = tar.read(buffer)
                        if (n < 0) break
                        copied += n
                        if (copied > MAX_FILE_BYTES) throw IOException("$file is too large")
                        out.write(buffer, 0, n)
                        if (copied % (8L shl 20) < n) checkCancelled()
                    }
                }
            }
        }
    }

    private const val MAX_FILE_BYTES = 400L shl 20
}

/**
 * Downloads, installs and removes the offline speech model, one job at a time, for the whole app
 * (the download carries on when its Settings page closes). Unfinished downloads resume.
 */
class SpeechModels(
    private val root: File,
    private val downloads: File,
    private val source: SpeechModelSource = XAsrModel.SOURCE,
    private val scope: CoroutineScope,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build(),
    private val onRemoved: () -> Unit = {},
) {
    sealed interface State {
        /** Not on the phone; [partBytes] of the archive are already downloaded. */
        data class Missing(val partBytes: Long = 0, val error: String? = null) : State
        data class Downloading(val bytes: Long, val total: Long) : State
        data object Checking : State
        data object Unpacking : State
        data class Installed(val bytes: Long) : State
        data object Deleting : State
    }

    /** The installed model's folder. */
    val dir = File(root, XAsrModel.ID)
    private val part = File(downloads, "${XAsrModel.ID}.tar.bz2.part")
    private val vadPart = File(downloads, "${XAsrModel.ID}.vad.part")
    private val mutex = Mutex()
    private var job: Job? = null
    private var deleteJob: Job? = null
    @Volatile private var deleting = false
    @Volatile private var call: okhttp3.Call? = null
    private val _state = MutableStateFlow<State>(State.Missing())
    val state: StateFlow<State> = _state.asStateFlow()

    val sizeText get() = "${source.archiveBytes / MB} MB download, ${source.installedBytes / MB} MB on the phone"

    init {
        _state.value = resting()
        // An install the app was closed in the middle of leaves these behind.
        if (leftovers().any { it.exists() }) scope.launch(Dispatchers.IO) { mutex.withLock { leftovers().forEach { it.deleteRecursively() } } }
    }

    private fun leftovers() = listOf(File(root, ".${dir.name}.staging"), File(root, ".${dir.name}.old"))

    fun isInstalled(): Boolean {
        val marker = File(dir, XAsrModel.MARKER)
        return marker.isFile && runCatching { marker.readText() }.getOrNull() == XAsrModel.ID && XAsrModel.FILES.all { File(dir, it).length() > 0 }
    }

    private fun resting(error: String? = null): State =
        if (isInstalled()) State.Installed(XAsrModel.FILES.sumOf { File(dir, it).length() })
        else State.Missing(if (part.isFile) part.length() else 0, error)

    @Synchronized
    fun download() {
        if (job?.isActive == true || deleteJob?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            mutex.withLock {
                try {
                    fetchAndInstall()
                    _state.value = resting()
                } catch (e: CancellationException) {
                    if (!deleting) _state.value = resting()
                    throw e
                } catch (e: Exception) {
                    if (!deleting) _state.value = resting(message(e))
                }
            }
        }
    }

    /** Stops a download; what came in is kept for the next try. */
    @Synchronized
    fun cancel() {
        job?.cancel()
        call?.cancel()
    }

    /** Removes the model and any unfinished download. */
    @Synchronized
    fun delete() {
        if (deleteJob?.isActive == true) return
        val running = job
        deleting = true
        running?.cancel()
        call?.cancel()
        _state.value = State.Deleting
        deleteJob = scope.launch(Dispatchers.IO) {
            running?.join()
            mutex.withLock {
                try {
                    onRemoved()
                    dir.deleteRecursively()
                    leftovers().forEach { it.deleteRecursively() }
                    part.delete()
                    vadPart.delete()
                } finally {
                    deleting = false
                    _state.value = resting()
                }
            }
        }
    }

    private suspend fun fetchAndInstall() {
        downloads.mkdirs()
        root.mkdirs()
        val needed = (source.archiveBytes - (if (part.isFile) part.length() else 0)).coerceAtLeast(0) + source.vadBytes + source.installedBytes + 20 * MB
        if (root.usableSpace < needed) {
            throw IOException("Not enough free space: the model needs about ${needed / MB} MB.")
        }
        _state.value = State.Downloading(if (part.isFile) part.length() else 0, source.archiveBytes)
        val context = currentCoroutineContext()
        val checkCancelled = { context.ensureActive() }
        if (!(vadPart.isFile && vadPart.length() == source.vadBytes && sha256(vadPart, checkCancelled) == source.vadSha256)) {
            vadPart.delete()
            fetch(source.vadUrl, vadPart, source.vadBytes, reportProgress = false)
            if (sha256(vadPart, checkCancelled) != source.vadSha256) { vadPart.delete(); throw IOException(DAMAGED) }
        }
        fetch(source.archiveUrl, part, source.archiveBytes, reportProgress = true)
        _state.value = State.Checking
        if (sha256(part, checkCancelled) != source.archiveSha256) { part.delete(); throw IOException(DAMAGED) }
        _state.value = State.Unpacking
        onRemoved()
        SpeechModelInstaller.install(part, vadPart, source, dir, checkCancelled)
        part.delete()
        vadPart.delete()
    }

    /** Downloads [url] into [file], going on from what [file] already has. */
    private suspend fun fetch(url: String, file: File, expected: Long, reportProgress: Boolean) = withContext(Dispatchers.IO) {
        var have = if (file.isFile) file.length() else 0L
        if (have > expected) { file.delete(); have = 0 }
        if (have == expected) return@withContext
        // Byte for byte: no compression in between, so offsets stay true.
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        val current = http.newCall(request)
        call = current
        try {
            ensureActive()
            current.execute().use { response ->
                if (response.code == 416) {
                    // What is here doesn't fit what the server has: start over next time.
                    file.delete()
                    throw IOException("The download has to start over. Try again.")
                }
                if (!response.isSuccessful) throw IOException("The download server answered ${response.code}.")
                val body = response.body ?: throw IOException("The download came back empty.")
                val append = response.code == 206
                if (append) {
                    val range = response.header("Content-Range").orEmpty()
                    if (!range.startsWith("bytes $have-") || !range.endsWith("/$expected")) throw IOException("The download server sent the wrong part ($range). Try again.")
                } else {
                    // A whole file instead of the rest: only if it is the right size (a sign-in page of a
                    // public Wi-Fi isn't), and only then is the part downloaded so far replaced.
                    if (body.contentLength() != expected) throw IOException("The download server sent something else (${body.contentLength()} bytes). Check the connection and try again.")
                    have = 0
                }
                FileOutputStream(file, append).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(1 shl 16)
                        var lastReport = 0L
                        while (true) {
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            have += n
                            if (have > expected) {
                                out.close()
                                file.delete()
                                throw IOException(DAMAGED)
                            }
                            if (reportProgress && have - lastReport >= 256 * 1024) {
                                lastReport = have
                                _state.value = State.Downloading(have, expected)
                            }
                        }
                    }
                }
            }
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            call = null
        }
        if (have != expected) throw IOException("The download stopped early. Try again to go on from where it stopped.")
    }

    private fun message(e: Exception): String = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException ->
            "Couldn't reach GitHub. Check the connection and try again; it goes on from where it stopped."
        else -> e.message ?: e.javaClass.simpleName
    }

    companion object {
        private const val MB = 1_000_000L
        private const val DAMAGED = "The download was damaged (its checksum didn't match). Try again."

        fun sha256(file: File, checkCancelled: () -> Unit = {}): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                var read = 0L
                while (true) {
                    if (read and ((8L shl 20) - 1) == 0L) checkCancelled()
                    val n = input.read(buffer)
                    read += maxOf(n, 0)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
