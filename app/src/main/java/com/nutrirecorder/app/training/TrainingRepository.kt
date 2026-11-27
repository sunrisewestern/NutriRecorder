package com.nutrirecorder.app.training

import com.nutrirecorder.app.health.HealthConnectManager
import com.nutrirecorder.app.health.SamsungHealthSource
import com.nutrirecorder.app.profile.AppPrefs
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.time.Duration
import java.time.Instant

/** Collects recent training from every source the user switched on, without double counting. */
class TrainingRepository(
    private val hc: HealthConnectManager,
    private val samsung: SamsungHealthSource,
    private val prefs: AppPrefs,
) {
    suspend fun summary(days: Int = 28): TrainingSummary = coroutineScope {
        val until = Instant.now()
        val since = until.minus(Duration.ofDays(days.toLong()))
        val hcGranted = if (prefs.useHealthConnect && hc.isAvailable) hc.grantedPermissions() else emptySet()

        val hcJob = async {
            if (!prefs.useHealthConnect) null
            else if (!hc.isAvailable) SourceResult("Health Connect", 0, "Not available on this phone") to emptyList()
            else if (HealthConnectManager.READ_EXERCISE !in hcGranted) SourceResult("Health Connect", 0, "Allow exercise access in Settings") to emptyList()
            else runCatching { hc.readSessions(since, until, hcGranted) }
                .fold({ SourceResult("Health Connect", it.size) to it }, { SourceResult("Health Connect", 0, it.message ?: "Read failed") to emptyList() })
        }
        val samsungJob = async {
            if (!prefs.useSamsung) null
            else if (!samsung.isInstalled) SourceResult("Samsung Health", 0, "Samsung Health isn't installed") to emptyList()
            else runCatching { samsung.readSessions(since, until) }
                .fold({ SourceResult("Samsung Health", it.size, if (it.isEmpty()) "No workouts (check permission / developer mode)" else null) to it },
                    { SourceResult("Samsung Health", 0, samsungError(it)) to emptyList() })
        }

        val results = listOfNotNull(hcJob.await(), samsungJob.await())
        val active = hc.activeKcal(since, until, hcGranted)?.takeIf { it > 0 }?.div(days)
        val steps = hc.steps(since, until, hcGranted)?.takeIf { it > 0 }?.toDouble()?.div(days)
        TrainingSummary(
            days = days,
            sessions = TrainingSummary.dedupe(results.flatMap { it.second }),
            sources = results.map { it.first },
            activeKcalPerDay = active,
            stepsPerDay = steps,
        )
    }

    private fun samsungError(e: Throwable): String {
        val name = e.javaClass.simpleName
        return when {
            "Resolvable" in name -> "Samsung Health needs an update, sign-in or developer mode"
            "Platform" in name -> "Samsung Health isn't ready (developer mode for data read on?)"
            else -> e.message ?: name
        }
    }
}
