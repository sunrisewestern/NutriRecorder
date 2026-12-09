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
    /** [error]: an adjustment that failed (the estimate shown is the one before it). */
    data class Review(val notes: String, val provider: String, val error: String? = null) : PhotoUi()
    data class Error(val message: String) : PhotoUi()
}

/** Food photos: stored downscaled (EXIF rotation applied) in files/photos. */
object Photos {
    private const val MAX_SIDE = 1568
    private const val THUMB_SIDE = 1080 // sharp in the full-width preview and the enlarged viewer

    fun dir(context: Context): File = File(context.filesDir, "photos").apply { mkdirs() }
    fun newFile(context: Context): File = File(dir(context), "${UUID.randomUUID()}.jpg")

    /** Thumbnails of library foods and meals (kept apart from diary photos, which are deleted with their entries). */
    fun thumbDir(context: Context): File = File(context.filesDir, "thumbs").apply { mkdirs() }

    /** A new thumbnail made from [uri] (camera file, picked photo or another photo of ours); returns its path. */
    suspend fun thumbnail(context: Context, uri: Uri): String =
        normalize(context, uri, File(thumbDir(context), "${UUID.randomUUID()}.jpg"), THUMB_SIDE).absolutePath

    /** Where the camera app writes the full-size photo (cache: never kept). */
    fun newCaptureFile(context: Context): File =
        File(File(context.cacheDir, "captures").apply { mkdirs() }, "${UUID.randomUUID()}.jpg")

    /** A downscaled copy that is only sent to the AI and then deleted (nutrition labels). */
    fun newTempFile(context: Context): File =
        File(File(context.cacheDir, "ai_images").apply { mkdirs() }, "${UUID.randomUUID()}.jpg")

    /** Decodes [uri] (camera file or picked photo), downscales it and writes a JPEG to [out] (default: in [dir]). */
    suspend fun normalize(context: Context, uri: Uri, out: File = newFile(context), maxSide: Int = MAX_SIDE): File = withContext(Dispatchers.IO) {
        val bmp = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val (w, h) = info.size.width to info.size.height
                val scale = maxSide.toFloat() / maxOf(w, h)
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
        if (logJob?.isActive == true) return // the entries being saved need the current photo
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
        if (logJob?.isActive == true) { File(path).delete(); return }
        job?.cancel() // an estimate still running belongs to the old photo
        discardPhotoFile()
        _photo.value = path
        saved[KEY_PHOTO] = path
        _items.value = emptyList()
        _ui.value = PhotoUi.Idle
    }

    /**
     * Estimates the photo following [hint], or without a photo, the food [hint] describes; with [adjust], changes
     * the current estimate as [hint] asks instead.
     */
    fun analyze(hint: String, adjust: Boolean = false) {
        if (logJob?.isActive == true) return
        val path = _photo.value
        if (path == null && hint.isBlank()) return
        val current = if (adjust) _items.value else emptyList()
        if (adjust && (current.isEmpty() || hint.isBlank())) return
        // A failed or stopped estimate (an adjustment or one from scratch) goes back to the estimate it started
        // from, whose items are still in _items until a new estimate replaces them.
        val before = (_ui.value as? PhotoUi.Review)?.copy(error = null)?.takeIf { _items.value.isNotEmpty() }
        reviewBeforeAdjust = before
        job?.cancel()
        job = viewModelScope.launch {
            _ui.value = PhotoUi.Analyzing()
            runCatching {
                val reply = nutri.ai.complete(
                    AiTask.PHOTO,
                    NutritionAi.estimateSystem(photo = path != null),
                    NutritionAi.photoPrompt(hint, current, photo = path != null),
                    listOfNotNull(path?.let { MediaPart("image/jpeg", File(it)) }),
                ) { chars -> _ui.value = PhotoUi.Analyzing(chars) }
                reply to NutritionAi.parsePhoto(reply.text)
            }.onSuccess { (reply, estimate) ->
                reviewBeforeAdjust = null
                if (estimate.items.isEmpty() && before != null) {
                    _ui.value = before.copy(error = estimate.notes.ifBlank { "The AI's answer had no items; the estimate is unchanged." })
                    return@onSuccess
                }
                _items.value = estimate.items
                _ui.value = if (estimate.items.isEmpty()) PhotoUi.Error(estimate.notes.ifBlank { if (path != null) "No food found in the photo." else "No food found in the description." })
                else PhotoUi.Review(estimate.notes, reply.providerLabel)
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                reviewBeforeAdjust = null
                val message = e.message ?: e.javaClass.simpleName
                _ui.value = before?.copy(error = message) ?: PhotoUi.Error(message)
            }
        }
    }

    private var reviewBeforeAdjust: PhotoUi.Review? = null

    /** Drops the photo, so the next estimate goes by the description alone. */
    fun removePhoto() {
        if (logJob?.isActive == true) return
        job?.cancel()
        loadJob?.cancel()
        discardPhotoFile()
        _photo.value = null
        saved.remove<String>(KEY_PHOTO)
        // An estimate already made stays (it can be logged without the photo); one in progress is dropped.
        _ui.value = when (val u = _ui.value) {
            is PhotoUi.Review -> u
            is PhotoUi.Analyzing -> reviewBeforeAdjust ?: PhotoUi.Idle
            else -> PhotoUi.Idle
        }
        reviewBeforeAdjust = null
        dropItemsWithoutReview()
    }

    fun cancel() {
        job?.cancel()
        _ui.value = reviewBeforeAdjust ?: PhotoUi.Idle
        reviewBeforeAdjust = null
        dropItemsWithoutReview()
    }

    /** Items only show in the review card: without one they would hide the description box and Estimate button. */
    private fun dropItemsWithoutReview() {
        if (_ui.value !is PhotoUi.Review) _items.value = emptyList()
    }

    fun setItems(list: List<EstimatedItem>) { _items.value = list }

    fun log(day: LocalDate, slot: MealSlot, onDone: () -> Unit) {
        val list = _items.value
        if (list.isEmpty() || logJob?.isActive == true) return
        val path = _photo.value
        job?.cancel() // an estimate finishing now would replace what is being logged
        loadJob?.cancel()
        reviewBeforeAdjust = null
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
        val photo = _photo.value
        saveMealJob = viewModelScope.launch {
            // The meal gets its own small copy: the photo itself belongs to the diary (or is discarded).
            val thumb = photo?.let { p -> runCatching { Photos.thumbnail(getApplication(), Uri.fromFile(File(p))) }.getOrNull() }
            nutri.repository.saveMeal(
                com.nutrirecorder.app.data.MealEntity(name = name.ifBlank { "Photo meal" }, photoPath = thumb),
                list.mapIndexed { i, it ->
                    com.nutrirecorder.app.data.MealItemEntity(mealId = 0, position = i, name = it.name, amountLabel = it.grams?.let { g -> "${fmt(g)} g" }.orEmpty(), grams = it.grams, nutrients = it.nutrients)
                },
            )
        }
    }

    private var saveMealJob: Job? = null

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
        val savingMeal = saveMealJob // still making the meal's thumbnail from this photo
        nutri.appScope.launch(Dispatchers.IO) {
            savingMeal?.join()
            if (nutri.database.entryDao().countWithPhoto(path) == 0) File(path).delete()
        }
    }

    companion object {
        private const val KEY_PHOTO = "photo"
        private const val KEY_PENDING = "pending_capture"
    }
}
