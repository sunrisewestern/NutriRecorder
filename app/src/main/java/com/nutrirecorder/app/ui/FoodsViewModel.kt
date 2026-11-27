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
    data class Loading(val chars: Int = 0) : AiHelpState()
    data class Error(val message: String) : AiHelpState()
    data class Food(val suggestion: com.nutrirecorder.app.ai.FoodSuggestion, val providerLabel: String) : AiHelpState()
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

    /** Asks the "Food & meal help" model for a food's values from [description]. */
    fun askFoodAi(description: String, per100g: Boolean) = runAi {
        val reply = nutri.ai.complete(
            com.nutrirecorder.app.ai.AiTask.DESCRIBE,
            com.nutrirecorder.app.ai.NutritionAi.DESCRIBE_SYSTEM,
            com.nutrirecorder.app.ai.NutritionAi.foodPrompt(description, per100g),
        ) { _aiHelp.value = AiHelpState.Loading(it) }
        AiHelpState.Food(com.nutrirecorder.app.ai.NutritionAi.parseFood(reply.text, per100g), reply.providerLabel)
    }

    /** Asks for a meal's ingredients from [description]. */
    fun askMealAi(description: String, servings: Double?) = runAi {
        val reply = nutri.ai.complete(
            com.nutrirecorder.app.ai.AiTask.DESCRIBE,
            com.nutrirecorder.app.ai.NutritionAi.DESCRIBE_SYSTEM,
            com.nutrirecorder.app.ai.NutritionAi.mealPrompt(description, servings),
        ) { _aiHelp.value = AiHelpState.Loading(it) }
        AiHelpState.Meal(com.nutrirecorder.app.ai.NutritionAi.parseMeal(reply.text), reply.providerLabel)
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

    /** Cancels a running request or clears its result (call after applying it). */
    fun resetAiHelp() { aiJob?.cancel(); _aiHelp.value = AiHelpState.Idle }

    /** A blank custom food, optionally for a scanned barcode nobody knew. */
    fun newFood(barcode: String? = null) = FoodEntity(name = "", source = FoodSource.CUSTOM, sourceId = barcode, nutrients = com.nutrirecorder.app.data.Nutrients())
}
