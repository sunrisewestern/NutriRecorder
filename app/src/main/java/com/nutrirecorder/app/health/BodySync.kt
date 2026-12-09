package com.nutrirecorder.app.health

import android.os.SystemClock
import com.nutrirecorder.app.data.BodySource
import com.nutrirecorder.app.data.NutriRepository
import com.nutrirecorder.app.profile.AppPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant

/** What a body sync did: readings copied per source, and why a source was skipped or failed. */
data class BodySyncResult(val read: Map<BodySource, Int>, val problems: List<String>) {
    val total: Int get() = read.values.sum()
}

/**
 * Copies weight and body composition from the sources switched on in Profile (Health Connect,
 * Samsung Health) into the diary database, for Trends and the AI. Each run re-reads the last
 * [WINDOW_DAYS] days and replaces that copy, so edits and deletions at the source follow. A source
 * switched off has its copy removed, so it no longer shows up in Trends or the AI's prompt.
 */
class BodySync(
    private val repository: () -> NutriRepository,
    private val hc: HealthConnectManager,
    private val samsung: SamsungHealthSource,
    private val prefs: AppPrefs,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val mutex = Mutex()
    /** The last run that had no problems, and the sources it read; a run with problems is retried every time. */
    private var lastClean: Pair<Long, Set<BodySource>>? = null

    /**
     * Skips the read (returns null) when the same sources were read without problems less than
     * [MIN_INTERVAL] ago, unless [force].
     */
    suspend fun run(force: Boolean = false): BodySyncResult? = mutex.withLock {
        val repo = repository()
        val enabled = buildSet {
            if (prefs.useHealthConnect) add(BodySource.HEALTH_CONNECT)
            if (prefs.useSamsung) add(BodySource.SAMSUNG)
        }
        BodySource.entries.filter { it !in enabled }.forEach { repo.clearBody(it) }
        val last = lastClean
        if (!force && last != null && last.second == enabled && clock() - last.first in 0 until MIN_INTERVAL.toMillis()) return null

        val now = Instant.now()
        val since = now.minus(Duration.ofDays(WINDOW_DAYS))
        val read = mutableMapOf<BodySource, Int>()
        val problems = mutableListOf<String>()
        suspend fun attempt(label: String, block: suspend () -> Unit) = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problems += "$label: ${e.message ?: e.javaClass.simpleName}"
        }

        if (BodySource.HEALTH_CONNECT in enabled) {
            if (!hc.isAvailable) problems += "Health Connect isn't available on this phone"
            else attempt("Health Connect") {
                val byType = hc.readBody(since, now, hc.grantedPermissions())
                if (HEALTH_CONNECT_WEIGHT !in byType) problems += "Allow weight access for Health Connect (Profile › Allow access)"
                byType.forEach { (prefix, list) -> repo.replaceBody(prefix, since.toEpochMilli(), now.toEpochMilli(), list) }
                if (byType.isNotEmpty()) read[BodySource.HEALTH_CONNECT] = byType.values.sumOf { it.size }
            }
        }
        if (BodySource.SAMSUNG in enabled) {
            if (!samsung.isInstalled) problems += "Samsung Health isn't installed"
            else attempt("Samsung Health") {
                val list = samsung.readBody(since, now)
                if (list == null) problems += "Connect Samsung Health in Profile to read body composition"
                else { repo.replaceBody(SAMSUNG_PREFIX, since.toEpochMilli(), now.toEpochMilli(), list); read[BodySource.SAMSUNG] = list.size }
            }
        }
        lastClean = if (problems.isEmpty()) clock() to enabled else null
        BodySyncResult(read, problems)
    }

    companion object {
        const val WINDOW_DAYS = 365L
        val MIN_INTERVAL: Duration = Duration.ofMinutes(10)
        const val HEALTH_CONNECT_WEIGHT = "hc:w:"
        const val SAMSUNG_PREFIX = "sh:"
    }
}
