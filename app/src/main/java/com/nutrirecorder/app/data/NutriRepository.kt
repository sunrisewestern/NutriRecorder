package com.nutrirecorder.app.data

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Something to log: what, how much, and its nutrients for that amount. */
data class NewEntry(
    val name: String,
    val nutrients: Nutrients,
    val amountLabel: String = "",
    val grams: Double? = null,
    val source: EntrySource = EntrySource.QUICK,
    val refId: Long? = null,
    val photoPath: String? = null,
)

/**
 * All reads and writes of the diary, foods, meals and targets. [onDiaryChanged] runs after every
 * diary change (the app uses it to push to Health Connect when auto-sync is on).
 */
class NutriRepository(
    private val db: NutriDatabase,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    var onDiaryChanged: suspend () -> Unit = {},
    /** The weekly budget settings, now and as they change. */
    private val weekly: Flow<WeeklySettings> = flowOf(WeeklySettings()),
) {
    private val entries = db.entryDao()
    private val outbox = db.outboxDao()
    private val foods = db.foodDao()
    private val meals = db.mealDao()
    private val targets = db.targetDao()
    private val dayTargets = db.dayTargetDao()
    private val dayStatus = db.dayStatusDao()
    private val body = db.bodyDao()

    // ---- Body measurements (copied from Health Connect / Samsung Health by BodySync) ----

    fun observeBody(from: LocalDate, to: LocalDate): Flow<List<BodyMeasurementEntity>> = body.observeRange(from.toEpochDay(), to.toEpochDay())
    suspend fun body(from: LocalDate, to: LocalDate): List<BodyMeasurementEntity> = body.range(from.toEpochDay(), to.toEpochDay())
    suspend fun replaceBody(idPrefix: String, since: Long, until: Long, readings: List<BodyMeasurementEntity>) = body.replace(idPrefix, since, until, readings)
    suspend fun clearBody(source: BodySource) = body.clear(source)

    /** Weekly intake against weight and body composition for the AI, or null without weigh-ins. */
    suspend fun bodyHistory(plannedKgPerWeek: Double?, weeks: Int = 8): String? {
        val today = LocalDate.now(zone())
        val from = today.minusWeeks(weeks.toLong())
        return BodyTrend.describe(
            BodyTrend.daily(body(from, today)), totals(from, today), targets.all(), dayTargets.all().associateBy { it.epochDay },
            today, plannedKgPerWeek, weeks,
        )
    }

    // ---- Diary ----

    fun observeDay(day: LocalDate): Flow<List<LogEntryEntity>> = entries.observeDay(day.toEpochDay())
    fun observeTotals(from: LocalDate, to: LocalDate): Flow<List<DayTotal>> = entries.observeTotals(from.toEpochDay(), to.toEpochDay())
    suspend fun totals(from: LocalDate, to: LocalDate): List<DayTotal> = entries.totals(from.toEpochDay(), to.toEpochDay())
    suspend fun entriesBetween(from: LocalDate, to: LocalDate) = entries.between(from.toEpochDay(), to.toEpochDay())
    fun observeUnsynced(): Flow<Int> = combine(entries.observeUnsyncedCount(), outbox.observeCount()) { a, b -> a + b }

    suspend fun log(day: LocalDate, slot: MealSlot, items: List<NewEntry>): List<Long> {
        if (items.isEmpty()) return emptyList()
        val z = zone()
        val at = LogEntryEntity.timeFor(day, slot, z)
        val offset = z.rules.getOffset(at).totalSeconds
        val now = System.currentTimeMillis()
        val rows = items.mapIndexed { i, it ->
            LogEntryEntity(
                epochDay = day.toEpochDay(),
                slot = slot,
                // Keep the order of a batch (e.g. a photo's items) stable.
                loggedAt = at.toEpochMilli() + i,
                zoneOffsetSec = offset,
                name = it.name.trim().ifBlank { "Food" },
                amountLabel = it.amountLabel,
                grams = it.grams,
                nutrients = it.nutrients.sanitized(),
                source = it.source,
                refId = it.refId,
                photoPath = it.photoPath,
                version = now,
            )
        }
        val ids = entries.insertAll(rows)
        items.mapNotNull { it.refId?.let { id -> it.source to id } }.distinct().forEach { (src, id) ->
            when (src) {
                EntrySource.FOOD -> foods.markUsed(id)
                EntrySource.MEAL -> meals.markUsed(id)
                else -> Unit
            }
        }
        onDiaryChanged()
        return ids
    }

    /**
     * Saves an edited entry. Moving it to another day or slot moves its time too, so Health Connect
     * files it under the same day as the diary.
     */
    suspend fun update(edited: LogEntryEntity) {
        // Read and write in one transaction so a sync finishing in between can't be overwritten.
        val changed = db.withTransaction {
            val old = entries.byId(edited.id) ?: return@withTransaction false
            val moved = old.epochDay != edited.epochDay || old.slot != edited.slot
            val z = zone()
            val at = if (moved) LogEntryEntity.timeFor(edited.date, edited.slot, z).toEpochMilli() else old.loggedAt
            entries.update(
                edited.copy(
                    loggedAt = at,
                    zoneOffsetSec = if (moved) z.rules.getOffset(java.time.Instant.ofEpochMilli(at)).totalSeconds else old.zoneOffsetSec,
                    nutrients = edited.nutrients.sanitized(),
                    hcClientId = old.hcClientId,
                    hcSyncedVersion = old.hcSyncedVersion,
                    version = LogEntryEntity.nextVersion(old.version),
                ),
            )
            true
        }
        if (changed) onDiaryChanged()
    }

    /** Deletes one entry and, when nothing else uses it, its photo. */
    suspend fun delete(entry: LogEntryEntity) = purgePhotos(deleteAll(listOf(entry)))

    /**
     * Deletes entries and returns them as they were, for [restore]. Photos stay on disk so an undo
     * can bring them back; call [purgePhotos] once the undo is no longer offered.
     */
    suspend fun deleteAll(list: List<LogEntryEntity>): List<LogEntryEntity> {
        if (list.isEmpty()) return emptyList()
        val removed = db.withTransaction {
            list.mapNotNull { e ->
                val current = entries.byId(e.id) ?: return@mapNotNull null
                // Always queue the Health Connect delete: a sync may be writing this entry right now even
                // if it wasn't synced before. Deleting an id Health Connect doesn't have is harmless.
                outbox.queue(HcPendingDelete(current.hcClientId))
                entries.delete(current)
                current
            }
        }
        if (removed.isNotEmpty()) onDiaryChanged()
        return removed
    }

    /** Deletes the photo files of [removed] entries that no remaining entry uses. */
    suspend fun purgePhotos(removed: List<LogEntryEntity>) {
        val paths = removed.mapNotNull { it.photoPath }.distinct()
        if (paths.isEmpty()) return
        withContext(Dispatchers.IO) { paths.forEach { if (entries.countWithPhoto(it) == 0) File(it).delete() } }
    }

    /**
     * Puts deleted entries back (undo). They keep their ids and Health Connect record ids; the queued
     * Health Connect delete is dropped and the version goes up, so the next sync writes them again
     * even if the delete already reached Health Connect.
     */
    suspend fun restore(removed: List<LogEntryEntity>) {
        if (removed.isEmpty()) return
        db.withTransaction {
            outbox.clear(removed.map { it.hcClientId })
            removed.forEach { e -> if (entries.byId(e.id) == null) entries.insert(e.copy(version = LogEntryEntity.nextVersion(e.version))) }
        }
        onDiaryChanged()
    }

    /**
     * Moves entries to [day] and [slot] (null keeps each entry's own slot). Returns the entries as
     * they were before, for [restorePlacement].
     */
    suspend fun move(list: List<LogEntryEntity>, day: LocalDate, slot: MealSlot?): List<LogEntryEntity> {
        val z = zone()
        val before = db.withTransaction {
            list.mapNotNull { e ->
                val old = entries.byId(e.id) ?: return@mapNotNull null
                val toSlot = slot ?: old.slot
                if (old.epochDay == day.toEpochDay() && old.slot == toSlot) return@mapNotNull null
                val at = LogEntryEntity.timeFor(day, toSlot, z).toEpochMilli()
                entries.update(
                    old.copy(
                        epochDay = day.toEpochDay(), slot = toSlot, loggedAt = at,
                        zoneOffsetSec = z.rules.getOffset(java.time.Instant.ofEpochMilli(at)).totalSeconds,
                        version = LogEntryEntity.nextVersion(old.version),
                    ),
                )
                old
            }
        }
        if (before.isNotEmpty()) onDiaryChanged()
        return before
    }

    /** Undoes [move]: puts entries back on their old day, slot and time. */
    suspend fun restorePlacement(before: List<LogEntryEntity>) {
        if (before.isEmpty()) return
        db.withTransaction {
            before.forEach { prev ->
                val cur = entries.byId(prev.id) ?: return@forEach
                entries.update(
                    cur.copy(
                        epochDay = prev.epochDay, slot = prev.slot, loggedAt = prev.loggedAt, zoneOffsetSec = prev.zoneOffsetSec,
                        version = LogEntryEntity.nextVersion(cur.version),
                    ),
                )
            }
        }
        onDiaryChanged()
    }

    /**
     * Copies entries (e.g. yesterday's breakfast) to [day] as new entries, into [slot] or, when it is
     * null, each into its own slot. Returns the new entry ids.
     */
    suspend fun copy(list: List<LogEntryEntity>, day: LocalDate, slot: MealSlot?): List<Long> {
        val groups = if (slot != null) mapOf(slot to list) else list.groupBy { it.slot }
        return groups.flatMap { (s, items) ->
            log(day, s, items.map { NewEntry(it.name, it.nutrients, it.amountLabel, it.grams, it.source, it.refId, it.photoPath) })
        }
    }

    suspend fun entriesByIds(ids: Collection<Long>): List<LogEntryEntity> = ids.mapNotNull { entries.byId(it) }

    /**
     * Deletes photo files in [dir] that no entry uses and that are older than [minAgeMs] (left over
     * when the app closed while an undo was still offered, or a photo was never logged).
     */
    suspend fun purgeOrphanPhotos(dir: File, minAgeMs: Long = 24 * 3600_000L) = withContext(Dispatchers.IO) {
        val used = entries.photoPaths().toSet()
        val cutoff = System.currentTimeMillis() - minAgeMs
        dir.listFiles()?.filter { it.isFile && it.absolutePath !in used && it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    /** Thumbnail files in [dir] that no food or meal uses any more, older than [minAgeMs] (replaced, removed or never saved). */
    suspend fun purgeOrphanThumbs(dir: File, minAgeMs: Long = 24 * 3600_000L) = withContext(Dispatchers.IO) {
        val used = (foods.photoPaths() + meals.photoPaths()).toSet()
        val cutoff = System.currentTimeMillis() - minAgeMs
        dir.listFiles()?.filter { it.isFile && it.absolutePath !in used && it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    /** Thumbnails of library foods and meals by id, for diary entries logged from them. */
    fun observeLibraryThumbs(): Flow<LibraryThumbs> = combine(foods.observeThumbs(), meals.observeThumbs()) { f, m ->
        LibraryThumbs(f.associate { it.id to it.photoPath }, m.associate { it.id to it.photoPath })
    }

    // ---- Foods ----

    fun observeFoods(): Flow<List<FoodEntity>> = foods.observeAll()
    suspend fun searchFoods(q: String): List<FoodEntity> = foods.search(q.trim())
    suspend fun food(id: Long) = foods.byId(id)

    /** The library food registered for this barcode: any food the user gave it, or a saved Open Food Facts product. */
    suspend fun foodByBarcode(code: String): FoodEntity? = foods.byBarcode(code)

    /**
     * [edited]: the food's own values changed (sets [FoodEntity.updatedAt]); false for favouriting. Its barcode,
     * if any, moves here from whichever food had it.
     */
    suspend fun saveFood(f: FoodEntity, edited: Boolean = true): Long {
        var g = if (edited) f.copy(updatedAt = System.currentTimeMillis()) else f
        // A custom food's barcode lives in its own column now; the old copy in sourceId would only go stale.
        if (g.source == FoodSource.CUSTOM && g.sourceId != null) g = g.copy(sourceId = null)
        return db.withTransaction {
            val id = if (g.id == 0L) foods.insert(g) else { foods.update(g); g.id }
            g.barcode?.let { if (foods.byId(id) != null) foods.releaseBarcode(it, id) }
            id
        }
    }

    /** Registers [code] on a library food (taking it off any other), so scanning it finds this food. False if it's gone. */
    suspend fun setBarcode(foodId: Long, code: String): Boolean = db.withTransaction {
        (foods.setBarcode(foodId, code) > 0).also { if (it) foods.releaseBarcode(code, foodId) }
    }
    suspend fun deleteFood(f: FoodEntity) = foods.delete(f)

    /** Stores an online food in the library (once per source id) and returns the stored copy. */
    suspend fun remember(f: FoodEntity): FoodEntity {
        if (f.id != 0L) return f
        val sid = f.sourceId
        return db.withTransaction {
            // An Open Food Facts product's id is its barcode: scanning finds it, unless another food has that code.
            val ownCode = sid?.takeIf { f.source == FoodSource.OFF && it.isNotBlank() && foods.byBarcode(it) == null }
            val stored = sid?.let { foods.bySource(f.source, it) }
            when {
                stored == null -> f.copy(barcode = f.barcode ?: ownCode).let { it.copy(id = foods.insert(it)) }
                stored.barcode == null && ownCode != null -> { foods.setBarcode(stored.id, ownCode); stored.copy(barcode = ownCode) }
                else -> stored
            }
        }
    }

    // ---- Meals ----

    fun observeMeals(): Flow<List<MealWithItems>> = combine(meals.observeMeals(), meals.observeAllItems()) { m, items ->
        val byMeal = items.groupBy { it.mealId }
        m.map { MealWithItems(it, byMeal[it.id].orEmpty()) }
    }

    suspend fun meal(id: Long): MealWithItems? = meals.meal(id)?.let { MealWithItems(it, meals.items(id)) }

    suspend fun saveMeal(meal: MealEntity, items: List<MealItemEntity>): Long =
        meals.save(meal.copy(updatedAt = System.currentTimeMillis()), items)

    suspend fun deleteMeal(meal: MealEntity) = meals.deleteMeal(meal)

    /** Turns diary entries into a new meal. */
    suspend fun saveEntriesAsMeal(name: String, list: List<LogEntryEntity>): Long = saveMeal(
        MealEntity(name = name.trim().ifBlank { "My meal" }),
        list.mapIndexed { i, e ->
            MealItemEntity(
                mealId = 0, position = i, name = e.name, amountLabel = e.amountLabel, grams = e.grams, nutrients = e.nutrients,
                foodId = e.refId.takeIf { e.source == EntrySource.FOOD },
            )
        },
    )

    // ---- Targets ----

    fun observeTargets(): Flow<List<TargetEntity>> = targets.observeAll()
    suspend fun targetFor(day: LocalDate) = targets.forDay(day.toEpochDay())

    /**
     * New targets apply from [from] on (today by default); earlier days keep theirs. Unless [t]
     * brings its own, the weekday plan in force carries over (it is stored as differences).
     */
    suspend fun setTargets(t: TargetEntity, from: LocalDate = LocalDate.now(zone()), keepWeekdays: Boolean = true) {
        db.withTransaction {
            val weekdays = if (keepWeekdays && t.weekdays.isBlank()) targets.forDay(from.toEpochDay())?.weekdays.orEmpty() else t.weekdays
            targets.upsert(t.copy(effectiveFromDay = from.toEpochDay(), updatedAt = System.currentTimeMillis(), weekdays = weekdays))
        }
    }

    /** Changes only the weekday plan, from [from] on (as a new target version, so past days keep theirs). */
    suspend fun setWeekdayPlan(plan: WeekdayPlan, from: LocalDate = LocalDate.now(zone())): Boolean = db.withTransaction {
        val current = targets.forDay(from.toEpochDay()) ?: return@withTransaction false
        targets.upsert(current.copy(effectiveFromDay = from.toEpochDay(), updatedAt = System.currentTimeMillis(), weekdays = plan.encode()))
        true
    }

    fun observeDayTargets(): Flow<List<DayTargetEntity>> = dayTargets.observeAll()
    suspend fun setDayTarget(t: DayTargetEntity) = dayTargets.upsert(t.copy(updatedAt = System.currentTimeMillis()))
    suspend fun clearDayTarget(day: LocalDate) = dayTargets.delete(day.toEpochDay())

    /** The target that applies on [day]: its own, else the plan with the weekday change, plus the weekly budget's change when it's on. */
    suspend fun resolvedTarget(day: LocalDate): ResolvedTarget? {
        weeklyBudgetFor(day)?.let { return it.target }
        val base = targets.forDay(day.toEpochDay()) ?: return null
        return listOf(base).resolve(day, dayTargets.forDay(day.toEpochDay())?.let { mapOf(it.epochDay to it) }.orEmpty())
    }

    // ---- Weekly budget ----

    fun observeWeeklySettings(): Flow<WeeklySettings> = weekly

    /** The weekly budget for [day] as the diary, targets, marks and settings change; null when it's off or there are no targets. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeWeeklyBudget(day: LocalDate): Flow<WeeklyBudget?> = weekly.flatMapLatest { settings ->
        if (!settings.enabled) return@flatMapLatest flowOf(null)
        val start = WeeklyBudget.weekStart(day, settings.weekStart)
        val end = start.plusDays(6)
        combine(
            targets.observeAll(), dayTargets.observeAll(), observeTotals(start, end), dayStatus.observeRange(start.toEpochDay(), end.toEpochDay()),
        ) { t, dt, totals, marks -> weeklyBudget(day, settings, t, dt, totals, marks) }
    }

    /** The weekly budget for [day] right now; null when it's off or there are no targets. */
    suspend fun weeklyBudgetFor(day: LocalDate): WeeklyBudget? {
        val settings = weekly.first()
        if (!settings.enabled) return null
        val start = WeeklyBudget.weekStart(day, settings.weekStart)
        val end = start.plusDays(6)
        return weeklyBudget(day, settings, targets.all(), dayTargets.all(), totals(start, end), dayStatus.range(start.toEpochDay(), end.toEpochDay()))
    }

    /** How the last [weeks] weeks went against the plan, for the AI setting targets; null when the weekly budget is off. */
    suspend fun weeklyHistory(weeks: Int = 4): String? {
        val settings = weekly.first()
        if (!settings.enabled) return null
        val today = LocalDate.now(zone())
        val from = WeeklyBudget.weekStart(today, settings.weekStart).minusWeeks(weeks.toLong())
        val to = from.plusWeeks(weeks.toLong()).minusDays(1)
        return WeeklyBudget.history(
            today, settings, targets.all(),
            totals(from, to).associate { it.epochDay to it.kcal },
            dayStatus.range(from.toEpochDay(), to.toEpochDay()).associate { it.epochDay to it.status },
            weeks,
        )
    }

    /** Marks [day] as counted or left out of the weekly budget; null goes back to automatic. */
    suspend fun setDayCount(day: LocalDate, status: DayCount?) {
        if (status == null) dayStatus.delete(day.toEpochDay()) else dayStatus.upsert(DayStatusEntity(day.toEpochDay(), status))
    }

    private fun weeklyBudget(
        day: LocalDate, settings: WeeklySettings, t: List<TargetEntity>, dt: List<DayTargetEntity>, totals: List<DayTotal>, marks: List<DayStatusEntity>,
    ): WeeklyBudget? = WeeklyBudget.compute(
        day = day, today = LocalDate.now(zone()), settings = settings, targets = t,
        dayTargets = dt.associateBy { it.epochDay },
        eaten = totals.associate { it.epochDay to it.kcal },
        statuses = marks.associate { it.epochDay to it.status },
    )
}

/** Thumbnails of library foods and meals by id. */
data class LibraryThumbs(val foods: Map<Long, String> = emptyMap(), val meals: Map<Long, String> = emptyMap()) {
    /** The picture for diary entry [e]: its own photo, else the thumbnail of the food or meal it was logged from. */
    fun forEntry(e: LogEntryEntity): String? = e.photoPath ?: e.refId?.let { id ->
        when (e.source) {
            EntrySource.FOOD -> foods[id]
            EntrySource.MEAL -> meals[id]
            else -> null
        }
    }
}
