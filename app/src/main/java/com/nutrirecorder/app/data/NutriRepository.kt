package com.nutrirecorder.app.data

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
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
) {
    private val entries = db.entryDao()
    private val outbox = db.outboxDao()
    private val foods = db.foodDao()
    private val meals = db.mealDao()
    private val targets = db.targetDao()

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

    suspend fun delete(entry: LogEntryEntity) {
        val removed = db.withTransaction {
            val current = entries.byId(entry.id) ?: return@withTransaction null
            // Always queue the Health Connect delete: a sync may be writing this entry right now even
            // if it wasn't synced before. Deleting an id Health Connect doesn't have is harmless.
            outbox.queue(HcPendingDelete(current.hcClientId))
            entries.delete(current)
            current
        } ?: return
        removed.photoPath?.let { path ->
            withContext(Dispatchers.IO) { if (entries.countWithPhoto(path) == 0) File(path).delete() }
        }
        onDiaryChanged()
    }

    /** Copies entries (e.g. yesterday's breakfast) to [day]/[slot] as new entries. */
    suspend fun copy(list: List<LogEntryEntity>, day: LocalDate, slot: MealSlot) = log(
        day, slot,
        list.map { NewEntry(it.name, it.nutrients, it.amountLabel, it.grams, it.source, it.refId, it.photoPath) },
    )

    // ---- Foods ----

    fun observeFoods(): Flow<List<FoodEntity>> = foods.observeAll()
    suspend fun searchFoods(q: String): List<FoodEntity> = foods.search(q.trim())
    suspend fun food(id: Long) = foods.byId(id)

    /** A library food with this barcode: one the user created for it, or a saved Open Food Facts product. */
    suspend fun foodByBarcode(code: String): FoodEntity? =
        foods.bySource(FoodSource.CUSTOM, code) ?: foods.bySource(FoodSource.OFF, code)

    suspend fun saveFood(f: FoodEntity): Long = if (f.id == 0L) foods.insert(f) else { foods.update(f); f.id }
    suspend fun deleteFood(f: FoodEntity) = foods.delete(f)

    /** Stores an online food in the library (once per source id) and returns the stored copy. */
    suspend fun remember(f: FoodEntity): FoodEntity {
        if (f.id != 0L) return f
        val sid = f.sourceId
        if (sid != null) foods.bySource(f.source, sid)?.let { return it }
        return f.copy(id = foods.insert(f))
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

    /** New targets apply from [from] on (today by default); earlier days keep theirs. */
    suspend fun setTargets(t: TargetEntity, from: LocalDate = LocalDate.now(zone())) =
        targets.upsert(t.copy(effectiveFromDay = from.toEpochDay(), updatedAt = System.currentTimeMillis()))
}
