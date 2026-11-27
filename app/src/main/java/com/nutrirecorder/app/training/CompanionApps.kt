package com.nutrirecorder.app.training

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * The user's own training apps, read through their export providers:
 *
 * - LiftTracker: `content://com.lifttracker.app.export/workouts.json` (exists today), guarded by the
 *   runtime permission `com.lifttracker.app.permission.READ_EXPORT`.
 * - Run Analyzer: `content://com.healthanalyzer.app[.dev].export/runs.json?since=<epoch ms>` with the
 *   same permission scheme. Older Run Analyzer versions don't have it; that is reported, not an error.
 */
sealed class CompanionStatus {
    data object NotInstalled : CompanionStatus()
    /** Installed, but this version shares no data. */
    data object NoExport : CompanionStatus()
    data class NeedsPermission(val permission: String) : CompanionStatus()
    data class Ready(val packageName: String) : CompanionStatus()
}

data class CompanionApp(
    val label: String,
    /** Release first, then debug builds. */
    val packages: List<String>,
    val path: String,
) {
    fun authority(pkg: String) = "$pkg.export"
    fun permission(pkg: String) = "$pkg.permission.READ_EXPORT"

    /**
     * The export provider of [pkg], only if that app itself owns it and exports it. Another app
     * can declare the same authority when [pkg] has none; its data must not be read.
     */
    private fun provider(context: Context, pkg: String): ProviderInfo? =
        context.packageManager.resolveContentProvider(authority(pkg), 0)
            ?.takeIf { it.packageName == pkg && it.exported }

    fun status(context: Context): CompanionStatus {
        val pm = context.packageManager
        val installed = packages.filter { runCatching { pm.getPackageInfo(it, 0); true }.getOrDefault(false) }
        if (installed.isEmpty()) return CompanionStatus.NotInstalled
        val (pkg, info) = installed.firstNotNullOfOrNull { p -> provider(context, p)?.let { p to it } }
            ?: return CompanionStatus.NoExport
        val perm = info.readPermission ?: return CompanionStatus.Ready(pkg)
        return if (ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED) {
            CompanionStatus.Ready(pkg)
        } else {
            CompanionStatus.NeedsPermission(perm)
        }
    }

    suspend fun readJson(context: Context, pkg: String, query: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        provider(context, pkg) ?: throw IllegalStateException("$label's export isn't available")
        val uri = Uri.parse("content://${authority(pkg)}/$path").buildUpon()
            .apply { query.forEach { (k, v) -> appendQueryParameter(k, v) } }
            .build()
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_BYTES) throw IllegalStateException("$label's export is too large")
            }
            out.toString(Charsets.UTF_8.name())
        } ?: throw IllegalStateException("$label returned no data")
    }

    companion object {
        private const val MAX_BYTES = 32 * 1024 * 1024

        val LIFT_TRACKER = CompanionApp("LiftTracker", listOf("com.lifttracker.app", "com.lifttracker.app.dev"), "workouts.json")
        val RUN_ANALYZER = CompanionApp("Run Analyzer", listOf("com.healthanalyzer.app", "com.healthanalyzer.app.dev"), "runs.json")
    }
}

object CompanionParsers {
    /** LiftTracker's WorkoutExporter JSON (schemaVersion 1). Archived workouts are skipped. */
    fun liftTracker(json: String, since: Instant): List<TrainingSession> {
        val workouts = JSONObject(json).optJSONArray("workouts") ?: return emptyList()
        return objects(workouts).mapNotNull { w ->
            if (w.optBoolean("archived", false)) return@mapNotNull null
            val start = w.optLong("startTimeEpochSeconds", 0).takeIf { it > 0 }?.let(Instant::ofEpochSecond) ?: return@mapNotNull null
            if (start.isBefore(since)) return@mapNotNull null
            val end = w.optLong("endTimeEpochSeconds", 0).takeIf { it > 0 }?.let(Instant::ofEpochSecond)
                ?: start.plusSeconds(w.optLong("durationSeconds", 3600))
            TrainingSession(
                source = "LiftTracker",
                start = start,
                end = end,
                kind = TrainingKind.STRENGTH,
                title = w.optString("title").ifBlank { "Strength training" },
                kcal = w.optDouble("caloriesKcal", 0.0).takeIf { it.isFinite() && it > 0 },
                originPackage = "com.lifttracker.app",
                volumeKg = w.optDouble("totalVolumeKg", 0.0).takeIf { it.isFinite() && it > 0 },
                sets = w.optInt("completedSets", 0).takeIf { it > 0 },
            )
        }
    }

    /**
     * Run Analyzer export (schemaVersion 1): `runs` and optional `workouts`, each item with
     * startTimeEpochSeconds, endTimeEpochSeconds, title, type, distanceMeters, caloriesKcal.
     */
    fun runAnalyzer(json: String, since: Instant): List<TrainingSession> {
        val root = JSONObject(json)
        val items = objects(root.optJSONArray("runs")).map { it to true } + objects(root.optJSONArray("workouts")).map { it to false }
        return items.mapNotNull { (o, isRun) ->
            val start = o.optLong("startTimeEpochSeconds", 0).takeIf { it > 0 }?.let(Instant::ofEpochSecond) ?: return@mapNotNull null
            if (start.isBefore(since)) return@mapNotNull null
            val end = o.optLong("endTimeEpochSeconds", 0).takeIf { it > 0 }?.let(Instant::ofEpochSecond)
                ?: start.plusSeconds(o.optLong("durationSeconds", 1800))
            val type = o.optString("type")
            TrainingSession(
                source = "Run Analyzer",
                start = start,
                end = end,
                kind = if (isRun) TrainingKind.RUN else com.nutrirecorder.app.health.SamsungHealthSource.kindOf(type),
                title = o.optString("title").ifBlank { if (isRun) "Run" else type.ifBlank { "Workout" } },
                kcal = o.optDouble("caloriesKcal", 0.0).takeIf { it.isFinite() && it > 0 },
                distanceM = o.optDouble("distanceMeters", 0.0).takeIf { it.isFinite() && it > 0 },
                originPackage = "com.healthanalyzer.app",
            )
        }
    }

    private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}
