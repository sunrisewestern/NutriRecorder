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

/** State of "fill in with AI" in the food and meal editors. */
sealed class AiHelpState {
    data object Idle : AiHelpState()
    /** [fromLabel]: the request reads a nutrition-label photo (shown on the label card, not the text card). */
    data class Loading(val chars: Int = 0, val fromLabel: Boolean = false) : AiHelpState()
    data class Error(val message: String, val fromLabel: Boolean = false) : AiHelpState()
    data class Food(val suggestion: com.nutrirecorder.app.ai.FoodSuggestion, val providerLabel: String, val fromLabel: Boolean = false) : AiHelpState()
    data class Meal(val suggestion: com.nutrirecorder.app.ai.MealSuggestion, val providerLabel: String) : AiHelpState()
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

    /** Your own foods first (a custom food can carry a barcode), then Open Food Facts. */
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
        if (!stored.favorite) repo.saveFood(stored.copy(favorite = true))
        _messages.tryEmit("Saved ${food.name} to My foods")
    }

    fun saveFood(food: FoodEntity, onSaved: (Long) -> Unit = {}) = viewModelScope.launch { onSaved(repo.saveFood(food)) }
    fun deleteFood(food: FoodEntity) = viewModelScope.launch { repo.deleteFood(food); _messages.tryEmit("Deleted ${food.name}") }
    fun toggleFavorite(food: FoodEntity) = viewModelScope.launch { repo.saveFood(food.copy(favorite = !food.favorite)) }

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
     * Photo attached to "Fill in with AI" (a downscaled copy in the cache). With one, the request goes to
     * the image model ("Food photo" task) instead of the "Food & meal help" one.
     */
    private val _aiPhoto = MutableStateFlow<String?>(null)
    val aiPhoto: StateFlow<String?> = _aiPhoto.asStateFlow()
    /** True while a new photo is being downscaled ("Fill in" waits for it). */
    private val _aiPhotoLoading = MutableStateFlow(false)
    val aiPhotoLoading: StateFlow<Boolean> = _aiPhotoLoading.asStateFlow()
    private var attachJob: Job? = null

    /** Attaches the camera file or picked image [uri]; [captured] (the camera's full-size file) is deleted. */
    fun attachAiPhoto(uri: android.net.Uri, captured: java.io.File?) {
        attachJob?.cancel()
        _aiPhotoLoading.value = true
        attachJob = viewModelScope.launch {
            val app = getApplication<Application>()
            val out = Photos.newTempFile(app)
            var kept = false
            try {
                Photos.normalize(app, uri, out)
                dropAiPhotoFile()
                _aiPhoto.value = out.absolutePath
                kept = true
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (_aiHelp.value !is AiHelpState.Loading) _aiHelp.value = AiHelpState.Error(e.message ?: "Couldn't read the photo")
            } finally {
                if (!kept) out.delete()
                captured?.delete()
                _aiPhotoLoading.value = false
            }
        }
    }

    /** "Remove": also stops a photo still being prepared, so it can't reappear. */
    fun clearAiPhoto() {
        attachJob?.cancel()
        _aiPhotoLoading.value = false
        dropAiPhotoFile()
    }

    private fun dropAiPhotoFile() {
        _aiPhoto.value?.let { java.io.File(it).delete() }
        _aiPhoto.value = null
    }

    /**
     * Sends one "fill in" request: with the attached photo to the image model, else as text. The photo is
     * sent from a copy, so removing or replacing it meanwhile can't break the request.
     */
    private suspend fun describe(prompt: (photo: Boolean) -> String): AiService.Reply {
        val attached = _aiPhoto.value?.let { java.io.File(it) }
        if (attached != null && !attached.exists()) {
            dropAiPhotoFile()
            throw com.nutrirecorder.app.ai.LlmException("The photo is no longer there. Take it again.")
        }
        val copy = attached?.let { a ->
            Photos.newTempFile(getApplication()).also { c ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { a.copyTo(c, overwrite = true) }
            }
        }
        try {
            return nutri.ai.complete(
                if (copy != null) com.nutrirecorder.app.ai.AiTask.PHOTO else com.nutrirecorder.app.ai.AiTask.DESCRIBE,
                if (copy != null) com.nutrirecorder.app.ai.NutritionAi.PHOTO_SYSTEM else com.nutrirecorder.app.ai.NutritionAi.DESCRIBE_SYSTEM,
                prompt(copy != null),
                listOfNotNull(copy?.let { com.nutrirecorder.app.ai.MediaPart("image/jpeg", it) }),
            ) { _aiHelp.value = AiHelpState.Loading(it) }
        } finally {
            copy?.delete()
        }
    }

    /** Asks for a food's values from [description] and/or the attached photo. */
    fun askFoodAi(description: String, per100g: Boolean) = runAi {
        val reply = describe { photo -> com.nutrirecorder.app.ai.NutritionAi.foodPrompt(description, per100g, photo) }
        AiHelpState.Food(com.nutrirecorder.app.ai.NutritionAi.parseFood(reply.text, per100g), reply.providerLabel)
    }

    /** Asks for a meal's ingredients from [description] and/or the attached photo. */
    fun askMealAi(description: String, servings: Double?) = runAi {
        val reply = describe { photo -> com.nutrirecorder.app.ai.NutritionAi.mealPrompt(description, servings, photo) }
        AiHelpState.Meal(com.nutrirecorder.app.ai.NutritionAi.parseMeal(reply.text), reply.providerLabel)
    }

    /**
     * Reads a nutrition-label photo with the image model ("Food photo" task). [uri] is the camera file or a
     * picked image; [captured] (the camera's full-size file) is deleted once read. The downscaled copy sent to
     * the AI is never kept.
     */
    fun readLabel(uri: android.net.Uri, captured: java.io.File?, hint: String) = runAi(fromLabel = true) {
        val app = getApplication<Application>()
        val image = Photos.newTempFile(app)
        try {
            try {
                Photos.normalize(app, uri, image)
            } finally {
                captured?.delete()
            }
            val reply = nutri.ai.complete(
                com.nutrirecorder.app.ai.AiTask.PHOTO,
                com.nutrirecorder.app.ai.NutritionAi.LABEL_SYSTEM,
                com.nutrirecorder.app.ai.NutritionAi.labelPrompt(hint),
                listOf(com.nutrirecorder.app.ai.MediaPart("image/jpeg", image)),
            ) { _aiHelp.value = AiHelpState.Loading(it, fromLabel = true) }
            AiHelpState.Food(com.nutrirecorder.app.ai.NutritionAi.parseLabel(reply.text), reply.providerLabel, fromLabel = true)
        } finally {
            image.delete()
        }
    }

    private fun runAi(fromLabel: Boolean = false, block: suspend () -> AiHelpState) {
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _aiHelp.value = AiHelpState.Loading(fromLabel = fromLabel)
            _aiHelp.value = runCatching { block() }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                AiHelpState.Error(e.message ?: e.javaClass.simpleName, fromLabel)
            }
        }
    }

    /** Cancels a running request or clears its result (call after applying it; an applied result also drops its photo). */
    fun resetAiHelp() {
        // A label reading has its own photo; the attached one belongs to "Fill in with AI".
        val applied = _aiHelp.value.let { (it is AiHelpState.Food && !it.fromLabel) || it is AiHelpState.Meal }
        aiJob?.cancel()
        _aiHelp.value = AiHelpState.Idle
        if (applied) clearAiPhoto()
    }

    /** Leaving an editor: stops any request and deletes the attached photo. */
    fun closeAiHelp() {
        resetAiHelp()
        clearAiPhoto()
    }

    override fun onCleared() { dropAiPhotoFile() }

    /** A blank custom food, optionally for a scanned barcode nobody knew. */
    fun newFood(barcode: String? = null) = FoodEntity(name = "", source = FoodSource.CUSTOM, sourceId = barcode, nutrients = com.nutrirecorder.app.data.Nutrients())
}
