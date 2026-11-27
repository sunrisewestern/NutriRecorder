package com.nutrirecorder.app.food

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.Nutrients
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

/**
 * The bundled, offline copy of USDA FoodData Central (SR Legacy, Foundation and FNDDS survey foods,
 * public domain). The asset `usda_foods.tsv` (stored compressed in the APK) is built by `docs/build_usda.py` and loaded into its
 * own small database on first use, so it never touches the diary database.
 */
@Entity(tableName = "usda_foods")
data class UsdaFoodEntity(
    @PrimaryKey val fdcId: Long,
    val dataset: String,
    val name: String,
    @Embedded val nutrients: Nutrients,
    val servingGrams: Double?,
    val servingLabel: String,
) {
    fun toHit(): FoodHit = FoodHit(
        source = FoodSource.USDA,
        sourceId = fdcId.toString(),
        name = name,
        brand = "",
        per100 = nutrients,
        servingGrams = servingGrams,
        servingLabel = servingLabel,
        detail = "USDA offline · " + UsdaOffline.datasetLabel(dataset),
    )
}

@Fts4(contentEntity = UsdaFoodEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "usda_foods_fts")
data class UsdaFoodFts(val name: String)

@Dao
interface UsdaDao {
    @Insert suspend fun insertAll(rows: List<UsdaFoodEntity>)
    @Query("DELETE FROM usda_foods") suspend fun clear()
    @Query("SELECT COUNT(*) FROM usda_foods") suspend fun count(): Int

    /** [match] is an FTS expression; names starting with [first] and shorter names rank first. */
    @Query(
        "SELECT f.* FROM usda_foods f JOIN usda_foods_fts ON f.fdcId = usda_foods_fts.rowid " +
            "WHERE usda_foods_fts MATCH :match " +
            "ORDER BY CASE WHEN f.name LIKE :first || '%' THEN 0 ELSE 1 END, length(f.name), f.name LIMIT :limit",
    )
    suspend fun search(match: String, first: String, limit: Int): List<UsdaFoodEntity>
}

@Database(entities = [UsdaFoodEntity::class, UsdaFoodFts::class], version = 1, exportSchema = true)
abstract class UsdaReferenceDatabase : RoomDatabase() {
    abstract fun dao(): UsdaDao
}

class UsdaOffline(
    private val db: UsdaReferenceDatabase,
    private val openAsset: () -> InputStream,
    /** Version of the asset that is loaded, kept outside the database so a new asset reloads it. */
    private val loadedVersion: () -> String?,
    private val setLoadedVersion: (String) -> Unit,
) {
    private val mutex = Mutex()
    @Volatile private var ready = false

    /** Loads the asset if this version isn't in the database yet. Safe to call repeatedly. */
    suspend fun ensureLoaded() {
        if (ready) return
        mutex.withLock {
            if (ready) return
            // Not cancellable: search jobs are cancelled on every keystroke, and a load cut short
            // would roll back and start over on the next search.
            withContext(NonCancellable + Dispatchers.IO) { load() }
            ready = true
        }
    }

    private suspend fun load() {
        run {
            val header = openAsset().use { readHeader(it) }
            if (loadedVersion() == header && db.dao().count() > 0) return
            val rows = openAsset().use { parse(it) }
            check(rows.isNotEmpty()) { "Bundled USDA database is empty" }
            db.withTransaction {
                db.dao().clear()
                rows.chunked(500).forEach { db.dao().insertAll(it) }
            }
            setLoadedVersion(header)
        }
    }

    suspend fun search(query: String, limit: Int = 25): List<FoodHit> {
        val match = ftsQuery(query) ?: return emptyList()
        ensureLoaded()
        val first = match.substringBefore('*')
        return db.dao().search(match, first, limit).map { it.toHit() }
    }

    companion object {
        const val ASSET = "usda_foods.tsv"
        private const val PREFS = "usda_offline"
        private const val KEY = "loaded_version"

        fun create(context: Context): UsdaOffline {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val db = Room.databaseBuilder(app, UsdaReferenceDatabase::class.java, "usda_reference.db")
                .fallbackToDestructiveMigration(true)
                .build()
            return UsdaOffline(db, { app.assets.open(ASSET) }, { prefs.getString(KEY, null) }, { prefs.edit().putString(KEY, it).commit() })
        }

        fun datasetLabel(code: String): String = when (code) {
            "S" -> "SR Legacy"
            "F" -> "Foundation"
            "W" -> "Survey (FNDDS)"
            else -> code
        }

        /**
         * Turns typed text into an FTS prefix query: every word must match the start of a word in the
         * name ("chick bre" finds "Chicken, breast"). Returns null when nothing searchable is left.
         */
        fun ftsQuery(text: String): String? {
            val words = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.take(8)
            if (words.isEmpty() || words.joinToString("").length < 2) return null
            return words.joinToString(" ") { "$it*" }
        }

        private fun readHeader(input: InputStream): String =
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { it.readLine().orEmpty() }

        /** Parses the TSV (first line is a `#` header). Malformed lines are skipped. */
        fun parse(input: InputStream): List<UsdaFoodEntity> {
            val out = ArrayList<UsdaFoodEntity>(14_000)
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).useLines { lines ->
                lines.forEach { line -> parseLine(line)?.let(out::add) }
            }
            return out
        }

        fun parseLine(line: String): UsdaFoodEntity? {
            if (line.isBlank() || line.startsWith("#")) return null
            val c = line.split('\t')
            if (c.size < 12) return null
            fun d(i: Int) = c[i].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
            val id = c[0].toLongOrNull() ?: return null
            val name = c[2].trim().ifEmpty { return null }
            val kcal = d(3) ?: return null
            return UsdaFoodEntity(
                fdcId = id,
                dataset = c[1],
                name = name,
                nutrients = Nutrients(kcal, d(4) ?: return null, d(5) ?: return null, d(6) ?: return null, d(7), d(8), d(9)),
                servingGrams = d(10)?.takeIf { it > 0 },
                servingLabel = c[11].trim(),
            )
        }
    }
}
