package com.nutrirecorder.app.training

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

enum class TrainingKind(val label: String) {
    STRENGTH("Strength"), RUN("Running"), CYCLE("Cycling"), SWIM("Swimming"), WALK("Walking / hiking"), OTHER("Other")
}

/** One workout from any source. */
data class TrainingSession(
    val source: String,
    val start: Instant,
    val end: Instant,
    val kind: TrainingKind,
    val title: String,
    val kcal: Double? = null,
    val distanceM: Double? = null,
    /** App that recorded it, when known (Health Connect data origin / Samsung app id). */
    val originPackage: String? = null,
    /** Strength only: lifted volume and completed sets (LiftTracker). */
    val volumeKg: Double? = null,
    val sets: Int? = null,
) {
    val minutes: Double get() = Duration.between(start, end).seconds.coerceAtLeast(0) / 60.0
}

/** What one source returned, or why it returned nothing. */
data class SourceResult(val name: String, val sessions: Int, val message: String? = null)

data class TrainingSummary(
    val days: Int,
    val sessions: List<TrainingSession>,
    val sources: List<SourceResult>,
    val activeKcalPerDay: Double? = null,
    val stepsPerDay: Double? = null,
) {
    val weeks: Double get() = days / 7.0

    data class KindStats(val kind: TrainingKind, val count: Int, val minutes: Double, val kcal: Double?, val distanceKm: Double?)

    val byKind: List<KindStats>
        get() = sessions.groupBy { it.kind }.map { (k, list) ->
            KindStats(
                kind = k,
                count = list.size,
                minutes = list.sumOf { it.minutes },
                kcal = list.mapNotNull { it.kcal }.takeIf { it.isNotEmpty() }?.sum(),
                distanceKm = list.mapNotNull { it.distanceM }.takeIf { it.isNotEmpty() }?.sum()?.div(1000),
            )
        }.sortedByDescending { it.minutes }

    /** Plain-text summary for the AI prompt and the profile screen. */
    fun toText(zone: ZoneId = ZoneId.systemDefault()): String = buildString {
        if (sessions.isEmpty()) {
            appendLine("No workouts found in the last $days days.")
        } else {
            appendLine("Last $days days: ${sessions.size} workouts (${"%.1f".format(sessions.size / weeks)} per week).")
            byKind.forEach { s ->
                append("- ${s.kind.label}: ${s.count}× , ${(s.minutes / weeks).roundToInt()} min/week")
                s.distanceKm?.let { append(", ${"%.1f".format(it / weeks)} km/week") }
                s.kcal?.let { append(", ~${(it / weeks).roundToInt()} active kcal/week") }
                appendLine()
            }
            val fmt = DateTimeFormatter.ofPattern("EEE d MMM").withZone(zone)
            appendLine("Most recent:")
            sessions.sortedByDescending { it.start }.take(12).forEach { t ->
                append("- ${fmt.format(t.start)}: ${t.title} (${t.kind.label.lowercase()}), ${t.minutes.roundToInt()} min")
                t.distanceM?.let { append(", ${"%.1f".format(it / 1000)} km") }
                t.kcal?.let { append(", ${it.roundToInt()} kcal") }
                t.volumeKg?.takeIf { it > 0 }?.let { append(", ${it.roundToInt()} kg volume") }
                t.sets?.takeIf { it > 0 }?.let { append(", $it sets") }
                appendLine()
            }
        }
        activeKcalPerDay?.let { appendLine("Average active energy: ${it.roundToInt()} kcal/day.") }
        stepsPerDay?.let { appendLine("Average steps: ${it.roundToInt()}/day.") }
    }.trim()

    companion object {
        /** Lower number wins when two sources have the same workout. */
        private fun priority(s: TrainingSession) = when (s.source) {
            "LiftTracker" -> 0
            "Run Analyzer" -> 1
            "Samsung Health" -> 2
            else -> 3
        }

        /**
         * The same workout often reaches several sources (LiftTracker and Samsung Health both write to
         * Health Connect). Two sessions are the same when they overlap for at least half of the shorter
         * one; the copy from the richer source is kept.
         */
        fun dedupe(all: List<TrainingSession>): List<TrainingSession> {
            val kept = mutableListOf<TrainingSession>()
            for (s in all.sortedWith(compareBy({ priority(it) }, { it.start }))) {
                val dup = kept.any { k ->
                    val overlap = Duration.between(maxOf(k.start, s.start), minOf(k.end, s.end)).seconds
                    val shorter = minOf(Duration.between(k.start, k.end).seconds, Duration.between(s.start, s.end).seconds).coerceAtLeast(60)
                    overlap > 0 && overlap * 2 >= shorter
                }
                if (!dup) kept += s
            }
            return kept.sortedBy { it.start }
        }
    }
}
