package com.nutrirecorder.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.data.DayTotal
import com.nutrirecorder.app.data.EntrySource
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.LogEntryEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.NewEntry
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.PortionUnit
import com.nutrirecorder.app.data.TargetEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Logging helpers shared by every screen that adds food to the diary. */
fun FoodEntity.toNewEntry(amount: Double, unit: PortionUnit): NewEntry = NewEntry(
    name = if (brand.isNotBlank()) "$name ($brand)" else name,
    nutrients = nutrientsFor(amount, unit),
    amountLabel = portionLabel(amount, unit),
    grams = gramsFor(amount, unit),
    source = EntrySource.FOOD,
    refId = id.takeIf { it != 0L },
)

fun MealWithItems.toNewEntry(servings: Double): NewEntry = NewEntry(
    name = meal.name,
    nutrients = perServing.scale(servings),
    amountLabel = if (servings == 1.0) "1 serving" else "${com.nutrirecorder.app.data.fmt(servings)} servings",
    grams = items.mapNotNull { it.grams }.takeIf { it.size == items.size && it.isNotEmpty() }?.sum()?.let { it / meal.servings.coerceAtLeast(0.01) * servings },
    source = EntrySource.MEAL,
    refId = meal.id,
)

@OptIn(ExperimentalCoroutinesApi::class)
class DiaryViewModel(app: Application) : AndroidViewModel(app) {
    private val nutri = app as NutriApp
    private val repo get() = nutri.repository
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val _day = MutableStateFlow(LocalDate.now())
    val day: StateFlow<LocalDate> = _day.asStateFlow()

    val entries: StateFlow<List<LogEntryEntity>> = _day.flatMapLatest { repo.observeDay(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val targets: StateFlow<List<TargetEntity>> = repo.observeTargets()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Active kcal burned on the selected day (Health Connect), null when unknown. */
    private val _burned = MutableStateFlow<Double?>(null)
    val burned: StateFlow<Double?> = _burned.asStateFlow()

    private val _trendDays = MutableStateFlow(7)
    val trendDays: StateFlow<Int> = _trendDays.asStateFlow()
    val trend: StateFlow<List<DayTotal>> = _trendDays.flatMapLatest { n ->
        val today = LocalDate.now()
        repo.observeTotals(today.minusDays(n - 1L), today)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    fun setDay(d: LocalDate) { _day.value = d; refreshBurned() }
    fun shiftDay(by: Long) = setDay(_day.value.plusDays(by))
    fun setTrendDays(n: Int) { _trendDays.value = n }

    fun refreshBurned() {
        viewModelScope.launch {
            val hc = nutri.healthConnect
            if (!hc.isAvailable) { _burned.value = null; return@launch }
            val d = _day.value
            val from = d.atStartOfDay(zone).toInstant()
            val end = minOf(d.plusDays(1).atStartOfDay(zone).toInstant(), Instant.now())
            _burned.value = if (end.isAfter(from)) hc.activeKcal(from, end, hc.grantedPermissions())?.takeIf { it > 0 } else null
        }
    }

    fun quickAdd(name: String, nutrients: Nutrients, slot: MealSlot) = log(slot, listOf(NewEntry(name.ifBlank { "Quick add" }, nutrients)))

    fun logFood(food: FoodEntity, amount: Double, unit: PortionUnit, slot: MealSlot) = viewModelScope.launch {
        val stored = repo.remember(food)
        repo.log(_day.value, slot, listOf(stored.toNewEntry(amount, unit)))
        _messages.tryEmit("Added ${food.name} to ${slot.label}")
    }

    fun logMeal(meal: MealWithItems, servings: Double, slot: MealSlot) = log(slot, listOf(meal.toNewEntry(servings)))

    private fun log(slot: MealSlot, items: List<NewEntry>) = viewModelScope.launch {
        repo.log(_day.value, slot, items)
        _messages.tryEmit(if (items.size == 1) "Added ${items[0].name} to ${slot.label}" else "Added ${items.size} items to ${slot.label}")
    }

    fun update(entry: LogEntryEntity) = viewModelScope.launch { repo.update(entry) }

    fun delete(entry: LogEntryEntity) = viewModelScope.launch {
        repo.delete(entry)
        _messages.tryEmit("Deleted ${entry.name}")
    }

    fun saveSlotAsMeal(slot: MealSlot, name: String) = viewModelScope.launch {
        val list = entries.value.filter { it.slot == slot }
        if (list.isEmpty()) return@launch
        repo.saveEntriesAsMeal(name, list)
        _messages.tryEmit("Saved \"${name.ifBlank { "My meal" }}\" to My meals")
    }

    /** Copies one slot of the shown day to today (e.g. "same breakfast as yesterday"). */
    fun copySlotToToday(slot: MealSlot) = viewModelScope.launch {
        val list = entries.value.filter { it.slot == slot }
        if (list.isEmpty()) return@launch
        repo.copy(list, LocalDate.now(), slot)
        _messages.tryEmit("Copied ${list.size} item(s) to today's ${slot.label.lowercase()}")
    }
}
