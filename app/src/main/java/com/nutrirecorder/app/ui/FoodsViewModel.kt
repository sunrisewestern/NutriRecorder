package com.nutrirecorder.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.PortionUnit
import com.nutrirecorder.app.ai.AiService
import com.nutrirecorder.app.food.FoodHit
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.time.LocalDate

data class SourceState(val loading: Boolean = false, val results: List<FoodHit> = emptyList(), val error: String? = null)

data class SearchState(
    val query: String = "",
    val local: List<FoodEntity> = emptyList(),
    /** Bundled USDA foods, searched as you type. */
    val offline: List<FoodHit> = emptyList(),
    val off: SourceState = SourceState(),
    val usda: SourceState = SourceState(),
    /** The query the online results belong to; online search runs only on submit (rate limits). */
    val submitted: String = "",
)

/** Most photos one AI request takes (label or food/meal). */
const val MAX_AI_PHOTOS = 4

/** State of "fill in with AI" in the food and meal editors. */
sealed class AiHelpState {
    data object Idle : AiHelpState()
    data class Loading(val chars: Int = 0) : AiHelpState()
    data class Error(val message: String) : AiHelpState()
    /** [adjusted]: the AI changed the values that were in the editor (rather than filling in a blank food). */
    data class Food(val suggestion: com.nutrirecorder.app.ai.FoodSuggestion, val providerLabel: String, val adjusted: Boolean = false) : AiHelpState()
    /**
     * [base]: the ingredient list the AI was asked to update; the suggestion then replaces it (its items' `ref`
     * point into [base]). Null: the suggestion's ingredients are added.
     */
    data class Meal(val suggestion: com.nutrirecorder.app.ai.MealSuggestion, val providerLabel: String, val base: List<MealItemEntity>? = null) : AiHelpState()
}

/** Result of a barcode lookup. */
sealed class BarcodeResult {
    data class Found(val food: FoodEntity) : BarcodeResult()
    data class NotFound(val code: String) : BarcodeResult()
    data class Failed(val message: String) : BarcodeResult()
}

class FoodsViewModel(app: Application) : AndroidViewModel(app) {
    private val nutri = app as NutriApp
    private val repo get() = nutri.repository

    private val prefs = app.getSharedPreferences(LIBRARY_PREFS, android.content.Context.MODE_PRIVATE)
    private val _sort = MutableStateFlow(LibrarySort.decode(prefs.getString(KEY_SORT, null)))
    /** Order of My foods and My meals (kept across restarts). */
    val sort: StateFlow<LibrarySort> = _sort.asStateFlow()

    fun setSort(s: LibrarySort) {
        _sort.value = s
        prefs.edit().putString(KEY_SORT, s.encode()).apply()
    }

    /** In database order (Recently used); the library screens apply [sort]. */
    val foods: StateFlow<List<FoodEntity>> = repo.observeFoods().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val meals: StateFlow<List<MealWithItems>> = repo.observeMeals().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _search = MutableStateFlow(SearchState())
    val search: StateFlow<SearchState> = _search.asStateFlow()
    private var localJob: Job? = null
    private var onlineJobs: List<Job> = emptyList()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    fun setQuery(q: String) {
        _search.update { it.copy(query = q) }
        localJob?.cancel()
        localJob = viewModelScope.launch {
            val local = if (q.isBlank()) emptyList() else repo.searchFoods(q)
            _search.update { it.copy(local = local) }
            val offline = if (q.isBlank()) emptyList() else runCatching { nutri.usdaOffline.search(q) }.getOrDefault(emptyList())
            _search.update { it.copy(offline = offline) }
        }
    }

    /** Searches Open Food Facts and USDA in parallel; each shows its results as soon as it answers. */
    fun submitSearch() {
        val q = _search.value.query.trim()
        if (q.length < 2) return
        onlineJobs.forEach { it.cancel() }
        _search.update { it.copy(submitted = q, off = SourceState(loading = true), usda = SourceState(loading = true)) }
        onlineJobs = listOf(
            viewModelScope.launch {
                val r = runCatching { withTimeout(30_000) { nutri.openFoodFacts.search(q) } }
                _search.update { s -> if (s.submitted != q) s else s.copy(off = r.toState()) }
            },
            viewModelScope.launch {
                val r = runCatching { withTimeout(30_000) { nutri.usda.search(q) } }
                _search.update { s -> if (s.submitted != q) s else s.copy(usda = r.toState()) }
            },
        )
    }

    private fun Result<List<FoodHit>>.toState(): SourceState = fold(
        { SourceState(results = it) },
        { e -> SourceState(error = if (e is kotlinx.coroutines.TimeoutCancellationException) "Timed out" else e.message ?: "Search failed") },
    )

    /** Your own foods first (any saved food can carry a barcode), then Open Food Facts. */
    suspend fun lookupBarcode(code: String): BarcodeResult {
        repo.foodByBarcode(code)?.let { return BarcodeResult.Found(it) }
        return runCatching { nutri.openFoodFacts.barcode(code) }.fold(
            { hit -> if (hit != null) BarcodeResult.Found(repo.remember(hit.toEntity())) else BarcodeResult.NotFound(code) },
            { BarcodeResult.Failed(it.message ?: "Lookup failed") },
        )
    }

    fun logFood(day: LocalDate, slot: MealSlot, food: FoodEntity, amount: Double, unit: PortionUnit) = viewModelScope.launch {
        val stored = repo.remember(food)
        repo.log(day, slot, listOf(stored.toNewEntry(amount, unit)))
        _messages.tryEmit("Added ${food.name} to ${slot.label}")
    }

    fun logMeal(day: LocalDate, slot: MealSlot, meal: MealWithItems, servings: Double) = viewModelScope.launch {
        repo.log(day, slot, listOf(meal.toNewEntry(servings)))
        _messages.tryEmit("Added ${meal.meal.name} to ${slot.label}")
    }

    fun saveToLibrary(food: FoodEntity) = viewModelScope.launch {
        val stored = repo.remember(food)
        if (!stored.favorite) repo.saveFood(stored.copy(favorite = true), edited = false)
        _messages.tryEmit("Saved ${food.name} to My foods")
    }

    fun saveFood(food: FoodEntity, onSaved: (Long) -> Unit = {}) = viewModelScope.launch { onSaved(repo.saveFood(food)) }
    fun deleteFood(food: FoodEntity) = viewModelScope.launch { repo.deleteFood(food); _messages.tryEmit("Deleted ${food.name}") }
    fun toggleFavorite(food: FoodEntity) = viewModelScope.launch { repo.saveFood(food.copy(favorite = !food.favorite), edited = false) }

    suspend fun food(id: Long): FoodEntity? = repo.food(id)
    suspend fun meal(id: Long): MealWithItems? = repo.meal(id)

    fun saveMeal(meal: MealEntity, items: List<MealItemEntity>, onSaved: (Long) -> Unit = {}) = viewModelScope.launch {
        onSaved(repo.saveMeal(meal, items))
        _messages.tryEmit("Saved ${meal.name}")
    }

    fun deleteMeal(meal: MealEntity) = viewModelScope.launch { repo.deleteMeal(meal); _messages.tryEmit("Deleted ${meal.name}") }

    // ---- Meal editor draft: kept here so ingredients survive rotation ----
    val mealDraft = androidx.compose.runtime.mutableStateListOf<MealItemEntity>()
    private var draftKey: Long? = null

    /** Starts editing meal [mealId] (0 = new meal) unless that draft is already open. */
    fun openDraft(mealId: Long, items: List<MealItemEntity>) {
        if (draftKey == mealId) return
        draftKey = mealId
        mealDraft.clear()
        mealDraft.addAll(items)
    }

    fun closeDraft() { draftKey = null; mealDraft.clear() }

    // ---- AI help in the editors ----

    private val _aiHelp = MutableStateFlow<AiHelpState>(AiHelpState.Idle)
    val aiHelp: StateFlow<AiHelpState> = _aiHelp.asStateFlow()
    private var aiJob: Job? = null

    /**
     * Photos for one kind of AI request (downscaled copies in the cache), at most [MAX_AI_PHOTOS].
     * Copies are sent, so removing a photo while a request runs can't break it.
     */
    inner class AiPhotoSet(private val onError: (String) -> Unit) {
        private val _paths = MutableStateFlow<List<String>>(emptyList())
        val paths: StateFlow<List<String>> = _paths.asStateFlow()
        /** Photos still being downscaled (the request waits for them). Main thread only, like [jobs]. */
        private val _preparing = MutableStateFlow(0)
        val preparing: StateFlow<Int> = _preparing.asStateFlow()
        private val jobs = mutableSetOf<Job>()

        /** Adds the camera file or picked image [uri]; [captured] (the camera's full-size file) is deleted. */
        fun add(uri: android.net.Uri, captured: java.io.File?) {
            if (_paths.value.size + jobs.size >= MAX_AI_PHOTOS) { captured?.delete(); return }
            val app = getApplication<Application>()
            val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                val out = Photos.newTempFile(app)
                var kept = false
                try {
                    Photos.normalize(app, uri, out)
                    _paths.value = _paths.value + out.absolutePath
                    kept = true
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    onError(e.message ?: "Couldn't read the photo")
                } finally {
                    if (!kept) out.delete()
                    captured?.delete()
                    jobs -= coroutineContext[Job]!!
                    _preparing.value = jobs.size
                }
            }
            jobs += job
            _preparing.value = jobs.size
            job.start() // lazy, so it is in [jobs] before its body can finish
        }

        fun remove(path: String) {
            _paths.value = _paths.value - path
            java.io.File(path).delete()
        }

        /** Also stops photos still being prepared, so they can't reappear. */
        fun clear() {
            jobs.forEach { it.cancel() }
            jobs.clear()
            _preparing.value = 0
            _paths.value.forEach { java.io.File(it).delete() }
            _paths.value = emptyList()
        }

        /** Copies of the photos for one request (the caller deletes them). */
        suspend fun copies(): List<java.io.File> {
            val files = _paths.value.map { java.io.File(it) }
            files.filterNot { it.exists() }.takeIf { it.isNotEmpty() }?.let { gone ->
                _paths.value = _paths.value - gone.map { it.absolutePath }.toSet()
                throw com.nutrirecorder.app.ai.LlmException(
                    if (gone.size == 1) "A photo is no longer there. Take it again." else "${gone.size} photos are no longer there. Take them again.",
                )
            }
            val out = mutableListOf<java.io.File>()
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    files.forEach { f -> out += Photos.newTempFile(getApplication()).also { f.copyTo(it, overwrite = true) } }
                }
            } catch (e: Throwable) {
                out.forEach { it.delete() }
                throw e
            }
            return out
        }
    }

    /** Photos attached to "Fill in with AI" (the food, its package or its nutrition label). */
    val aiPhotos = AiPhotoSet { if (_aiHelp.value !is AiHelpState.Loading) _aiHelp.value = AiHelpState.Error(it) }

    private suspend fun <T> withCopies(set: AiPhotoSet, block: suspend (List<java.io.File>) -> T): T {
        val copies = set.copies()
        try { return block(copies) } finally { copies.forEach { it.delete() } }
    }

    /** Draws a picture for a food or meal and returns its thumbnail's path (in [Photos.thumbDir]). */
    suspend fun drawPicture(prompt: String): String {
        val bytes = nutri.ai.drawPicture(prompt)
        val ctx = getApplication<Application>()
        val tmp = Photos.newTempFile(ctx)
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { tmp.writeBytes(bytes) }
            return Photos.thumbnail(ctx, android.net.Uri.fromFile(tmp))
        } finally {
            tmp.delete()
        }
    }

    /** Sends one "fill in" request: with the attached photos to the image model, else as text. */
    private suspend fun describe(prompt: (photos: Int) -> String): AiService.Reply = withCopies(aiPhotos) { photos ->
        nutri.ai.complete(
            if (photos.isNotEmpty()) com.nutrirecorder.app.ai.AiTask.PHOTO else com.nutrirecorder.app.ai.AiTask.DESCRIBE,
            if (photos.isNotEmpty()) com.nutrirecorder.app.ai.NutritionAi.FOOD_PHOTO_SYSTEM else com.nutrirecorder.app.ai.NutritionAi.DESCRIBE_SYSTEM,
            prompt(photos.size),
            photos.map { com.nutrirecorder.app.ai.MediaPart("image/jpeg", it) },
        ) { _aiHelp.value = AiHelpState.Loading(it) }
    }

    /**
     * Asks for a food's values from [description] and/or the attached photos (a nutrition label is copied).
     * [current]: the values already in the editor, adjusted as [description] asks.
     */
    fun askFoodAi(description: String, per100g: Boolean, current: com.nutrirecorder.app.ai.FoodSuggestion? = null) = runAi {
        val reply = describe { photos -> com.nutrirecorder.app.ai.NutritionAi.foodPrompt(description, per100g, photos, current) }
        AiHelpState.Food(com.nutrirecorder.app.ai.NutritionAi.parseFood(reply.text, per100g), reply.providerLabel, adjusted = current != null)
    }

    /**
     * Asks for a meal's ingredients from [description] and/or the attached photos. With [current] ingredients
     * the answer is the whole updated list, replacing them.
     */
    fun askMealAi(description: String, servings: Double?, name: String = "", current: List<MealItemEntity> = emptyList()) = runAi {
        val base = current.toList().takeIf { it.isNotEmpty() }
        val now = base?.let { items ->
            com.nutrirecorder.app.ai.MealSuggestion(name, servings ?: 1.0, items.map { com.nutrirecorder.app.ai.EstimatedItem(it.name, it.grams, it.nutrients) }, "")
        }
        val reply = describe { photos -> com.nutrirecorder.app.ai.NutritionAi.mealPrompt(description, servings, photos, now) }
        AiHelpState.Meal(com.nutrirecorder.app.ai.NutritionAi.parseMeal(reply.text), reply.providerLabel, base)
    }

    private fun runAi(block: suspend () -> AiHelpState) {
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _aiHelp.value = AiHelpState.Loading()
            _aiHelp.value = runCatching { block() }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                AiHelpState.Error(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Cancels a running request or clears its result (call after applying it; an applied result also drops its photos). */
    fun resetAiHelp() {
        val applied = _aiHelp.value is AiHelpState.Food || _aiHelp.value is AiHelpState.Meal
        aiJob?.cancel()
        _aiHelp.value = AiHelpState.Idle
        if (applied) aiPhotos.clear()
    }

    /** Leaving an editor: stops any request and deletes the attached photos. */
    fun closeAiHelp() {
        resetAiHelp()
        aiPhotos.clear()
    }

    override fun onCleared() { aiPhotos.clear() }

    companion object {
        const val LIBRARY_PREFS = "library"
        const val KEY_SORT = "sort"
    }

    /** A blank custom food, optionally for a scanned barcode nobody knew. */
    fun newFood(barcode: String? = null) = FoodEntity(name = "", source = FoodSource.CUSTOM, barcode = barcode, nutrients = com.nutrirecorder.app.data.Nutrients())

    /** The food that has this barcode now, if any (to warn before moving it). */
    suspend fun foodWithBarcode(code: String): FoodEntity? = repo.foodByBarcode(code)

    /** Registers a scanned barcode on a saved food and returns the updated food (to log it); null if it was deleted. */
    suspend fun linkBarcode(food: FoodEntity, code: String): FoodEntity? {
        if (!repo.setBarcode(food.id, code)) return null
        _messages.tryEmit("Barcode $code now finds ${food.name}")
        return food.copy(barcode = code)
    }
}
