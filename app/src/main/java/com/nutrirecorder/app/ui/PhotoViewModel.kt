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
import com.nutrirecorder.app.food.FoodMatch
import com.nutrirecorder.app.food.FoodMatcher
import com.nutrirecorder.app.food.newEntry
import com.nutrirecorder.app.food.using
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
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

/** What one estimated item may be: saved foods and meals, else database foods. */
data class ItemMatches(
    val options: List<FoodMatch> = emptyList(),
    val online: OnlineSearch = OnlineSearch.NOT_YET,
    /** How many options the online search added. */
    val onlineAdded: Int = 0,
)

enum class OnlineSearch { NOT_YET, SEARCHING, DONE, FAILED }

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

    /** The normalized photos of the meal being estimated (at most [MAX_AI_PHOTOS]); the first one goes on the diary entries. */
    private val _photos = MutableStateFlow(saved.get<ArrayList<String>>(KEY_PHOTOS)?.toList().orEmpty())
    val photos: StateFlow<List<String>> = _photos.asStateFlow()

    /** Photos still being downscaled (an estimate waits for them). Main thread only, like [loadJobs]. */
    private val _preparing = MutableStateFlow(0)
    val preparing: StateFlow<Int> = _preparing.asStateFlow()
    private val loadJobs = mutableSetOf<Job>()

    private val _ui = MutableStateFlow<PhotoUi>(PhotoUi.Idle)
    val ui: StateFlow<PhotoUi> = _ui.asStateFlow()

    private val _items = MutableStateFlow<List<EstimatedItem>>(emptyList())
    val items: StateFlow<List<EstimatedItem>> = _items.asStateFlow()

    private val _provider = MutableStateFlow<String?>(null)
    val provider: StateFlow<String?> = _provider.asStateFlow()

    private val _matches = MutableStateFlow<Map<String, ItemMatches>>(emptyMap())
    /** What each item may be, by [matchKey]: chips under the item. */
    val matches: StateFlow<Map<String, ItemMatches>> = _matches.asStateFlow()
    /** Items whose exact match was already picked for the person once (a reverted pick stays reverted). */
    private val autoPicked = HashSet<String>()

    private var job: Job? = null
    private var logJob: Job? = null

    init { refreshProvider() }

    fun refreshProvider() {
        viewModelScope.launch {
            _provider.value = nutri.ai.providerFor(AiTask.PHOTO)?.let { "${it.name} · ${it.model.ifBlank { "default model" }}" }
        }
    }

    private fun setPhotos(list: List<String>) {
        _photos.value = list
        if (list.isEmpty()) saved.remove<ArrayList<String>>(KEY_PHOTOS) else saved[KEY_PHOTOS] = ArrayList(list)
    }

    /**
     * Adds the camera file or picked image [uri] as one more photo of the meal; [captured] (the camera's full-size
     * file) is deleted. An estimate already shown stays until the person estimates again.
     */
    fun addPhoto(uri: Uri, captured: File?) {
        if (logJob?.isActive == true || _ui.value is PhotoUi.Analyzing || _photos.value.size + loadJobs.size >= MAX_AI_PHOTOS) {
            captured?.delete()
            return
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val out = Photos.newFile(getApplication())
            var kept = false
            try {
                Photos.normalize(getApplication(), uri, out)
                if (logJob?.isActive != true) {
                    setPhotos(_photos.value + out.absolutePath)
                    kept = true
                    if (_ui.value is PhotoUi.Error) _ui.value = PhotoUi.Idle
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                showError(e.message ?: "Couldn't read the photo")
            } finally {
                if (!kept) out.delete()
                captured?.delete()
                loadJobs -= coroutineContext[Job]!!
                _preparing.value = loadJobs.size
            }
        }
        loadJobs += job
        _preparing.value = loadJobs.size
        job.start() // lazy, so it is in [loadJobs] before its body can finish
    }

    /** Over an estimate the error shows above it; otherwise it replaces the screen's state. */
    private fun showError(message: String) {
        _ui.value = (_ui.value as? PhotoUi.Review)?.copy(error = message) ?: PhotoUi.Error(message)
    }

    private fun cancelLoads() {
        loadJobs.toList().forEach { it.cancel() }
    }

    /**
     * Estimates the photos following [hint], or without photos, the food [hint] describes; with [adjust], changes
     * the current estimate as [hint] asks instead.
     */
    fun analyze(hint: String, adjust: Boolean = false) {
        if (logJob?.isActive == true || loadJobs.isNotEmpty()) return
        val paths = _photos.value
        if (paths.isEmpty() && hint.isBlank()) return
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
                    NutritionAi.estimateSystem(photo = paths.isNotEmpty()),
                    NutritionAi.photoPrompt(hint, current, photos = paths.size),
                    paths.map { MediaPart("image/jpeg", File(it)) },
                ) { chars -> _ui.value = PhotoUi.Analyzing(chars) }
                reply to NutritionAi.parsePhoto(reply.text)
            }.onSuccess { (reply, estimate) ->
                reviewBeforeAdjust = null
                if (estimate.items.isEmpty() && before != null) {
                    _ui.value = before.copy(error = estimate.notes.ifBlank { "The AI's answer had no items; the estimate is unchanged." })
                    return@onSuccess
                }
                // An adjustment keeps the person's picks for the items it leaves in. The AI was given the picked
                // food's name, so an item is found by that name or the AI's own; undoing still gives the first estimate.
                val carried = if (adjust) {
                    _items.value.mapNotNull { item -> item.pick?.let { p -> setOf(FoodMatcher.key(item.name), FoodMatcher.key(p.ai.name)) to p } }.toMutableList()
                } else {
                    clearMatches()
                    mutableListOf()
                }
                _items.value = estimate.items.map { item ->
                    val at = carried.indexOfFirst { FoodMatcher.key(item.name) in it.first }
                    if (at < 0) item else {
                        val p = carried.removeAt(at).second
                        item.using(p.match).copy(pick = p)
                    }
                }
                findMatches(autoPick = true)
                _ui.value = if (estimate.items.isEmpty()) {
                    PhotoUi.Error(
                        estimate.notes.ifBlank {
                            when (paths.size) {
                                0 -> "No food found in the description."
                                1 -> "No food found in the photo."
                                else -> "No food found in the photos."
                            }
                        },
                    )
                } else PhotoUi.Review(estimate.notes, reply.providerLabel)
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                reviewBeforeAdjust = null
                val message = e.message ?: e.javaClass.simpleName
                _ui.value = before?.copy(error = message) ?: PhotoUi.Error(message)
            }
        }
    }

    private var reviewBeforeAdjust: PhotoUi.Review? = null

    /** Drops one photo; without any, the next estimate goes by the description alone. */
    fun removePhoto(path: String) {
        if (logJob?.isActive == true || _ui.value is PhotoUi.Analyzing || path !in _photos.value) return
        discardPhotoFiles(listOf(path))
        setPhotos(_photos.value - path)
        // An estimate already made stays (it can be logged without the photo).
        if (_ui.value is PhotoUi.Error) _ui.value = PhotoUi.Idle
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

    fun setItems(list: List<EstimatedItem>) {
        _items.value = list
        findMatches(autoPick = false)
    }

    /** Uses [match] for item [index] (its values at the item's weight), or the AI's values again for null. */
    fun pick(index: Int, match: FoodMatch?) {
        _items.update { list -> list.mapIndexed { i, item -> if (i == index) item.using(match) else item } }
    }

    /** Bumped when the matches are thrown away: lookups started before must not write. */
    private var matchGeneration = 0
    private val matchJobs = ArrayList<Job>()
    /** Items being looked up now, by [matchKey]. */
    private val lookingUp = HashSet<String>()

    private fun launchMatchWork(block: suspend kotlinx.coroutines.CoroutineScope.(generation: Int) -> Unit) {
        val generation = matchGeneration
        matchJobs.removeAll { it.isCompleted }
        matchJobs += viewModelScope.launch { block(generation) }
    }

    /** Adds [options] to item [key]'s matches, keeping what is there (an online search may have finished first). */
    private fun addOptions(key: String, options: List<FoodMatch>) {
        _matches.update { m ->
            val before = m[key]
            m + (key to (before?.copy(options = (before.options + options).distinctBy { it.key }) ?: ItemMatches(options)))
        }
    }

    /**
     * Looks up saved foods and meals for items not looked up yet, and database foods (offline USDA)
     * for those with none. With [autoPick], an item's only exact match is picked for the person.
     */
    private fun findMatches(autoPick: Boolean) {
        val wanted = _items.value.map { it.pick?.ai ?: it }.distinctBy(::matchKey)
            .filter { matchKey(it) !in _matches.value && matchKey(it) !in lookingUp }
        if (wanted.isEmpty()) return
        lookingUp += wanted.map(::matchKey)
        launchMatchWork { generation ->
            try {
                val db = nutri.database
                val foods = db.foodDao().observeAll().first()
                val itemsByMeal = db.mealDao().observeAllItems().first().groupBy { it.mealId }
                val meals = db.mealDao().observeMeals().first().map { com.nutrirecorder.app.data.MealWithItems(it, itemsByMeal[it.id].orEmpty()) }
                val mine = withContext(Dispatchers.Default) {
                    wanted.associate { matchKey(it) to FoodMatcher.mine(listOf(it.name, it.searchName), foods, meals) }
                }
                if (generation != matchGeneration) return@launchMatchWork
                mine.forEach { (key, options) -> addOptions(key, options) }
                if (autoPick) {
                    // Every item with this name and only one exact match gets it, once: a pick undone stays undone.
                    val picks = mine.filterKeys { it !in autoPicked }.mapNotNull { (key, options) -> FoodMatcher.autoPick(options)?.let { key to it } }.toMap()
                    autoPicked += picks.keys
                    if (picks.isNotEmpty()) {
                        _items.update { list -> list.map { item -> picks[matchKey(item)]?.takeIf { item.pick == null }?.let { item.using(it) } ?: item } }
                    }
                }
                // Nothing of the person's own: the offline USDA copy (English names only).
                for (item in wanted.filter { mine[matchKey(it)].isNullOrEmpty() }) {
                    val hits = attempt { nutri.usdaOffline.search(item.searchName.ifBlank { item.name }, limit = 2) }.getOrDefault(emptyList())
                    if (generation != matchGeneration) return@launchMatchWork
                    if (hits.isNotEmpty()) addOptions(matchKey(item), hits.map { FoodMatch.Database(it) })
                }
            } finally {
                if (generation == matchGeneration) lookingUp -= wanted.map(::matchKey).toSet()
            }
        }
    }

    /** Searches Open Food Facts and USDA online for item [index] and offers what they find. */
    fun searchOnline(index: Int) {
        val item = _items.value.getOrNull(index)?.let { it.pick?.ai ?: it } ?: return
        val key = matchKey(item)
        if (_matches.value[key]?.online == OnlineSearch.SEARCHING) return
        _matches.update { m -> m + (key to (m[key] ?: ItemMatches()).copy(online = OnlineSearch.SEARCHING)) }
        launchMatchWork { generation ->
            val query = item.searchName.ifBlank { item.name }
            // A few of each is plenty for chips (Open Food Facts looks up each result without values).
            val off = async { attempt { nutri.openFoodFacts.search(query, limit = 4) } }
            val usda = async { attempt { nutri.usda.search(query, pageSize = 4) } }
            val results = listOf(usda.await(), off.await())
            if (generation != matchGeneration) return@launchMatchWork
            val hits = results.flatMap { r -> r.getOrDefault(emptyList()).take(2) }
            _matches.update { m ->
                val before = m[key] ?: ItemMatches()
                val options = (before.options + hits.map { FoodMatch.Database(it) }).distinctBy { it.key }
                val state = if (results.all { it.isFailure }) OnlineSearch.FAILED else OnlineSearch.DONE
                m + (key to ItemMatches(options, state, options.size - before.options.size))
            }
        }
    }

    /** [block]'s result, or its failure (a timeout of 30 s too); cancelling the caller still cancels it. */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(withTimeout(30_000) { block() })
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        Result.failure(e)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    fun log(day: LocalDate, slot: MealSlot, onDone: () -> Unit) {
        val list = _items.value
        if (list.isEmpty() || logJob?.isActive == true) return
        val paths = _photos.value
        job?.cancel() // an estimate finishing now would replace what is being logged
        cancelLoads()
        reviewBeforeAdjust = null
        logJob = viewModelScope.launch {
            try {
                nutri.repository.log(
                    day, slot,
                    list.map {
                        val pick = it.pick
                        if (pick != null) {
                            // A database food joins My foods, like one logged from search.
                            val stored = (pick.match as? FoodMatch.Database)?.let { m -> nutri.repository.remember(m.hit.toEntity()) }
                            pick.newEntry(it, stored, paths.firstOrNull())
                        } else NewEntry(
                            name = it.name,
                            nutrients = it.nutrients,
                            amountLabel = it.grams?.let { g -> "${fmt(g)} g (AI estimate)" } ?: "AI estimate",
                            grams = it.grams,
                            source = EntrySource.PHOTO,
                            photoPath = paths.firstOrNull(),
                        )
                    },
                )
                // The first photo now belongs to the diary entries; the others were only for the estimate.
                discardPhotoFiles(paths.drop(1))
                setPhotos(emptyList())
                _items.value = emptyList()
                clearMatches()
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
        val photo = _photos.value.firstOrNull()
        saveMealJob = viewModelScope.launch {
            // The meal gets its own small copy: the photo itself belongs to the diary (or is discarded).
            val thumb = photo?.let { p -> runCatching { Photos.thumbnail(getApplication(), Uri.fromFile(File(p))) }.getOrNull() }
            nutri.repository.saveMeal(
                com.nutrirecorder.app.data.MealEntity(name = name.ifBlank { "Photo meal" }, photoPath = thumb),
                list.mapIndexed { i, it ->
                    com.nutrirecorder.app.data.MealItemEntity(
                        mealId = 0, position = i, name = it.name, amountLabel = it.grams?.let { g -> "${fmt(g)} g" }.orEmpty(), grams = it.grams, nutrients = it.nutrients,
                        foodId = (it.pick?.match as? FoodMatch.Mine)?.food?.id,
                    )
                },
            )
        }
    }

    private var saveMealJob: Job? = null

    /** Leaving without logging: the photos aren't needed. */
    fun discard() {
        if (logJob?.isActive == true) return // the entries being saved need the photo
        job?.cancel()
        cancelLoads()
        discardPhotoFiles(_photos.value)
        setPhotos(emptyList())
        _items.value = emptyList()
        clearMatches()
        _ui.value = PhotoUi.Idle
    }

    private fun clearMatches() {
        matchGeneration++
        matchJobs.forEach { it.cancel() }
        matchJobs.clear()
        lookingUp.clear()
        _matches.value = emptyMap()
        autoPicked.clear()
    }

    /**
     * Deletes [paths] unless a diary entry uses them. Runs in the app scope on IO, so it still finishes when
     * the screen (and this view model's scope) goes away.
     */
    private fun discardPhotoFiles(paths: List<String>) {
        if (paths.isEmpty()) return
        val savingMeal = saveMealJob // may still be making the meal's thumbnail from the first photo
        nutri.appScope.launch(Dispatchers.IO) {
            savingMeal?.join()
            paths.forEach { if (nutri.database.entryDao().countWithPhoto(it) == 0) File(it).delete() }
        }
    }

    companion object {
        private const val KEY_PHOTOS = "photos"

        /** Which matches belong to an item: the AI's name and English name (a pick keeps the AI's). */
        fun matchKey(item: EstimatedItem): String = (item.pick?.ai ?: item).let { "${it.name}\u0000${it.searchName}" }
    }
}
