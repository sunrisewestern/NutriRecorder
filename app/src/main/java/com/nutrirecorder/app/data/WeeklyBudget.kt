package com.nutrirecorder.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sign

/** The weekly budget switch and where a week starts. Off by default. */
data class WeeklySettings(val enabled: Boolean = false, val weekStart: DayOfWeek = DayOfWeek.MONDAY)

/** Your choice for one day of the weekly budget; with no row the day counts once it looks fully logged. */
enum class DayCount { COUNTED, LEFT_OUT }

/** A day you marked as counted (fully logged) or left out of the weekly budget. */
@Entity(tableName = "day_status")
data class DayStatusEntity(
    @PrimaryKey val epochDay: Long,
    val status: DayCount,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** One day of the week in the budget. [eaten] is kcal; [planned] is null before any targets. */
data class BudgetDay(
    val date: LocalDate,
    val planned: Double?,
    val eaten: Double,
    val status: DayCount?,
    /** Before the day the budget is for, so its intake counts (or could). */
    val past: Boolean,
    val counted: Boolean,
)

/**
 * Today's share of the week: the plan for the day (weekday plan or the day's own target), plus
 * what earlier days of the week left under (or ran over), spread over the days still to come and
 * capped. Protein stays as planned; the change goes to carbs and fat in the plan's proportion.
 */
data class WeeklyBudget(
    val day: LocalDate,
    val weekStart: LocalDate,
    val days: List<BudgetDay>,
    /** The day's target without the weekly change. */
    val planned: ResolvedTarget,
    /** The day's target with it (same as [planned] when there is no change). */
    val target: ResolvedTarget,
    /**
     * The weekday plan plus the weekly share, as if the day had no target of its own: where a
     * change for this day (by you or the AI) starts from.
     */
    val weeklyPlan: ResolvedTarget = target,
    /** The weekly share in [weeklyPlan], even when the day's own target holds [adjust] at 0. */
    val share: Double,
    /** Sum of the week's planned kcal. */
    val budget: Double,
    /** Planned minus eaten over the counted earlier days: above zero = under so far. */
    val balance: Double,
    /** This day (today, when looking ahead) and the ones after it in the week. */
    val daysLeft: Int,
    /** Today's kcal change (rounded to 10, within ±[cap]). */
    val adjust: Double,
    /** The most the day can move, a multiple of 10. */
    val cap: Double,
    /** Why there is no change (the day has its own target, is left out, or is still to come). */
    val heldBy: String? = null,
) {
    val weekEnd: LocalDate get() = weekStart.plusDays(6)

    /** What is left of the budget for this day and the rest of the week. */
    val leftForRest: Double get() = days.filter { !it.past }.sumOf { it.planned ?: 0.0 } + balance

    val capped: Boolean get() = daysLeft > 0 && abs(balance / daysLeft) > cap + 5

    /** "+90 kcal: 360 under so far this week" (or why there is no change). */
    fun note(): String? {
        if (heldBy != null) return null
        if (adjust == 0.0) return if (days.any { it.past && it.counted }) "On track this week" else null
        val sign = if (adjust > 0) "+" else "−"
        val how = if (balance > 0) "under" else "over"
        val most = if (capped) " (the most for a day)" else ""
        return "$sign${fmtKcalPlain(abs(adjust))} kcal$most: ${fmtKcalPlain(abs(balance))} $how so far this week"
    }

    /** For the AI: the week so far and how the day's planned target was worked out. Day names in English. */
    fun describe(): String = buildString {
        appendLine(
            "My weekly calorie budget is on. The week runs ${en(weekStart)} to ${en(weekEnd)}; its budget is the sum of each day's plan, " +
                "${fmtKcalPlain(budget)} kcal this week. The app spreads what earlier days left under (or ran over) across the days left, " +
                "at most ±${fmtKcalPlain(cap)} kcal a day, with protein unchanged. Only days that look fully logged count.",
        )
        val earlier = days.filter { it.past }
        if (earlier.isEmpty()) {
            appendLine("This is the first day of the week.")
        } else {
            appendLine("Earlier days this week:")
            earlier.forEach { d ->
                val state = when {
                    d.counted -> "counted"
                    d.status == DayCount.LEFT_OUT -> "left out"
                    else -> "not counted, looks unfinished"
                }
                appendLine("- ${en(d.date)}: ate ${fmtKcalPlain(d.eaten)} of ${d.planned?.let(::fmtKcalPlain) ?: "no"} kcal planned ($state)")
            }
            val how = when {
                abs(balance) < 1 -> "on budget"
                balance > 0 -> "${fmtKcalPlain(balance)} kcal under"
                else -> "${fmtKcalPlain(-balance)} kcal over"
            }
            appendLine("Counted days so far: $how. $daysLeft ${if (daysLeft == 1) "day" else "days"} left including this one.")
        }
        if (share != 0.0) {
            appendLine("The planned targets above already include ${DayAdjust.signed(share)} kcal from the weekly budget (carbs and fat).")
        } else {
            appendLine("No weekly change on this day" + (heldBy?.let { " ($it)" } ?: "") + ".")
        }
    }

    companion object {
        /** Change at most this much a day… */
        const val MAX_KCAL = 300.0
        /** …and at most this share of the day's plan. */
        const val MAX_SHARE = 0.15
        /** An earlier day counts by itself once it reaches this share of its plan (else it looks unfinished). */
        const val AUTO_COUNT_SHARE = 0.7

        fun weekStart(day: LocalDate, first: DayOfWeek): LocalDate = day.with(TemporalAdjusters.previousOrSame(first))

        /** Whether a finished day counts: your mark, else whether it reached [AUTO_COUNT_SHARE] of its plan. */
        fun counts(plan: Double?, eaten: Double, status: DayCount?): Boolean = plan != null && when (status) {
            DayCount.COUNTED -> true
            DayCount.LEFT_OUT -> false
            null -> eaten >= plan * AUTO_COUNT_SHARE
        }

        /**
         * For the AI setting targets: how the last [weeks] full weeks went against their plans (counted
         * days only) and which weekdays tend to run over or under. Null when it's off or nothing counts.
         */
        fun history(
            today: LocalDate,
            settings: WeeklySettings,
            targets: List<TargetEntity>,
            dayTargets: Map<Long, DayTargetEntity>,
            eaten: Map<Long, Double>,
            statuses: Map<Long, DayCount>,
            weeks: Int = 4,
        ): String? {
            if (!settings.enabled) return null
            val thisWeek = weekStart(today, settings.weekStart)
            data class Day(val date: LocalDate, val plan: Double, val eaten: Double)
            val byWeek = (weeks downTo 1).map { w ->
                val start = thisWeek.minusWeeks(w.toLong())
                start to (0L until 7L).mapNotNull { i ->
                    val d = start.plusDays(i)
                    val plan = targets.resolve(d, dayTargets)?.budgetKcal
                    val kcal = eaten[d.toEpochDay()] ?: 0.0
                    if (plan != null && counts(plan, kcal, statuses[d.toEpochDay()])) Day(d, plan, kcal) else null
                }
            }
            val all = byWeek.flatMap { it.second }
            fun signedKcal(v: Double) = (if (v >= 0) "+" else "−") + fmtKcalPlain(abs(v))
            return buildString {
                appendLine(
                    "My weekly calorie budget is on (weeks start on ${settings.weekStart.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}): " +
                        "each day's calories move by up to ±${MAX_KCAL.roundToInt()} kcal (${(MAX_SHARE * 100).roundToInt()} % of the day's plan) " +
                        "so the week lands on the sum of its daily plans. Protein isn't changed.",
                )
                appendLine("The last $weeks weeks, counting only fully logged days (eaten vs planned):")
                byWeek.forEach { (start, list) ->
                    val label = "Week from ${en(start)}"
                    if (list.isEmpty()) appendLine("- $label: no fully logged days")
                    else {
                        val diff = list.sumOf { it.eaten - it.plan }
                        appendLine(
                            "- $label: ${list.size} days, ${fmtKcalPlain(list.sumOf { it.eaten })} of ${fmtKcalPlain(list.sumOf { it.plan })} kcal " +
                                "(${signedKcal(diff)}, ${signedKcal(diff / list.size)} a day)",
                        )
                    }
                }
                val byWeekday = all.groupBy { it.date.dayOfWeek }
                if (all.isNotEmpty()) appendLine(
                    "Average by weekday (eaten minus plan): " + DayOfWeek.entries.mapNotNull { d ->
                        byWeekday[d]?.let { l -> "${d.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)} ${signedKcal(l.sumOf { it.eaten - it.plan } / l.size)} (${l.size})" }
                    }.joinToString(", ") + ".",
                )
            }.trimEnd()
        }

        /**
         * The budget for [day], or null when it's off or [day] has no targets. [eaten] is kcal by
         * epoch day, [statuses] your marks by epoch day. Days after [today] get no change.
         */
        fun compute(
            day: LocalDate,
            today: LocalDate,
            settings: WeeklySettings,
            targets: List<TargetEntity>,
            dayTargets: Map<Long, DayTargetEntity>,
            eaten: Map<Long, Double>,
            statuses: Map<Long, DayCount>,
        ): WeeklyBudget? {
            if (!settings.enabled) return null
            val planned = targets.resolve(day, dayTargets) ?: return null
            val plan = targets.resolve(day, dayTargets - day.toEpochDay()) ?: return null
            val start = weekStart(day, settings.weekStart)
            // Days before this one count; when looking ahead, only days before today can.
            val cutoff = minOf(day, today)
            val days = (0L until 7L).map { i ->
                val d = start.plusDays(i)
                val plan = targets.resolve(d, dayTargets)?.budgetKcal
                val kcal = eaten[d.toEpochDay()] ?: 0.0
                val status = statuses[d.toEpochDay()]
                val past = d < cutoff
                val counted = past && counts(plan, kcal, status)
                BudgetDay(d, plan, kcal, status, past, counted)
            }
            val balance = days.filter { it.counted }.sumOf { (it.planned ?: 0.0) - it.eaten }
            val daysLeft = days.count { !it.past }
            val cap = floor(minOf(MAX_KCAL, plan.kcal * MAX_SHARE) / 10) * 10
            val noShare = day > today || statuses[day.toEpochDay()] == DayCount.LEFT_OUT
            val heldBy = when {
                day > today -> "Changes start on the day itself"
                statuses[day.toEpochDay()] == DayCount.LEFT_OUT -> "Left out of the weekly budget"
                planned.basis == TargetBasis.DAY -> "This day has its own target"
                else -> null
            }
            // Rounded to 10 the same way up and down (half away from zero), then kept within the cap.
            val perDay = balance / daysLeft
            val rounded = sign(perDay) * (abs(perDay) / 10).roundToLong() * 10
            val share = if (noShare) 0.0 else rounded.coerceIn(-cap, cap) + 0.0
            val adjust = if (heldBy != null) 0.0 else share
            val budget = WeeklyBudget(
                day = day, weekStart = start, days = days, planned = planned, target = planned,
                budget = days.sumOf { it.planned ?: 0.0 }, balance = balance, daysLeft = daysLeft,
                adjust = adjust, cap = cap, heldBy = heldBy, weeklyPlan = plan, share = share,
            )
            val weeklyPlan = if (share == 0.0) plan else plan.withWeekly(share).copy(weeklyNote = budget.copy(adjust = share, heldBy = null).note())
            return budget.copy(target = if (adjust == 0.0) planned else weeklyPlan, weeklyPlan = weeklyPlan)
        }
    }
}

/**
 * What this day adds to the weekly budget: its target, less the weekly share a day target
 * already carried when it was set (that share is the week's own difference, not a new budget).
 */
val ResolvedTarget.budgetKcal: Double get() = kcal - (dayTarget?.weeklyKcal ?: 0.0)

/** [this] with [kcal] more (or less), split over carbs and fat as the plan splits them; protein unchanged. */
internal fun ResolvedTarget.withWeekly(kcal: Double): ResolvedTarget {
    val carbKcal = carbs * 4
    val fatKcal = fat * 9
    val carbShare = if (carbKcal + fatKcal > 0) carbKcal / (carbKcal + fatKcal) else 1.0
    return copy(
        kcal = (this.kcal + kcal).coerceAtLeast(0.0),
        carbs = (carbs + kcal * carbShare / 4).coerceAtLeast(0.0),
        fat = (fat + kcal * (1 - carbShare) / 9).coerceAtLeast(0.0),
        weeklyAdjust = kcal,
    )
}

/** "Mon 30 Nov" in English, for AI prompts. */
private fun en(d: LocalDate): String = d.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH))

private fun fmtKcalPlain(v: Double): String = java.text.NumberFormat.getIntegerInstance().format(v.roundToInt())
