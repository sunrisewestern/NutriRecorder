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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import com.nutrirecorder.app.data.resolve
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

/** State of "adjust this day's targets with AI". */
sealed class DayAiUi {
    data object Idle : DayAiUi()
    data class Loading(val chars: Int = 0) : DayAiUi()
    /** [weeklyKcal]: the week's share in the plan the AI started from, saved with its numbers. */
    data class Result(val suggestion: com.nutrirecorder.app.ai.DailySuggestion, val provider: String, val weeklyKcal: Double = 0.0) : DayAiUi()
    data class Error(val message: String) : DayAiUi()
}

/** A snackbar message; [undo] adds an Undo button for a few seconds. */
data class DiaryMessage(val text: String, val undo: (() -> Unit)? = null)

@OptIn(ExperimentalCoroutinesApi::class)
class DiaryViewModel(app: Application) : AndroidViewModel(app) {
    private val nutri = app as NutriApp
    private val repo get() = nutri.repository
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val _day = MutableStateFlow(LocalDate.now())
    val day: StateFlow<LocalDate> = _day.asStateFlow()

    val entries: StateFlow<List<LogEntryEntity>> = _day.flatMapLatest { repo.observeDay(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Thumbnails of library foods and meals, shown next to the entries logged from them. */
    val libraryThumbs: StateFlow<com.nutrirecorder.app.data.LibraryThumbs> = repo.observeLibraryThumbs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.nutrirecorder.app.data.LibraryThumbs())

    val targets: StateFlow<List<TargetEntity>> = repo.observeTargets()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Targets set for single days (AI adjustments or your own), by epoch day. */
    val dayTargets: StateFlow<Map<Long, com.nutrirecorder.app.data.DayTargetEntity>> = repo.observeDayTargets()
        .map { list -> list.associateBy { it.epochDay } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** The first day of the week (Profile, Monday by default): the calendar's first column and the weekly budget's first day. */
    val weekStart: StateFlow<java.time.DayOfWeek> = repo.observeWeeklySettings()
        .map { it.weekStart }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), java.time.DayOfWeek.MONDAY)

    /** The weekly budget for the shown day; null when it's off or there are no targets. */
    val weekly: StateFlow<com.nutrirecorder.app.data.WeeklyBudget?> = _day.flatMapLatest { repo.observeWeeklyBudget(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Counts [date] in (or leaves it out of) the weekly budget; null goes back to automatic. */
    fun setDayCount(date: LocalDate, status: com.nutrirecorder.app.data.DayCount?) {
        viewModelScope.launch { repo.setDayCount(date, status) }
    }

    private val _dayAi = MutableStateFlow<DayAiUi>(DayAiUi.Idle)
    val dayAi: StateFlow<DayAiUi> = _dayAi.asStateFlow()
    private var dayAiJob: kotlinx.coroutines.Job? = null

    /** Active kcal burned on the selected day (Health Connect), null when unknown. */
    private val _burned = MutableStateFlow<Double?>(null)
    val burned: StateFlow<Double?> = _burned.asStateFlow()

    private val _trendDays = MutableStateFlow(7)
    val trendDays: StateFlow<Int> = _trendDays.asStateFlow()
    val trend: StateFlow<List<DayTotal>> = _trendDays.flatMapLatest { n ->
        val today = LocalDate.now()
        repo.observeTotals(today.minusDays(n - 1L), today)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The last day of the weight card's window, moved on each time Trends opens (the app can stay open past midnight). */
    private val _bodyToday = MutableStateFlow(LocalDate.now())

    /** Weigh-ins and diary totals for the Trends weight card (the last [BODY_WINDOW_DAYS] days). */
    val bodyWindow: StateFlow<List<com.nutrirecorder.app.data.BodyMeasurementEntity>> = _bodyToday
        .flatMapLatest { t -> repo.observeBody(t.minusDays(BODY_WINDOW_DAYS - 1L), t) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val checkTotals: StateFlow<List<DayTotal>> = _bodyToday
        .flatMapLatest { t -> repo.observeTotals(t.minusDays(BODY_WINDOW_DAYS - 1L), t) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** State of reading weight from the health apps, and the profile's planned weekly change. */
    data class BodySyncUi(val running: Boolean = false, val note: String? = null, val plannedKgPerWeek: Double? = null)
    private val _bodySync = MutableStateFlow(BodySyncUi())
    val bodySync: StateFlow<BodySyncUi> = _bodySync.asStateFlow()
    private var bodyJob: kotlinx.coroutines.Job? = null

    /** Reads new weigh-ins (at most every few minutes unless [force]) and refreshes the window and the goal. */
    fun syncBody(force: Boolean) {
        _bodyToday.value = LocalDate.now()
        if (bodyJob?.isActive == true) return
        bodyJob = viewModelScope.launch {
            val profile = nutri.profileStore.load()
            val planned = com.nutrirecorder.app.data.BodyTrend.plannedKgPerWeek(profile.goal, profile.rateKgPerWeek)
            _bodySync.value = _bodySync.value.copy(running = true, plannedKgPerWeek = planned)
            val note = try {
                val result = nutri.bodySync.run(force)
                when {
                    !nutri.prefs.useHealthConnect && !nutri.prefs.useSamsung -> "Switch on Health Connect or Samsung Health in Profile to see your weight here."
                    result == null -> _bodySync.value.note
                    result.problems.isNotEmpty() -> result.problems.joinToString("\n")
                    result.total == 0 -> "No weigh-ins found in Health Connect or Samsung Health."
                    else -> null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't read weight: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                _bodySync.value = _bodySync.value.copy(running = false)
            }
            _bodySync.value = BodySyncUi(running = false, note = note, plannedKgPerWeek = planned)
        }
    }

    private val _messages = MutableSharedFlow<DiaryMessage>(extraBufferCapacity = 4)
    val messages: SharedFlow<DiaryMessage> = _messages
    private fun say(text: String) = _messages.tryEmit(DiaryMessage(text))

    /** Ids of the entries picked in selection mode (long-press an entry). Only on the shown day. */
    private val _selection = MutableStateFlow<Set<Long>>(emptySet())
    val selection: StateFlow<Set<Long>> = _selection.asStateFlow()

    fun toggleSelected(id: Long) { _selection.value = _selection.value.let { if (id in it) it - id else it + id } }
    fun select(ids: Collection<Long>) { _selection.value = _selection.value + ids }
    fun clearSelection() { _selection.value = emptySet() }
    private fun selectedEntries(): List<LogEntryEntity> = _selection.value.let { sel -> entries.value.filter { it.id in sel } }

    /** Month shown in the Trends calendar. */
    private val _calendarMonth = MutableStateFlow(java.time.YearMonth.now())
    val calendarMonth: StateFlow<java.time.YearMonth> = _calendarMonth.asStateFlow()
    val calendarTotals: StateFlow<List<DayTotal>> = _calendarMonth.flatMapLatest { m -> repo.observeTotals(m.atDay(1), m.atEndOfMonth()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun shiftCalendarMonth(by: Long) {
        val next = _calendarMonth.value.plusMonths(by)
        if (next <= java.time.YearMonth.now()) _calendarMonth.value = next
    }

    fun setDay(d: LocalDate) { _day.value = d; clearSelection(); refreshBurned() }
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
        say("Added ${food.name} to ${slot.label}")
    }

    fun logMeal(meal: MealWithItems, servings: Double, slot: MealSlot) = log(slot, listOf(meal.toNewEntry(servings)))

    private fun log(slot: MealSlot, items: List<NewEntry>) = viewModelScope.launch {
        repo.log(_day.value, slot, items)
        say(if (items.size == 1) "Added ${items[0].name} to ${slot.label}" else "Added ${items.size} items to ${slot.label}")
    }

    fun update(entry: LogEntryEntity) = viewModelScope.launch { repo.update(entry) }

    fun delete(entry: LogEntryEntity) = deleteEntries(listOf(entry))

    fun deleteSelected() { deleteEntries(selectedEntries()); clearSelection() }

    /** Deletes entries with a short undo; their photos are removed only once the undo has expired. */
    fun deleteEntries(list: List<LogEntryEntity>) = viewModelScope.launch {
        val removed = repo.deleteAll(list)
        if (removed.isEmpty()) return@launch
        val purge = viewModelScope.launch { delay(UNDO_WINDOW_MS); repo.purgePhotos(removed) }
        offerUndo(if (removed.size == 1) "Deleted ${removed[0].name}" else "Deleted ${removed.size} items") {
            purge.cancel()
            repo.restore(removed)
        }
    }

    /** Moves the selected entries to [day] / [slot] (null keeps each entry's meal). */
    fun moveSelected(day: LocalDate, slot: MealSlot?) {
        val list = selectedEntries()
        clearSelection()
        viewModelScope.launch {
            val before = repo.move(list, day, slot)
            if (before.isEmpty()) { say("Nothing to move: already there"); return@launch }
            offerUndo("Moved ${countLabel(before.size)} to ${placeLabel(day, slot)}") { repo.restorePlacement(before) }
        }
    }

    /** Copies the selected entries to [day] / [slot] (null keeps each entry's meal). */
    fun copySelected(day: LocalDate, slot: MealSlot?) {
        val list = selectedEntries()
        clearSelection()
        copyEntries(list, day, slot)
    }

    /** Copies entries (from any day) to [day] / [slot] as new entries, with an undo. */
    fun copyEntries(list: List<LogEntryEntity>, day: LocalDate, slot: MealSlot?) = viewModelScope.launch {
        if (list.isEmpty()) return@launch
        val ids = repo.copy(list, day, slot)
        offerUndo("Copied ${countLabel(ids.size)} to ${placeLabel(day, slot)}") { repo.deleteAll(repo.entriesByIds(ids)) }
    }

    fun saveSelectedAsMeal(name: String) {
        val list = selectedEntries()
        clearSelection()
        viewModelScope.launch {
            if (list.isEmpty()) return@launch
            repo.saveEntriesAsMeal(name, list)
            say("Saved \"${name.ifBlank { "My meal" }}\" to My meals")
        }
    }

    fun saveSlotAsMeal(slot: MealSlot, name: String) = viewModelScope.launch {
        val list = entries.value.filter { it.slot == slot }
        if (list.isEmpty()) return@launch
        repo.saveEntriesAsMeal(name, list)
        say("Saved \"${name.ifBlank { "My meal" }}\" to My meals")
    }

    /** Copies one slot of the shown day to today (e.g. "same breakfast as yesterday"). */
    fun copySlotToToday(slot: MealSlot) = copyEntries(entries.value.filter { it.slot == slot }, LocalDate.now(), slot)

    /** Everything logged on [day], for picking what to copy from another day. */
    suspend fun entriesOn(day: LocalDate): List<LogEntryEntity> = repo.entriesBetween(day, day)

    // ---- This day's targets ----

    /** Asks the "Daily adjustment" model for a minor change to the shown day's targets. */
    fun askDayAi(note: String) {
        val day = _day.value
        val resolved = targets.value.resolve(day) ?: run { say("Set your daily targets in Profile first"); return }
        dayAiJob?.cancel()
        dayAiJob = viewModelScope.launch {
            _dayAi.value = DayAiUi.Loading()
            // With the weekly budget on, the AI starts from the plan plus the week's share and sees the week.
            val week = runCatching { repo.weeklyBudgetFor(day) }.getOrNull()
            val planned = week?.weeklyPlan ?: resolved.planned(day)
            val eaten = Nutrients.sum(entries.value.map { it.nutrients })
            val training = runCatching { nutri.training.summary(10) }.getOrNull()?.toText().orEmpty()
            val burnedText = _burned.value?.let { "\nActive energy burned that day so far (Health Connect): ${it.toInt()} kcal." }.orEmpty()
            val tomorrow = targets.value.resolve(day.plusDays(1))
            val dayText = buildString {
                append(day.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM yyyy")))
                append(if (day == LocalDate.now()) " (today, it is ${java.time.LocalTime.now().withSecond(0).withNano(0)} now)" else "")
                tomorrow?.label(day.plusDays(1))?.let { append(".\nThe next day: $it") }
            }
            val planText = "${planned.kcal.toInt()} kcal, protein ${planned.protein.toInt()} g, carbs ${planned.carbs.toInt()} g, fat ${planned.fat.toInt()} g" +
                (planned.fiber?.let { ", fibre ${it.toInt()} g" } ?: "") + (planned.label(day)?.let { " ($it)" } ?: "")
            val eatenText = if (entries.value.isEmpty()) "" else
                "${eaten.kcal.toInt()} kcal, protein ${eaten.protein.toInt()} g, carbs ${eaten.carbs.toInt()} g, fat ${eaten.fat.toInt()} g (${entries.value.size} entries)"
            runCatching {
                val reply = nutri.ai.complete(
                    com.nutrirecorder.app.ai.AiTask.DAILY,
                    com.nutrirecorder.app.ai.NutritionAi.DAILY_SYSTEM,
                    com.nutrirecorder.app.ai.NutritionAi.dailyPrompt(dayText, planText, eatenText, training + burnedText, ProfileViewModel.profileText(nutri.profileStore.load()), note, week?.describe().orEmpty()),
                ) { _dayAi.value = DayAiUi.Loading(it) }
                val plan = Nutrients(planned.kcal, planned.protein, planned.carbs, planned.fat, planned.fiber)
                DayAiUi.Result(com.nutrirecorder.app.ai.NutritionAi.parseDaily(reply.text, plan), reply.providerLabel, week?.share ?: 0.0)
            }.onSuccess { _dayAi.value = it }
                .onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _dayAi.value = DayAiUi.Error(e.message ?: e.javaClass.simpleName)
                }
        }
    }

    fun dismissDayAi() { dayAiJob?.cancel(); _dayAi.value = DayAiUi.Idle }

    /**
     * Sets the shown day's own targets (from the AI or typed in). [weeklyKcal] is the week's share
     * in the numbers they started from: with the budget on, the day swaps it for the week's current
     * share, so it keeps following the week.
     */
    fun setDayTarget(kcal: Double, protein: Double, carbs: Double, fat: Double, fiber: Double?, source: com.nutrirecorder.app.data.TargetSource, note: String, weeklyKcal: Double = 0.0) {
        val day = _day.value
        viewModelScope.launch {
            repo.setDayTarget(com.nutrirecorder.app.data.DayTargetEntity(day.toEpochDay(), kcal, protein, carbs, fat, fiber, source, note, weeklyKcal = weeklyKcal))
            _dayAi.value = DayAiUi.Idle
            val week = runCatching { repo.weeklyBudgetFor(day) }.getOrNull()
            val counts = week != null && day >= LocalDate.now() && week.days.none { it.date == day && it.status == com.nutrirecorder.app.data.DayCount.LEFT_OUT }
            val title = dayTitle(day, LocalDate.now()).lowercase()
            say(
                when {
                    !counts -> "Targets changed for $title only"
                    week!!.daysLeft == 1 && day == LocalDate.now() -> "Targets changed for $title; on the week's last day the budget takes the change back"
                    else -> "Targets changed for $title; the week gives the change back"
                },
            )
        }
    }

    /** Puts the shown day back on the plan. */
    fun clearDayTarget() {
        val day = _day.value
        viewModelScope.launch { repo.clearDayTarget(day); say("Back to the plan for ${dayTitle(day, LocalDate.now()).lowercase()}") }
    }

    /** Undo runs only once, and only while its snackbar is showing (see AppRoot). */
    private fun offerUndo(text: String, undo: suspend () -> Unit) {
        var used = false
        _messages.tryEmit(
            DiaryMessage(text) {
                if (!used) {
                    used = true
                    viewModelScope.launch { undo(); say("Undone") }
                }
            },
        )
    }

    private fun countLabel(n: Int) = if (n == 1) "1 item" else "$n items"

    private fun placeLabel(day: LocalDate, slot: MealSlot?): String {
        val d = dayTitle(day, LocalDate.now()).let { if (it == "Today" || it == "Yesterday" || it == "Tomorrow") it.lowercase() else it }
        return if (slot == null) d else "$d, ${slot.label.lowercase()}"
    }

    companion object {
        /** A little longer than the snackbar is shown, so an Undo tapped at the last moment still finds the photos. */
        const val UNDO_WINDOW_MS = 15_000L
    }
}
