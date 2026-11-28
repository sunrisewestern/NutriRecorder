package com.nutrirecorder.app.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.ai.AiTask
import com.nutrirecorder.app.ai.EstimatedItem
import com.nutrirecorder.app.ai.MediaPart
import com.nutrirecorder.app.ai.NutritionAi
import com.nutrirecorder.app.data.EntrySource
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.NewEntry
import com.nutrirecorder.app.data.fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.util.UUID

sealed class PhotoUi {
    data object Idle : PhotoUi()
    data class Analyzing(val chars: Int = 0) : PhotoUi()
    data class Review(val notes: String, val provider: String) : PhotoUi()
    data class Error(val message: String) : PhotoUi()
}

/** Food photos: stored downscaled (EXIF rotation applied) in files/photos. */
object Photos {
    private const val MAX_SIDE = 1568

    fun dir(context: Context): File = File(context.filesDir, "photos").apply { mkdirs() }
    fun newFile(context: Context): File = File(dir(context), "${UUID.randomUUID()}.jpg")

    /** Where the camera app writes the full-size photo (cache: never kept). */
    fun newCaptureFile(context: Context): File =
        File(File(context.cacheDir, "captures").apply { mkdirs() }, "${UUID.randomUUID()}.jpg")

    /** A downscaled copy that is only sent to the AI and then deleted (nutrition labels). */
    fun newTempFile(context: Context): File =
        File(File(context.cacheDir, "ai_images").apply { mkdirs() }, "${UUID.randomUUID()}.jpg")

    /** Decodes [uri] (camera file or picked photo), downscales it and writes a JPEG to [out] (default: in [dir]). */
    suspend fun normalize(context: Context, uri: Uri, out: File = newFile(context)): File = withContext(Dispatchers.IO) {
        val bmp = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val (w, h) = info.size.width to info.size.height
                val scale = MAX_SIDE.toFloat() / maxOf(w, h)
                if (scale < 1f) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrElse { throw IllegalArgumentException("Couldn't read that image.") }
        try {
            val ok = out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            if (!ok) throw IllegalStateException("Couldn't save the photo.")
            out
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            bmp.recycle()
        }
    }
}

class PhotoViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val nutri = app as NutriApp

    /** The normalized photo being estimated. */
    private val _photo = MutableStateFlow(saved.get<String>(KEY_PHOTO))
    val photo: StateFlow<String?> = _photo.asStateFlow()

    private val _ui = MutableStateFlow<PhotoUi>(PhotoUi.Idle)
    val ui: StateFlow<PhotoUi> = _ui.asStateFlow()

    private val _items = MutableStateFlow<List<EstimatedItem>>(emptyList())
    val items: StateFlow<List<EstimatedItem>> = _items.asStateFlow()

    private val _provider = MutableStateFlow<String?>(null)
    val provider: StateFlow<String?> = _provider.asStateFlow()

    private var job: Job? = null
    private var loadJob: Job? = null
    private var logJob: Job? = null

    init { refreshProvider() }

    fun refreshProvider() {
        viewModelScope.launch {
            _provider.value = nutri.ai.providerFor(AiTask.PHOTO)?.let { "${it.name} · ${it.model.ifBlank { "default model" }}" }
        }
    }

    /** File the camera app writes into; its path is kept across process death. */
    fun pendingCaptureFile(): File {
        val f = Photos.newCaptureFile(getApplication())
        saved[KEY_PENDING] = f.absolutePath
        return f
    }

    fun onCaptured(success: Boolean) {
        val pending = saved.get<String>(KEY_PENDING)?.let(::File) ?: return
        saved.remove<String>(KEY_PENDING)
        load {
            try {
                if (success && pending.exists() && pending.length() > 0L) Photos.normalize(getApplication(), Uri.fromFile(pending)) else null
            } finally {
                pending.delete()
            }
        }
    }

    fun onPicked(uri: Uri?) {
        uri ?: return
        load { Photos.normalize(getApplication(), uri) }
    }

    /** Runs one photo import at a time; a newer pick or capture replaces an unfinished one. */
    private fun load(block: suspend () -> File?) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                block()?.let { setPhoto(it.absolutePath) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.value = PhotoUi.Error(e.message ?: "Couldn't read the photo")
            }
        }
    }

    private fun setPhoto(path: String) {
        job?.cancel() // an estimate still running belongs to the old photo
        discardPhotoFile()
        _photo.value = path
        saved[KEY_PHOTO] = path
        _items.value = emptyList()
        _ui.value = PhotoUi.Idle
    }

    fun analyze(hint: String) {
        val path = _photo.value ?: return
        job?.cancel()
        job = viewModelScope.launch {
            _ui.value = PhotoUi.Analyzing()
            runCatching {
                val reply = nutri.ai.complete(
                    AiTask.PHOTO,
                    NutritionAi.PHOTO_SYSTEM,
                    NutritionAi.photoPrompt(hint),
                    listOf(MediaPart("image/jpeg", File(path))),
                ) { chars -> _ui.value = PhotoUi.Analyzing(chars) }
                reply to NutritionAi.parsePhoto(reply.text)
            }.onSuccess { (reply, estimate) ->
                _items.value = estimate.items
                _ui.value = if (estimate.items.isEmpty()) PhotoUi.Error(estimate.notes.ifBlank { "No food found in the photo." })
                else PhotoUi.Review(estimate.notes, reply.providerLabel)
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                _ui.value = PhotoUi.Error(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun cancel() { job?.cancel(); _ui.value = PhotoUi.Idle }

    fun setItems(list: List<EstimatedItem>) { _items.value = list }

    fun log(day: LocalDate, slot: MealSlot, onDone: () -> Unit) {
        val list = _items.value
        if (list.isEmpty() || logJob?.isActive == true) return
        val path = _photo.value
        logJob = viewModelScope.launch {
            try {
                nutri.repository.log(
                    day, slot,
                    list.map {
                        NewEntry(
                            name = it.name,
                            nutrients = it.nutrients,
                            amountLabel = it.grams?.let { g -> "${fmt(g)} g (AI estimate)" } ?: "AI estimate",
                            grams = it.grams,
                            source = EntrySource.PHOTO,
                            photoPath = path,
                        )
                    },
                )
                // The photo now belongs to the diary entries.
                _photo.value = null
                saved.remove<String>(KEY_PHOTO)
                _items.value = emptyList()
                _ui.value = PhotoUi.Idle
                onDone()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.value = PhotoUi.Error("Couldn't save: ${e.message}")
            }
        }
    }

    fun saveAsMeal(name: String) {
        val list = _items.value
        if (list.isEmpty()) return
        viewModelScope.launch {
            nutri.repository.saveMeal(
                com.nutrirecorder.app.data.MealEntity(name = name.ifBlank { "Photo meal" }),
                list.mapIndexed { i, it ->
                    com.nutrirecorder.app.data.MealItemEntity(mealId = 0, position = i, name = it.name, amountLabel = it.grams?.let { g -> "${fmt(g)} g" }.orEmpty(), grams = it.grams, nutrients = it.nutrients)
                },
            )
        }
    }

    /** Leaving without logging: the photo isn't needed. */
    fun discard() {
        if (logJob?.isActive == true) return // the entries being saved need the photo
        job?.cancel()
        loadJob?.cancel()
        discardPhotoFile()
        _photo.value = null
        saved.remove<String>(KEY_PHOTO)
        _items.value = emptyList()
        _ui.value = PhotoUi.Idle
    }

    /**
     * Deletes the current photo unless a diary entry uses it. Runs in the app scope on IO, so it
     * still finishes when the screen (and this view model's scope) goes away.
     */
    private fun discardPhotoFile() {
        val path = _photo.value ?: return
        nutri.appScope.launch(Dispatchers.IO) {
            if (nutri.database.entryDao().countWithPhoto(path) == 0) File(path).delete()
        }
    }

    companion object {
        private const val KEY_PHOTO = "photo"
        private const val KEY_PENDING = "pending_capture"
    }
}
