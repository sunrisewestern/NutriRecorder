package com.nutrirecorder.app.export

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.data.DayTotal
import com.nutrirecorder.app.data.LogEntryEntity
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.data.resolve
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.time.Instant
import java.time.LocalDate

/**
 * Read-only nutrition export for the user's other apps (LiftTracker, Run Analyzer), mirroring
 * LiftTracker's export API:
 *
 *   content://com.nutrirecorder.app.export/nutrition.json?days=30
 *
 * Callers need the runtime permission `com.nutrirecorder.app.permission.READ_EXPORT` and must be
 * one of the user's own apps ([ALLOWED_CALLERS]). `days` is 1–365 (default 30), counting back from today.
 */
class NutritionExportProvider : ContentProvider() {
    /** One writer thread: a reader that never drains its pipe can't pile up threads. */
    private val writer = Executors.newSingleThreadExecutor()

    override fun onCreate(): Boolean = true

    private fun isExport(uri: Uri) = uri.pathSegments == listOf(PATH)

    /**
     * Besides the permission, only the user's own apps may read (release or debug builds), so an
     * unrelated app that talked the user into granting it still gets nothing.
     */
    private fun checkCaller() {
        val caller = callingPackage ?: return // our own process
        if (caller != context?.packageName && caller !in ALLOWED_CALLERS) throw SecurityException("$caller may not read the nutrition export")
    }

    override fun getType(uri: Uri): String? = if (isExport(uri)) "application/json" else null

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        require(isExport(uri)) { "Unknown export: $uri" }
        checkCaller()
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply { addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) "nutrition.json" else null }) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Export is read-only")
        if (!isExport(uri)) throw FileNotFoundException("Unknown export: $uri")
        checkCaller()
        val app = context?.applicationContext as? NutriApp ?: throw FileNotFoundException("Provider not attached")
        val days = uri.getQueryParameter("days")?.toIntOrNull()?.coerceIn(1, 365) ?: 30
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        try {
            // Written on another thread: a pipe holds only ~64 KB, so writing here would block the binder thread.
            writer.execute {
                try {
                    val json = runBlocking {
                        val to = LocalDate.now()
                        val from = to.minusDays(days - 1L)
                        val repo = app.repository
                        build(from, to, repo.totals(from, to), repo.entriesBetween(from, to), repo.observeTargets().first(), repo.observeDayTargets().first().associateBy { it.epochDay })
                    }
                    ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(json.toByteArray(Charsets.UTF_8)) }
                } catch (e: Exception) {
                    // The reader gets an IOException instead of an empty file.
                    runCatching { write.closeWithError(e.message ?: "Export failed") }
                }
            }
        } catch (e: RejectedExecutionException) {
            read.close()
            write.close()
            throw FileNotFoundException("Export unavailable")
        }
        return read
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("read-only")

    companion object {
        const val PATH = "nutrition.json"
        val ALLOWED_CALLERS = setOf("com.lifttracker.app", "com.lifttracker.app.dev", "com.healthanalyzer.app", "com.healthanalyzer.app.dev")
        const val SCHEMA_VERSION = 1

        fun build(
            from: LocalDate, to: LocalDate, totals: List<DayTotal>, entries: List<LogEntryEntity>, targets: List<TargetEntity>,
            dayTargets: Map<Long, com.nutrirecorder.app.data.DayTargetEntity> = emptyMap(),
        ): String {
            val byDay = entries.groupBy { it.epochDay }
            val totalsByDay = totals.associateBy { it.epochDay }
            val days = JSONArray()
            var d = from
            while (!d.isAfter(to)) {
                val e = d.toEpochDay()
                val t = totalsByDay[e]
                if (t != null) {
                    days.put(JSONObject().apply {
                        put("date", d.toString())
                        put("kcal", t.kcal.round1()); put("proteinG", t.protein.round1()); put("carbsG", t.carbs.round1()); put("fatG", t.fat.round1())
                        t.fiber?.let { put("fiberG", it.round1()) }
                        targets.resolve(LocalDate.ofEpochDay(e), dayTargets)?.let { put("target", targetJson(it.asEntity())) }
                        put("entries", JSONArray().apply {
                            byDay[e].orEmpty().forEach { x ->
                                put(JSONObject().apply {
                                    put("time", Instant.ofEpochMilli(x.loggedAt).toString())
                                    put("meal", x.slot.name.lowercase())
                                    put("name", x.name)
                                    put("amount", x.amountLabel)
                                    put("kcal", x.nutrients.kcal.round1()); put("proteinG", x.nutrients.protein.round1())
                                    put("carbsG", x.nutrients.carbs.round1()); put("fatG", x.nutrients.fat.round1())
                                })
                            }
                        })
                    })
                }
                d = d.plusDays(1)
            }
            return JSONObject().apply {
                put("schemaVersion", SCHEMA_VERSION)
                put("app", "NutriRecorder")
                put("exportedAt", Instant.now().toString())
                put("from", from.toString())
                put("to", to.toString())
                targets.resolve(to, dayTargets)?.let { put("currentTarget", targetJson(it.asEntity())) }
                put("days", days)
            }.toString()
        }

        private fun targetJson(t: TargetEntity) = JSONObject().apply {
            put("kcal", t.kcal); put("proteinG", t.protein); put("carbsG", t.carbs); put("fatG", t.fat)
            t.fiber?.let { put("fiberG", it) }
            put("source", t.source.name.lowercase())
        }

        private fun Double.round1() = Math.round(this * 10) / 10.0
    }
}
