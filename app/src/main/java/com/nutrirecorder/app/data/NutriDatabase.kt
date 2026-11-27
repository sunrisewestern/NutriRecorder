package com.nutrirecorder.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import com.nutrirecorder.app.ai.AiProviderEntity
import com.nutrirecorder.app.ai.ProviderDao
import kotlinx.coroutines.flow.Flow

@Dao
interface EntryDao {
    @Query("SELECT * FROM entries WHERE epochDay = :day ORDER BY loggedAt, id")
    fun observeDay(day: Long): Flow<List<LogEntryEntity>>

    @Query("SELECT * FROM entries WHERE epochDay = :day ORDER BY loggedAt, id")
    suspend fun forDay(day: Long): List<LogEntryEntity>

    @Query("SELECT * FROM entries WHERE epochDay BETWEEN :from AND :to ORDER BY epochDay, loggedAt, id")
    suspend fun between(from: Long, to: Long): List<LogEntryEntity>

    @Query("SELECT * FROM entries WHERE id = :id")
    suspend fun byId(id: Long): LogEntryEntity?

    @Insert suspend fun insert(e: LogEntryEntity): Long
    @Insert suspend fun insertAll(e: List<LogEntryEntity>): List<Long>
    @androidx.room.Update suspend fun update(e: LogEntryEntity)
    @Delete suspend fun delete(e: LogEntryEntity)

    @Query(
        "SELECT epochDay, SUM(kcal) AS kcal, SUM(protein) AS protein, SUM(carbs) AS carbs, SUM(fat) AS fat, " +
            "SUM(fiber) AS fiber, COUNT(*) AS entries FROM entries WHERE epochDay BETWEEN :from AND :to GROUP BY epochDay ORDER BY epochDay",
    )
    fun observeTotals(from: Long, to: Long): Flow<List<DayTotal>>

    @Query(
        "SELECT epochDay, SUM(kcal) AS kcal, SUM(protein) AS protein, SUM(carbs) AS carbs, SUM(fat) AS fat, " +
            "SUM(fiber) AS fiber, COUNT(*) AS entries FROM entries WHERE epochDay BETWEEN :from AND :to GROUP BY epochDay ORDER BY epochDay",
    )
    suspend fun totals(from: Long, to: Long): List<DayTotal>

    // ---- Health Connect outbox ----
    @Query("SELECT * FROM entries WHERE version > hcSyncedVersion ORDER BY id LIMIT :limit")
    suspend fun needingHcWrite(limit: Int): List<LogEntryEntity>

    @Query("SELECT COUNT(*) FROM entries WHERE version > hcSyncedVersion")
    fun observeUnsyncedCount(): Flow<Int>

    /** Marks a write done, unless the entry changed again while it was being written. */
    @Query("UPDATE entries SET hcSyncedVersion = :version WHERE id = :id AND version = :version")
    suspend fun markHcSynced(id: Long, version: Long)

    @Query("SELECT COUNT(*) FROM entries WHERE photoPath = :path")
    suspend fun countWithPhoto(path: String): Int
}

@Dao
interface HcOutboxDao {
    @Upsert suspend fun queue(d: HcPendingDelete)
    @Query("SELECT * FROM hc_pending_deletes ORDER BY queuedAt LIMIT :limit") suspend fun pending(limit: Int): List<HcPendingDelete>
    @Query("DELETE FROM hc_pending_deletes WHERE clientRecordId IN (:ids)") suspend fun clear(ids: List<String>)
    @Query("SELECT COUNT(*) FROM hc_pending_deletes") fun observeCount(): Flow<Int>
}

@Dao
interface FoodDao {
    @Query("SELECT * FROM foods ORDER BY favorite DESC, lastUsedAt DESC, name COLLATE NOCASE")
    fun observeAll(): Flow<List<FoodEntity>>

    @Query(
        "SELECT * FROM foods WHERE name LIKE '%' || :q || '%' OR brand LIKE '%' || :q || '%' " +
            "ORDER BY favorite DESC, useCount DESC, name COLLATE NOCASE LIMIT :limit",
    )
    suspend fun search(q: String, limit: Int = 30): List<FoodEntity>

    @Query("SELECT * FROM foods WHERE id = :id") suspend fun byId(id: Long): FoodEntity?
    @Query("SELECT * FROM foods WHERE source = :source AND sourceId = :sourceId") suspend fun bySource(source: FoodSource, sourceId: String): FoodEntity?
    @Insert suspend fun insert(f: FoodEntity): Long
    @androidx.room.Update suspend fun update(f: FoodEntity)
    @Delete suspend fun delete(f: FoodEntity)

    @Query("UPDATE foods SET useCount = useCount + 1, lastUsedAt = :now WHERE id = :id")
    suspend fun markUsed(id: Long, now: Long = System.currentTimeMillis())
}

@Dao
interface MealDao {
    @Query("SELECT * FROM meals ORDER BY favorite DESC, lastUsedAt DESC, name COLLATE NOCASE")
    fun observeMeals(): Flow<List<MealEntity>>

    @Query("SELECT * FROM meal_items ORDER BY mealId, position")
    fun observeAllItems(): Flow<List<MealItemEntity>>

    @Query("SELECT * FROM meals WHERE id = :id") suspend fun meal(id: Long): MealEntity?
    @Query("SELECT * FROM meal_items WHERE mealId = :mealId ORDER BY position") suspend fun items(mealId: Long): List<MealItemEntity>

    @Upsert suspend fun upsertMeal(m: MealEntity): Long
    @Insert suspend fun insertItems(items: List<MealItemEntity>)
    @Query("DELETE FROM meal_items WHERE mealId = :mealId") suspend fun deleteItems(mealId: Long)
    @Delete suspend fun deleteMeal(m: MealEntity)

    @Query("UPDATE meals SET useCount = useCount + 1, lastUsedAt = :now WHERE id = :id")
    suspend fun markUsed(id: Long, now: Long = System.currentTimeMillis())

    /** Saves a meal and replaces its ingredient list. Returns the meal id. */
    @Transaction
    suspend fun save(meal: MealEntity, items: List<MealItemEntity>): Long {
        val upserted = upsertMeal(meal)
        // @Upsert returns -1 when it updated an existing row.
        val id = if (meal.id != 0L) meal.id else upserted
        deleteItems(id)
        insertItems(items.mapIndexed { i, it -> it.copy(id = 0, mealId = id, position = i) })
        return id
    }
}

@Dao
interface TargetDao {
    @Query("SELECT * FROM targets ORDER BY effectiveFromDay") fun observeAll(): Flow<List<TargetEntity>>
    @Query("SELECT * FROM targets WHERE effectiveFromDay <= :day ORDER BY effectiveFromDay DESC LIMIT 1")
    suspend fun forDay(day: Long): TargetEntity?
    @Upsert suspend fun upsert(t: TargetEntity)
}

@Database(
    entities = [
        LogEntryEntity::class, HcPendingDelete::class, FoodEntity::class, MealEntity::class,
        MealItemEntity::class, TargetEntity::class, AiProviderEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class NutriDatabase : RoomDatabase() {
    abstract fun entryDao(): EntryDao
    abstract fun outboxDao(): HcOutboxDao
    abstract fun foodDao(): FoodDao
    abstract fun mealDao(): MealDao
    abstract fun targetDao(): TargetDao
    abstract fun providerDao(): ProviderDao

    companion object {
        fun create(context: Context): NutriDatabase =
            Room.databaseBuilder(context.applicationContext, NutriDatabase::class.java, "nutri.db").build()

        fun inMemory(context: Context): NutriDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, NutriDatabase::class.java).build()
    }
}

/** The target that applies on [day] from a list sorted by effectiveFromDay. */
fun List<TargetEntity>.targetFor(day: Long): TargetEntity? = lastOrNull { it.effectiveFromDay <= day }
