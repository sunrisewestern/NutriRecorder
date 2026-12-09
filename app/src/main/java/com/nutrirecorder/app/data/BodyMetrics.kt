package com.nutrirecorder.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.nutrirecorder.app.profile.Goal
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Where a body measurement was read from. */
enum class BodySource(val label: String) { HEALTH_CONNECT("Health Connect"), SAMSUNG("Samsung Health") }

/**
 * One weigh-in or body-composition reading copied from Health Connect or Samsung Health. A reading
 * holds only the values its source recorded (Health Connect keeps weight and body fat as separate
 * records). The copy is refreshed from the source on every sync, so it is not part of backups.
 */
@Entity(tableName = "body_measurements", indices = [Index("epochDay")])
data class BodyMeasurementEntity(
    /** "<source>:<the source's own id>". */
    @PrimaryKey val id: String,
    val source: BodySource,
    val measuredAt: Long,
    /** Local day of the measurement (the zone it was taken in). */
    val epochDay: Long,
    val weightKg: Double? = null,
    val bodyFatPct: Double? = null,
    /** Skeletal muscle mass (Samsung Health). */
    val muscleKg: Double? = null,
    /** Fat-free (lean) mass. */
    val leanKg: Double? = null,
)

@Dao
interface BodyDao {
    @Query("SELECT * FROM body_measurements WHERE epochDay BETWEEN :from AND :to ORDER BY measuredAt")
    fun observeRange(from: Long, to: Long): Flow<List<BodyMeasurementEntity>>

    @Query("SELECT * FROM body_measurements WHERE epochDay BETWEEN :from AND :to ORDER BY measuredAt")
    suspend fun range(from: Long, to: Long): List<BodyMeasurementEntity>

    @Upsert suspend fun upsert(m: List<BodyMeasurementEntity>)

    @Query("DELETE FROM body_measurements WHERE id LIKE :prefix || '%' AND measuredAt >= :since AND measuredAt < :until")
    suspend fun deleteBetween(prefix: String, since: Long, until: Long)

    @Query("DELETE FROM body_measurements WHERE source = :source")
    suspend fun clear(source: BodySource)

    /**
     * Replaces the readings whose id starts with [prefix] in [since, until) with a fresh read of that
     * window, so readings edited or deleted at the source follow.
     */
    @Transaction
    suspend fun replace(prefix: String, since: Long, until: Long, m: List<BodyMeasurementEntity>) {
        deleteBetween(prefix, since, until)
        upsert(m.filter { it.id.startsWith(prefix) && it.measuredAt >= since && it.measuredAt < until })
    }
}

/** A day's body values: the mean of that day's readings (two sources often hold the same weigh-in). */
data class BodyDay(val epochDay: Long, val weightKg: Double?, val bodyFatPct: Double?, val muscleKg: Double?, val leanKg: Double?) {
    val date: LocalDate get() = LocalDate.ofEpochDay(epochDay)
}

/** How the targets worked over a stretch of days: intake against the measured change in weight. */
data class PlanCheck(
    val from: LocalDate,
    val to: LocalDate,
    val weighIns: Int,
    val firstWeight: Double,
    val lastWeight: Double,
    /** Trend (least squares over the daily weights), kg per week; null with too few weigh-ins. */
    val kgPerWeek: Double?,
    val loggedDays: Int,
    val avgIntake: Double?,
    val avgTarget: Double?,
    /** Intake that would have kept weight steady: intake minus the energy in the weight change. */
    val maintenance: Double?,
    /** The profile's planned change, kg per week (negative when losing); null without a profile goal. */
    val plannedKgPerWeek: Double?,
    val bodyFatChange: Double?,
    val muscleChange: Double?,
    val leanChange: Double?,
) {
    val spanDays: Int get() = (to.toEpochDay() - from.toEpochDay()).toInt()

    /** Daily intake that would give the planned rate, from the measured maintenance. */
    val intakeForGoal: Double? get() = if (maintenance != null && plannedKgPerWeek != null) maintenance + plannedKgPerWeek * BodyTrend.KCAL_PER_KG / 7 else null

    val verdict: String
        get() {
            val rate = kgPerWeek ?: return "Need more weigh-ins for a trend"
            val planned = plannedKgPerWeek ?: return if (abs(rate) <= TOLERANCE) "Weight steady" else if (rate < 0) "Losing weight" else "Gaining weight"
            return when {
                planned == 0.0 -> if (abs(rate) <= TOLERANCE) "On track: weight steady" else if (rate < 0) "Losing while aiming to maintain" else "Gaining while aiming to maintain"
                planned < 0 -> when {
                    rate > TOLERANCE -> "Gaining while aiming to lose"
                    rate >= 0 -> "Not losing yet"
                    rate > planned + TOLERANCE -> "Losing slower than planned"
                    rate < planned - TOLERANCE -> "Losing faster than planned"
                    else -> "On track"
                }
                else -> when {
                    rate < -TOLERANCE -> "Losing while aiming to gain"
                    rate <= 0 -> "Not gaining yet"
                    rate < planned - TOLERANCE -> "Gaining slower than planned"
                    rate > planned + TOLERANCE -> "Gaining faster than planned"
                    else -> "On track"
                }
            }
        }

    companion object { const val TOLERANCE = 0.15 }
}

object BodyTrend {
    /** Energy in a kilogram of body weight change (mixed fat and lean tissue). */
    const val KCAL_PER_KG = 7700.0
    /** Fewest days between first and last weigh-in for a rate. */
    const val MIN_SPAN_DAYS = 7
    /** Fewest days for a maintenance estimate: a week's water and glycogen swing is worth ±2000 kcal a day. */
    const val MIN_MAINTENANCE_SPAN_DAYS = 14
    private const val MIN_WEIGH_INS = 3
    /** Estimates outside this are noise (or a diary missing most food), not a maintenance. */
    private val PLAUSIBLE_MAINTENANCE = 1000.0..6000.0
    /** Readings of one value from two sources this close together are one weigh-in (Samsung Health copies to Health Connect). */
    private const val SAME_READING_MS = 5 * 60_000L

    /**
     * One value per day and field: the mean of the day's readings, after dropping copies of one
     * weigh-in that reached us through both sources.
     */
    fun daily(measurements: List<BodyMeasurementEntity>): List<BodyDay> =
        measurements.groupBy { it.epochDay }.toSortedMap().map { (day, ms) ->
            fun mean(f: (BodyMeasurementEntity) -> Double?): Double? {
                val kept = mutableListOf<BodyMeasurementEntity>()
                ms.filter { m -> f(m)?.let { it > 0 && it.isFinite() } == true }.sortedBy { it.measuredAt }.forEach { m ->
                    if (kept.none { it.source != m.source && abs(it.measuredAt - m.measuredAt) <= SAME_READING_MS }) kept += m
                }
                return kept.takeIf { it.isNotEmpty() }?.map { f(it)!! }?.average()
            }
            BodyDay(day, mean { it.weightKg }, mean { it.bodyFatPct }, mean { it.muscleKg }, mean { it.leanKg })
        }

    /** Least-squares slope of value against day, per day. */
    fun slopePerDay(points: List<Pair<Long, Double>>): Double? {
        if (points.size < 2) return null
        val mx = points.map { it.first.toDouble() }.average()
        val my = points.map { it.second }.average()
        val sxx = points.sumOf { (x, _) -> (x - mx) * (x - mx) }
        if (sxx == 0.0) return null
        return points.sumOf { (x, y) -> (x - mx) * (y - my) } / sxx
    }

    fun plannedKgPerWeek(goal: Goal?, rate: Double): Double? = when (goal) {
        null -> null
        Goal.MAINTAIN -> 0.0
        Goal.LOSE -> -abs(rate)
        Goal.GAIN -> abs(rate)
    }

    /**
     * Checks [from]..[to] (inclusive): null when there are fewer than two weigh-ins. Intake is the
     * average of logged days from the first weigh-in up to the day before the last one (what was
     * eaten between them; the last day is often still being eaten); unlogged days are left out.
     */
    fun check(
        days: List<BodyDay>,
        totals: List<DayTotal>,
        targets: List<TargetEntity>,
        dayTargets: Map<Long, DayTargetEntity>,
        from: LocalDate,
        to: LocalDate,
        plannedKgPerWeek: Double?,
    ): PlanCheck? {
        val inRange = days.filter { it.epochDay in from.toEpochDay()..to.toEpochDay() }.sortedBy { it.epochDay }
        val weights = inRange.mapNotNull { d -> d.weightKg?.let { d.epochDay to it } }
        if (weights.size < 2) return null
        val first = weights.first(); val last = weights.last()
        val span = (last.first - first.first).toInt()
        val slope = if (weights.size >= MIN_WEIGH_INS && span >= MIN_SPAN_DAYS) slopePerDay(weights) else null
        val logged = totals.filter { it.entries > 0 && it.kcal > 0 && it.epochDay >= first.first && it.epochDay < last.first }
        val avgIntake = logged.takeIf { it.isNotEmpty() }?.map { it.kcal }?.average()
        val avgTarget = logged.mapNotNull { targets.resolve(LocalDate.ofEpochDay(it.epochDay), dayTargets)?.kcal?.takeIf { k -> k > 0 } }
            .takeIf { it.isNotEmpty() }?.average()
        // Only over two weeks or more with most days logged: a gap in the diary would read as a lower maintenance.
        val enoughLogged = span > 0 && logged.size >= span * 0.6
        val maintenance = if (slope != null && avgIntake != null && enoughLogged && span >= MIN_MAINTENANCE_SPAN_DAYS) {
            (avgIntake - slope * KCAL_PER_KG).takeIf { it in PLAUSIBLE_MAINTENANCE }
        } else null
        // Body composition from the trend over its own readings (single smart-scale readings are noisy).
        fun change(f: (BodyDay) -> Double?): Double? {
            val v = inRange.mapNotNull { d -> f(d)?.let { d.epochDay to it } }
            if (v.size < MIN_WEIGH_INS) return null
            val s = v.last().first - v.first().first
            if (s < MIN_SPAN_DAYS) return null
            return slopePerDay(v)?.times(s)
        }
        return PlanCheck(
            from = LocalDate.ofEpochDay(first.first),
            to = LocalDate.ofEpochDay(last.first),
            weighIns = weights.size,
            firstWeight = first.second,
            lastWeight = last.second,
            kgPerWeek = slope?.times(7),
            loggedDays = logged.size,
            avgIntake = avgIntake,
            avgTarget = avgTarget,
            maintenance = maintenance,
            plannedKgPerWeek = plannedKgPerWeek,
            bodyFatChange = change { it.bodyFatPct },
            muscleChange = change { it.muscleKg },
            leanChange = change { it.leanKg },
        )
    }

    /**
     * For the AI: weekly averages of intake and body values for [weeks] weeks up to [today], and the
     * overall check. Null when there are no weigh-ins at all.
     */
    fun describe(
        days: List<BodyDay>,
        totals: List<DayTotal>,
        targets: List<TargetEntity>,
        dayTargets: Map<Long, DayTargetEntity>,
        today: LocalDate,
        plannedKgPerWeek: Double?,
        weeks: Int = 8,
    ): String? {
        val from = today.minusWeeks(weeks.toLong()).plusDays(1)
        val inRange = days.filter { it.epochDay in from.toEpochDay()..today.toEpochDay() }
        if (inRange.none { it.weightKg != null }) return null
        val fmt = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
        val byDay = totals.associateBy { it.epochDay }
        fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
        return buildString {
            appendLine("Today's intake is left out (the day isn't over). Logged days = days with diary entries.")
            appendLine("| Week from | Logged days | Avg intake kcal | Avg target kcal | Avg weight kg | Body fat % | Skeletal muscle kg | Lean mass kg |")
            appendLine("|---|---|---|---|---|---|---|---|")
            for (w in 0 until weeks) {
                val start = from.plusWeeks(w.toLong())
                val dates = (0L..6L).map { start.plusDays(it) }.filter { !it.isAfter(today) }
                val logged = dates.filter { it.isBefore(today) }.mapNotNull { byDay[it.toEpochDay()]?.takeIf { t -> t.entries > 0 && t.kcal > 0 } }
                val target = dates.mapNotNull { targets.resolve(it, dayTargets)?.kcal?.takeIf { k -> k > 0 } }.takeIf { it.isNotEmpty() }?.average()
                val body = inRange.filter { LocalDate.ofEpochDay(it.epochDay) in dates }
                fun avg(f: (BodyDay) -> Double?) = body.mapNotNull(f).takeIf { it.isNotEmpty() }?.average()
                val cells = listOf(
                    start.format(fmt),
                    "${logged.size}/${dates.count { it.isBefore(today) }}",
                    logged.takeIf { it.isNotEmpty() }?.map { it.kcal }?.average()?.roundToInt()?.toString() ?: "–",
                    target?.roundToInt()?.toString() ?: "–",
                    avg { it.weightKg }?.let(::f1) ?: "–",
                    avg { it.bodyFatPct }?.let(::f1) ?: "–",
                    avg { it.muscleKg }?.let(::f1) ?: "–",
                    avg { it.leanKg }?.let(::f1) ?: "–",
                )
                appendLine(cells.joinToString(" | ", "| ", " |"))
            }
            val c = check(days, totals, targets, dayTargets, from, today, plannedKgPerWeek)
            if (c != null) {
                appendLine()
                appendLine("- Weigh-ins: on ${c.weighIns} days over ${c.spanDays} days, ${f1(c.firstWeight)} kg on ${c.from.format(fmt)} → ${f1(c.lastWeight)} kg on ${c.to.format(fmt)}")
                c.kgPerWeek?.let { appendLine("- Weight trend: ${signed(it, 2)} kg per week") }
                c.plannedKgPerWeek?.let { appendLine("- Planned: ${signed(it, 2)} kg per week") }
                c.avgIntake?.let { appendLine("- Average intake on ${c.loggedDays} logged days between the weigh-ins: ${it.roundToInt()} kcal" + (c.avgTarget?.let { t -> " (target ${t.roundToInt()})" } ?: "")) }
                c.maintenance?.let { appendLine("- Maintenance estimated from intake and weight trend: ${it.roundToInt()} kcal/day") }
                c.intakeForGoal?.let { appendLine("- Intake that would give the planned rate: ${it.roundToInt()} kcal/day") }
                c.bodyFatChange?.let { appendLine("- Body fat change (trend over the readings): ${signed(it, 1)} %-points") }
                c.muscleChange?.let { appendLine("- Skeletal muscle change (trend): ${signed(it, 1)} kg") }
                c.leanChange?.let { appendLine("- Lean mass change (trend): ${signed(it, 1)} kg") }
                appendLine("- Assessment: ${c.verdict}")
            }
        }.trim()
    }

    fun signed(v: Double, decimals: Int): String = (if (v > 0) "+" else if (v < 0) "−" else "±") + String.format(Locale.US, "%.${decimals}f", abs(v))
}
