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
    /** kcal the day's own target (yours or the AI's) adds to its plan; the week gives it back. */
    val change: Double = 0.0,
)

/**
 * Today's share of the week: the plan for the day (weekday plan, plus the day's own change when it
 * has one), plus what earlier days of the week left under (or ran over) less the changes set for
 * this day and the ones after it, spread over the days still to come and capped. A day's own
 * change doesn't grow the week's budget: the days left (that day included) give it back. Protein
 * stays as planned; the weekly change goes to carbs and fat in the plan's proportion.
 */
data class WeeklyBudget(
    val day: LocalDate,
    val weekStart: LocalDate,
    val days: List<BudgetDay>,
    /** The day's target without the weekly change (the plan, plus the day's own change). */
    val planned: ResolvedTarget,
    /** The day's target with it (same as [planned] when there is no change). */
    val target: ResolvedTarget,
    /**
     * The weekday plan plus the weekly share, as if the day had no change of its own: where a
     * change for this day (by you or the AI) starts from.
     */
    val weeklyPlan: ResolvedTarget = target,
    /** The weekly share in [weeklyPlan]: without this day's own change (0 when the day gets none). */
    val share: Double,
    /** Sum of the week's planned kcal. */
    val budget: Double,
    /** Planned minus eaten over the counted earlier days: above zero = under so far. */
    val balance: Double,
    /** This day (today, when looking ahead) and the ones after it in the week. */
    val daysLeft: Int,
    /** Today's kcal change (rounded to 10, within ±[cap]), with the days' own changes given back. */
    val adjust: Double,
    /** The most the day can move, a multiple of 10. */
    val cap: Double,
    /** Why there is no change (the day is left out or still to come). */
    val heldBy: String? = null,
    /** kcal this day's own target adds to its plan. */
    val change: Double = 0.0,
    /** The own changes of this day and the ones after it, which the week gives back. */
    val reserved: Double = 0.0,
    /**
     * Where an edit of this day starts from, in the terms it is saved in (with [share]): the
     * day's own target with [share] in place of [adjust], or [weeklyPlan] without one.
     */
    val editFrom: ResolvedTarget = weeklyPlan,
) {
    val weekEnd: LocalDate get() = weekStart.plusDays(6)

    /** What is left of the budget for this day and the rest of the week. */
    val leftForRest: Double get() = days.filter { !it.past }.sumOf { it.planned ?: 0.0 } + balance

    val capped: Boolean get() = daysLeft > 0 && abs(roundTo10((balance - reserved) / daysLeft)) > cap

    /** "+90 kcal: 360 under so far this week", "−50 kcal: this day's +200 kcal spread over the week" (or why there is no change). */
    fun note(): String? {
        if (heldBy != null) return null
        if (adjust == 0.0) return if (days.any { it.past && it.counted } || reserved != 0.0) "On track this week" else null
        val sign = if (adjust > 0) "+" else "−"
        val most = if (capped) " (the most for a day)" else ""
        val why = listOfNotNull(
            if (abs(balance) >= 1) "${fmtKcalPlain(abs(balance))} ${if (balance > 0) "under" else "over"} so far this week" else null,
            changesText(),
        ).joinToString(", ")
        return "$sign${fmtKcalPlain(abs(adjust))} kcal$most: $why"
    }

    /** "this day's +200 kcal spread over the week", or null without own changes ahead. */
    fun changesText(): String? = when {
        reserved == 0.0 -> null
        days.none { !it.past && it.date != day && it.change != 0.0 && it.status != DayCount.LEFT_OUT } ->
            "this day's ${DayAdjust.signed(change)} kcal spread over the week"
        else -> "${DayAdjust.signed(reserved)} kcal of day changes spread over the week"
    }

    /**
     * The kcal this day would end up with if its own target were set to [kcal] (starting from
     * [weeklyPlan]): the week gives part of the change back, this day included.
     */
    fun dayKcalWith(kcal: Double): Double {
        if (heldBy != null) return kcal
        val newChange = kcal - weeklyPlan.kcal
        val newShare = spreadShare(balance - (reserved - change) - newChange, daysLeft, cap)
        return kcal - share + newShare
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
                val changed = if (d.change != 0.0) ", changed for that day by ${DayAdjust.signed(d.change)} kcal" else ""
                appendLine("- ${en(d.date)}: ate ${fmtKcalPlain(d.eaten)} of ${d.planned?.let(::fmtKcalPlain) ?: "no"} kcal planned ($state$changed)")
            }
            val how = when {
                abs(balance) < 1 -> "on budget"
                balance > 0 -> "${fmtKcalPlain(balance)} kcal under"
                else -> "${fmtKcalPlain(-balance)} kcal over"
            }
            appendLine("Counted days so far: $how. $daysLeft ${if (daysLeft == 1) "day" else "days"} left including this one.")
        }
        val others = days.filter { !it.past && it.date != day && it.change != 0.0 && it.status != DayCount.LEFT_OUT }
        if (others.isNotEmpty()) {
            appendLine(
                "Days still to come already have their own changes, which the days left give back: " +
                    others.joinToString(", ") { "${en(it.date)} ${DayAdjust.signed(it.change)} kcal" } + ".",
            )
        }
        if (share != 0.0) {
            appendLine("The planned targets above already include ${DayAdjust.signed(share)} kcal from the weekly budget (carbs and fat).")
        } else {
            appendLine("No weekly change on this day" + (heldBy?.let { " ($it)" } ?: "") + ".")
        }
        if (heldBy == null && daysLeft > 1) {
            appendLine(
                "A change to this day doesn't grow the week's budget: the app spreads it over the $daysLeft days left, this one included " +
                    "(at most ±${fmtKcalPlain(cap)} kcal a day), so this day keeps most of it and the following days give back the rest.",
            )
        } else if (heldBy == null && daysLeft == 1) {
            appendLine(
                "This is the last day of the week: no later day can give a change back, so the app takes it back out of this day " +
                    "(up to ±${fmtKcalPlain(cap)} kcal) and the calories end up where the week needs them. Say so in the reason.",
            )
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
                    val plan = targets.resolve(d)?.kcal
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
            val plan = targets.resolve(day) ?: return null
            val own = dayTargets[day.toEpochDay()]
            // The day's own target without the weekly share it carried when set: the plan plus your (or the AI's) change.
            val resolved = targets.resolve(day, dayTargets)!!
            val planned = if (own != null) resolved.withWeekly(-own.weeklyKcal, split = plan).copy(weeklyAdjust = 0.0) else resolved
            val start = weekStart(day, settings.weekStart)
            // Days before this one count; when looking ahead, only days before today can.
            val cutoff = minOf(day, today)
            val days = (0L until 7L).map { i ->
                val d = start.plusDays(i)
                // The week's budget is the plain plan: a day's own change is given back, not added.
                val plan = targets.resolve(d)?.kcal
                val change = dayTargets[d.toEpochDay()]?.let { t -> plan?.let { t.kcal - t.weeklyKcal - it } } ?: 0.0
                val kcal = eaten[d.toEpochDay()] ?: 0.0
                val status = statuses[d.toEpochDay()]
                val past = d < cutoff
                // "Looks fully logged" against what the day was set to, its own change included.
                val counted = past && counts(plan?.plus(change), kcal, status)
                BudgetDay(d, plan, kcal, status, past, counted, change)
            }
            val balance = days.filter { it.counted }.sumOf { (it.planned ?: 0.0) - it.eaten }
            val daysLeft = days.count { !it.past }
            val reserved = days.filter { !it.past && it.status != DayCount.LEFT_OUT }.sumOf { it.change }
            val change = days.first { it.date == day }.change
            val ownReserved = if (statuses[day.toEpochDay()] == DayCount.LEFT_OUT) 0.0 else change
            val cap = floor(minOf(MAX_KCAL, plan.kcal * MAX_SHARE) / 10) * 10
            val heldBy = when {
                day > today -> "Changes start on the day itself"
                statuses[day.toEpochDay()] == DayCount.LEFT_OUT -> "Left out of the weekly budget"
                else -> null
            }
            val adjust = if (heldBy != null) 0.0 else spreadShare(balance - reserved, daysLeft, cap)
            // Where a change for this day starts from: the week's share as if the day had none of its own.
            val share = if (heldBy != null) 0.0 else spreadShare(balance - (reserved - ownReserved), daysLeft, cap)
            val budget = WeeklyBudget(
                day = day, weekStart = start, days = days, planned = planned, target = planned,
                budget = days.sumOf { it.planned ?: 0.0 }, balance = balance, daysLeft = daysLeft,
                adjust = adjust, cap = cap, heldBy = heldBy, weeklyPlan = plan, share = share,
                change = change, reserved = reserved,
            )
            val startNote = budget.copy(adjust = share, change = 0.0, reserved = reserved - ownReserved).note()
            val weeklyPlan = if (share == 0.0) plan else plan.withWeekly(share).copy(weeklyNote = startNote)
            val note = if (adjust == 0.0) null else budget.note()
            // From the saved numbers in one step, so a day whose share hasn't moved keeps them exactly.
            val target = when {
                own != null -> resolved.withWeekly(adjust - own.weeklyKcal, split = plan).copy(weeklyAdjust = adjust, weeklyNote = note)
                adjust == 0.0 -> planned
                else -> planned.withWeekly(adjust).copy(weeklyNote = note)
            }
            val editFrom = if (own != null) resolved.withWeekly(share - own.weeklyKcal, split = plan).copy(weeklyAdjust = share) else weeklyPlan
            return budget.copy(target = target, weeklyPlan = weeklyPlan, editFrom = editFrom)
        }
    }
}

/** [kcal] spread over [daysLeft] days, rounded to 10 the same way up and down (half away from zero), within ±[cap]. */
private fun spreadShare(kcal: Double, daysLeft: Int, cap: Double): Double =
    if (daysLeft <= 0) 0.0 else roundTo10(kcal / daysLeft).coerceIn(-cap, cap) + 0.0

private fun roundTo10(v: Double): Double = sign(v) * (abs(v) / 10).roundToLong() * 10

/** [this] with [kcal] more (or less), split over carbs and fat as [split] (the plan) splits them; protein unchanged. */
internal fun ResolvedTarget.withWeekly(kcal: Double, split: ResolvedTarget = this): ResolvedTarget {
    val carbKcal = split.carbs * 4
    val fatKcal = split.fat * 9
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
