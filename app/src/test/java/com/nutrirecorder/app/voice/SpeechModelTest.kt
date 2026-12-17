package com.nutrirecorder.app.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections

class SpeechModelTest {
    private lateinit var work: File
    private lateinit var server: ServerSocket
    private lateinit var serverThread: Thread
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ranges = Collections.synchronizedList(mutableListOf<String?>())
    private var archive = ByteArray(0)

    /** How the server answers the archive request. */
    private enum class Answer { NORMAL, IGNORE_RANGE, SIGN_IN_PAGE, RANGE_NOT_SATISFIABLE, SLOW }
    @Volatile private var answer = Answer.NORMAL
    private val vad = "silero".toByteArray()

    private val root = "x-asr-test"

    /** A small SentencePiece model: one piece "▁a" with score -1. */
    private val bpeModel = byteArrayOf(0x0A, 0x0B, 0x0A, 0x04) + "▁a".toByteArray().copyOfRange(0, 4) + byteArrayOf(0x15, 0x00, 0x00, 0x80.toByte(), 0xBF.toByte())

    private fun tarBz2(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(out)).use { tar ->
            for ((name, data) in entries) {
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = data.size.toLong() })
                tar.write(data)
                tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    private fun goodArchive() = tarBz2(
        listOf(
            "$root/${XAsrModel.ENCODER}" to "encoder".toByteArray(),
            "$root/${XAsrModel.DECODER}" to "decoder".toByteArray(),
            "$root/${XAsrModel.JOINER}" to "joiner".toByteArray(),
            "$root/${XAsrModel.TOKENS}" to "<blk> 0\n▁a 1\n".toByteArray(),
            "$root/${XAsrModel.BPE_MODEL}" to bpeModel,
            "$root/test_wavs/0.wav" to "wav".toByteArray(),
            // Neither of these may land anywhere.
            "../${XAsrModel.ENCODER}" to "evil".toByteArray(),
            "other/${XAsrModel.DECODER}" to "evil".toByteArray(),
        ),
    )

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun source(archiveSha: String = sha(archive)) = SpeechModelSource(
        archiveUrl = "http://127.0.0.1:${server.localPort}/model.tar.bz2",
        archiveSha256 = archiveSha,
        archiveBytes = archive.size.toLong(),
        archiveRoot = root,
        vadUrl = "http://127.0.0.1:${server.localPort}/vad.onnx",
        vadSha256 = sha(vad),
        vadBytes = vad.size.toLong(),
        installedBytes = 1_000,
    )

    @Before fun setUp() {
        work = Files.createTempDirectory("speech").toFile()
        archive = goodArchive()
        server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        serverThread = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { s ->
                    val reader = s.getInputStream().bufferedReader()
                    val path = reader.readLine()?.split(' ')?.getOrNull(1).orEmpty()
                    var range: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
                    }
                    val isVad = path.endsWith("vad.onnx")
                    val body = if (isVad) vad else archive
                    if (!isVad) ranges += range
                    val mode = if (isVad) Answer.NORMAL else answer
                    val out = s.getOutputStream()
                    fun respond(status: String, headers: String, data: ByteArray, from: Int = 0) {
                        out.write("HTTP/1.1 $status\r\n${headers}Content-Length: ${data.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
                        if (mode == Answer.SLOW) {
                            for (at in from until data.size step 64) {
                                out.write(data, at, minOf(64, data.size - at))
                                out.flush()
                                Thread.sleep(20)
                            }
                        } else {
                            out.write(data, from, data.size - from)
                        }
                        out.flush()
                    }
                    val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull() ?: 0
                    runCatching {
                        when {
                            mode == Answer.SIGN_IN_PAGE -> respond("200 OK", "", "<html>Sign in to Wi-Fi</html>".toByteArray())
                            mode == Answer.RANGE_NOT_SATISFIABLE && from > 0 -> respond("416 Range Not Satisfiable", "", ByteArray(0))
                            from > 0 && mode != Answer.IGNORE_RANGE ->
                                respond("206 Partial Content", "Content-Range: bytes $from-${body.size - 1}/${body.size}\r\n", body, from)
                            else -> respond("200 OK", "", body)
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }
    }

    @After fun tearDown() {
        scope.cancel()
        server.close()
        serverThread.join(2_000)
        work.deleteRecursively()
    }

    private fun models(source: SpeechModelSource, removed: () -> Unit = {}) =
        SpeechModels(File(work, "speech"), File(work, "downloads"), source, scope, onRemoved = removed)

    private fun SpeechModels.awaitRest(): SpeechModels.State = runBlocking {
        withTimeout(20_000) { state.first { it is SpeechModels.State.Installed || (it is SpeechModels.State.Missing && it.error != null) } }
    }

    @Test fun installKeepsOnlyTheModelFilesAndWritesTheVocab() {
        val file = File(work, "a.tar.bz2").apply { writeBytes(archive) }
        val vadFile = File(work, "vad").apply { writeBytes(vad) }
        val target = File(work, "speech/model")
        SpeechModelInstaller.install(file, vadFile, source(), target)
        assertEquals(setOf(XAsrModel.ENCODER, XAsrModel.DECODER, XAsrModel.JOINER, XAsrModel.TOKENS, XAsrModel.VOCAB, XAsrModel.VAD, XAsrModel.MARKER), target.list()!!.toSet())
        assertEquals("encoder", File(target, XAsrModel.ENCODER).readText())
        assertEquals("▁a\t-1.0\n", File(target, XAsrModel.VOCAB).readText())
        assertFalse(File(work, XAsrModel.ENCODER).exists())
        assertEquals(listOf("model"), File(work, "speech").list()!!.toList())
    }

    @Test fun aBrokenArchiveLeavesTheOldInstallAlone() {
        val target = File(work, "speech/model").apply { mkdirs(); File(this, "keep").writeText("old") }
        archive = tarBz2(listOf("$root/${XAsrModel.ENCODER}" to "encoder".toByteArray()))
        val file = File(work, "a.tar.bz2").apply { writeBytes(archive) }
        try {
            SpeechModelInstaller.install(file, File(work, "vad").apply { writeBytes(vad) }, source(), target)
            fail("installed without a decoder")
        } catch (e: IOException) {
            assertTrue(e.message!!, "decoder" in e.message!!)
        }
        assertEquals("old", File(target, "keep").readText())
        assertEquals(listOf("model"), File(work, "speech").list()!!.toList())
    }

    @Test fun downloadInstallsAndDeleteRemoves() {
        var removed = 0
        val models = models(source()) { removed++ }
        assertEquals(SpeechModels.State.Missing(), models.state.value)
        models.download()
        val done = models.awaitRest()
        assertTrue(done.toString(), done is SpeechModels.State.Installed)
        assertTrue(models.isInstalled())
        assertEquals(1, removed) // the old recognizer is let go before files change
        assertFalse(File(work, "downloads/${XAsrModel.ID}.tar.bz2.part").exists())

        models.delete()
        runBlocking { withTimeout(5_000) { models.state.first { it == SpeechModels.State.Missing() } } }
        assertFalse(models.dir.exists())
        assertEquals(2, removed)
    }

    @Test fun anUnfinishedDownloadResumes() {
        File(work, "downloads").mkdirs()
        File(work, "downloads/${XAsrModel.ID}.tar.bz2.part").writeBytes(archive.copyOf(archive.size / 2))
        val models = models(source())
        assertEquals(SpeechModels.State.Missing(partBytes = (archive.size / 2).toLong()), models.state.value)
        models.download()
        assertTrue(models.awaitRest() is SpeechModels.State.Installed)
        assertEquals(listOf("bytes=${archive.size / 2}-"), ranges)
    }

    private fun writePart(bytes: Int): File = File(work, "downloads/${XAsrModel.ID}.tar.bz2.part").apply {
        parentFile!!.mkdirs()
        writeBytes(archive.copyOf(bytes))
    }

    @Test fun aServerIgnoringTheRangeStartsOverCleanly() {
        writePart(archive.size / 2)
        answer = Answer.IGNORE_RANGE
        val models = models(source())
        models.download()
        assertTrue(models.awaitRest() is SpeechModels.State.Installed)
    }

    @Test fun aWifiSignInPageKeepsWhatWasDownloaded() {
        val part = writePart(archive.size / 2)
        answer = Answer.SIGN_IN_PAGE
        val models = models(source())
        models.download()
        val state = models.awaitRest() as SpeechModels.State.Missing
        assertTrue(state.error!!, "something else" in state.error!!)
        assertEquals((archive.size / 2).toLong(), part.length())
        assertEquals(archive.copyOf(archive.size / 2).toList(), part.readBytes().toList())
    }

    @Test fun aRangeTheServerRefusesStartsOverNextTime() {
        val part = writePart(archive.size / 2)
        answer = Answer.RANGE_NOT_SATISFIABLE
        val models = models(source())
        models.download()
        val state = models.awaitRest() as SpeechModels.State.Missing
        assertTrue(state.error!!, "start over" in state.error!!)
        assertFalse(part.exists())
    }

    @Test fun cancelKeepsThePartAndDeleteDuringADownloadRemovesEverything() = runBlocking {
        answer = Answer.SLOW
        val models = models(source())
        models.download()
        val part = File(work, "downloads/${XAsrModel.ID}.tar.bz2.part")
        withTimeout(10_000) { while (part.length() < 256) delay(20) }
        models.cancel()
        val stopped = withTimeout(10_000) { models.state.first { it is SpeechModels.State.Missing } } as SpeechModels.State.Missing
        assertEquals(null, stopped.error)
        assertTrue(stopped.partBytes > 0)

        models.download()
        withTimeout(10_000) { models.state.first { it is SpeechModels.State.Downloading } }
        models.delete()
        assertEquals(SpeechModels.State.Deleting, models.state.value)
        assertEquals(SpeechModels.State.Missing(), withTimeout(10_000) { models.state.first { it is SpeechModels.State.Missing } })
        assertFalse(File(work, "downloads/${XAsrModel.ID}.tar.bz2.part").exists())
        assertFalse(models.isInstalled())
    }

    @Test fun anInstallFromAnotherVersionDoesNotCount() {
        val models = models(source())
        models.download()
        assertTrue(models.awaitRest() is SpeechModels.State.Installed)
        File(models.dir, XAsrModel.MARKER).writeText("x-asr-older")
        assertFalse(models.isInstalled())
        File(models.dir, XAsrModel.MARKER).writeText(XAsrModel.ID)
        File(models.dir, XAsrModel.ENCODER).writeBytes(ByteArray(0))
        assertFalse(models.isInstalled())
    }

    @Test fun aDamagedDownloadIsThrownAwayWithAMessage() {
        val models = models(source(archiveSha = "0".repeat(64)))
        models.download()
        val state = models.awaitRest() as SpeechModels.State.Missing
        assertTrue(state.error!!, "checksum" in state.error!!)
        assertEquals(0L, state.partBytes)
        assertFalse(models.isInstalled())
    }
}
