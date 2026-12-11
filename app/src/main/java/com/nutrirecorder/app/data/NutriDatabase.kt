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

    @Query("SELECT DISTINCT photoPath FROM entries WHERE photoPath IS NOT NULL")
    suspend fun photoPaths(): List<String>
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
    @Query("SELECT * FROM foods WHERE barcode = :code ORDER BY id LIMIT 1") suspend fun byBarcode(code: String): FoodEntity?

    /** Takes [code] off every food but [keepId] (a barcode finds one food). */
    @Query("UPDATE foods SET barcode = NULL WHERE barcode = :code AND id != :keepId") suspend fun releaseBarcode(code: String, keepId: Long)

    /** Sets one food's barcode without touching its other columns; returns the rows changed (0: it's gone). */
    @Query("UPDATE foods SET barcode = :code WHERE id = :id") suspend fun setBarcode(id: Long, code: String): Int
    @Insert suspend fun insert(f: FoodEntity): Long
    @androidx.room.Update suspend fun update(f: FoodEntity)
    @Delete suspend fun delete(f: FoodEntity)

    @Query("UPDATE foods SET useCount = useCount + 1, lastUsedAt = :now WHERE id = :id")
    suspend fun markUsed(id: Long, now: Long = System.currentTimeMillis())

    @Query("SELECT id, photoPath FROM foods WHERE photoPath IS NOT NULL") fun observeThumbs(): Flow<List<Thumb>>
    @Query("SELECT DISTINCT photoPath FROM foods WHERE photoPath IS NOT NULL") suspend fun photoPaths(): List<String>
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

    @Query("SELECT id, photoPath FROM meals WHERE photoPath IS NOT NULL") fun observeThumbs(): Flow<List<Thumb>>
    @Query("SELECT DISTINCT photoPath FROM meals WHERE photoPath IS NOT NULL") suspend fun photoPaths(): List<String>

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
    @Query("SELECT * FROM targets ORDER BY effectiveFromDay") suspend fun all(): List<TargetEntity>
}

@Dao
interface DayTargetDao {
    @Query("SELECT * FROM day_targets ORDER BY epochDay") fun observeAll(): Flow<List<DayTargetEntity>>
    @Query("SELECT * FROM day_targets WHERE epochDay = :day") suspend fun forDay(day: Long): DayTargetEntity?
    @Query("SELECT * FROM day_targets ORDER BY epochDay") suspend fun all(): List<DayTargetEntity>
    @Upsert suspend fun upsert(t: DayTargetEntity)
    @Query("DELETE FROM day_targets WHERE epochDay = :day") suspend fun delete(day: Long)
}

@Dao
interface DayStatusDao {
    @Query("SELECT * FROM day_status WHERE epochDay BETWEEN :from AND :to ORDER BY epochDay")
    fun observeRange(from: Long, to: Long): Flow<List<DayStatusEntity>>
    @Query("SELECT * FROM day_status WHERE epochDay BETWEEN :from AND :to ORDER BY epochDay")
    suspend fun range(from: Long, to: Long): List<DayStatusEntity>
    @Upsert suspend fun upsert(s: DayStatusEntity)
    @Query("DELETE FROM day_status WHERE epochDay = :day") suspend fun delete(day: Long)
}

/** An entry's Health Connect id and current version (for restore). */
data class EntryVersion(val hcClientId: String, val version: Long)

/** Whole-table reads and writes for backup and restore (nothing else should use these). */
@Dao
interface BackupDao {
    @Query("SELECT * FROM entries ORDER BY id LIMIT :limit OFFSET :offset") suspend fun entriesPage(limit: Int, offset: Int): List<LogEntryEntity>
    @Query("SELECT hcClientId, version FROM entries") suspend fun entryVersions(): List<EntryVersion>
    @Query("SELECT * FROM foods ORDER BY id") suspend fun allFoods(): List<FoodEntity>
    @Query("SELECT * FROM meals ORDER BY id") suspend fun allMeals(): List<MealEntity>
    @Query("SELECT * FROM meal_items ORDER BY id") suspend fun allMealItems(): List<MealItemEntity>
    @Query("SELECT * FROM targets ORDER BY effectiveFromDay") suspend fun allTargets(): List<TargetEntity>
    @Query("SELECT * FROM day_targets ORDER BY epochDay") suspend fun allDayTargets(): List<DayTargetEntity>
    @Query("SELECT * FROM day_status ORDER BY epochDay") suspend fun allDayStatuses(): List<DayStatusEntity>

    @Query("DELETE FROM entries") suspend fun deleteEntries()
    @Query("DELETE FROM foods") suspend fun deleteFoods()
    @Query("DELETE FROM meal_items") suspend fun deleteMealItems()
    @Query("DELETE FROM meals") suspend fun deleteMeals()
    @Query("DELETE FROM targets") suspend fun deleteTargets()
    @Query("DELETE FROM day_targets") suspend fun deleteDayTargets()
    @Query("DELETE FROM day_status") suspend fun deleteDayStatuses()
    @Query("DELETE FROM providers") suspend fun deleteProviders()

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insertEntries(e: List<LogEntryEntity>)
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insertFoods(f: List<FoodEntity>)
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insertMeals(m: List<MealEntity>)
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insertMealItems(i: List<MealItemEntity>)
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insertTargets(t: List<TargetEntity>)
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insertDayTargets(t: List<DayTargetEntity>)
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insertDayStatuses(s: List<DayStatusEntity>)
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun insertProviders(p: List<AiProviderEntity>)
}

@Database(
    entities = [
        LogEntryEntity::class, HcPendingDelete::class, FoodEntity::class, MealEntity::class,
        MealItemEntity::class, TargetEntity::class, AiProviderEntity::class, DayTargetEntity::class,
        DayStatusEntity::class, BodyMeasurementEntity::class,
    ],
    version = 8,
    exportSchema = true,
    // 2: weekday plans on targets, per-day targets. 3: food and meal thumbnails. 4: when a food was last edited.
    // 5: days counted in or left out of the weekly budget. 6: the weekly share in a day's own target.
    // 7: weight and body composition read from Health Connect / Samsung Health. 8: a barcode on any food.
    autoMigrations = [
        androidx.room.AutoMigration(from = 1, to = 2), androidx.room.AutoMigration(from = 2, to = 3), androidx.room.AutoMigration(from = 3, to = 4),
        androidx.room.AutoMigration(from = 4, to = 5), androidx.room.AutoMigration(from = 5, to = 6),
        androidx.room.AutoMigration(from = 6, to = 7), androidx.room.AutoMigration(from = 7, to = 8, spec = BarcodeMigration::class),
    ],
)
abstract class NutriDatabase : RoomDatabase() {
    abstract fun entryDao(): EntryDao
    abstract fun outboxDao(): HcOutboxDao
    abstract fun foodDao(): FoodDao
    abstract fun mealDao(): MealDao
    abstract fun targetDao(): TargetDao
    abstract fun providerDao(): ProviderDao
    abstract fun backupDao(): BackupDao
    abstract fun dayTargetDao(): DayTargetDao
    abstract fun dayStatusDao(): DayStatusDao
    abstract fun bodyDao(): BodyDao

    companion object {
        fun create(context: Context): NutriDatabase =
            Room.databaseBuilder(context.applicationContext, NutriDatabase::class.java, "nutri.db").build()

        fun inMemory(context: Context): NutriDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, NutriDatabase::class.java).build()
    }
}

/** Version 8: foods get a barcode column, filled from custom foods' and Open Food Facts products' sourceId. */
class BarcodeMigration : androidx.room.migration.AutoMigrationSpec {
    override fun onPostMigrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        BARCODE_BACKFILL.forEach { db.execSQL(it) }
    }

    companion object {
        /**
         * Custom foods first, then Open Food Facts products (whose id is their barcode), each code on one food. A
         * custom food's copy in sourceId is then dropped: left there it could bring back a barcode moved elsewhere.
         */
        val BARCODE_BACKFILL = listOf("CUSTOM", "OFF").map { source ->
            "UPDATE foods SET barcode = sourceId WHERE barcode IS NULL AND source = '$source' AND sourceId IS NOT NULL AND sourceId != '' " +
                "AND NOT EXISTS (SELECT 1 FROM foods AS other WHERE other.barcode = foods.sourceId)"
        } + "UPDATE foods SET sourceId = NULL WHERE source = 'CUSTOM'"
    }
}

/** The target that applies on [day] from a list sorted by effectiveFromDay. */
fun List<TargetEntity>.targetFor(day: Long): TargetEntity? = lastOrNull { it.effectiveFromDay <= day }
