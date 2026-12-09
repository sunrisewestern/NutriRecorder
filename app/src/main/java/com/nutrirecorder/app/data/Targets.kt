package com.nutrirecorder.app.data

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/** How one weekday differs from the base targets: amounts added (or, when negative, taken off). */
data class DayAdjust(
    val kcal: Double = 0.0,
    val protein: Double = 0.0,
    val carbs: Double = 0.0,
    val fat: Double = 0.0,
    val fiber: Double = 0.0,
) {
    val isZero: Boolean get() = kcal == 0.0 && protein == 0.0 && carbs == 0.0 && fat == 0.0 && fiber == 0.0

    /** "+500 kcal, carbs +110 g" */
    fun summary(): String = buildList {
        if (kcal != 0.0) add("${signed(kcal)} kcal")
        if (protein != 0.0) add("protein ${signed(protein)} g")
        if (carbs != 0.0) add("carbs ${signed(carbs)} g")
        if (fat != 0.0) add("fat ${signed(fat)} g")
        if (fiber != 0.0) add("fibre ${signed(fiber)} g")
    }.joinToString(", ")

    companion object {
        fun signed(v: Double): String = v.roundToInt().let { if (it > 0) "+$it" else "$it" }
    }
}

/**
 * Per-weekday changes to the daily targets (e.g. Sunday is the long-run day: +600 kcal, mostly
 * carbs). Stored with each target version, so past days keep the plan that applied then; a new
 * set of base targets carries the plan over because it is stored as differences.
 */
data class WeekdayPlan(val days: Map<DayOfWeek, DayAdjust> = emptyMap(), val note: String = "") {
    val isEmpty: Boolean get() = days.values.all { it.isZero }

    operator fun get(d: DayOfWeek): DayAdjust = days[d] ?: DayAdjust()

    fun with(d: DayOfWeek, a: DayAdjust): WeekdayPlan = copy(days = (days + (d to a)).filterValues { !it.isZero })

    /** "Sun +600 kcal · Sat +200 kcal" */
    fun summary(): String = DayOfWeek.entries.filter { !get(it).isZero }
        .joinToString(" · ") { "${shortName(it)} ${get(it).summary()}" }

    fun encode(): String {
        if (isEmpty && note.isBlank()) return ""
        val o = JSONObject()
        days.filterValues { !it.isZero }.forEach { (d, a) ->
            fun f(v: Double) = if (v.isFinite()) v else 0.0
            o.put(d.name, JSONObject().apply {
                put("kcal", f(a.kcal)); put("protein", f(a.protein)); put("carbs", f(a.carbs)); put("fat", f(a.fat)); put("fiber", f(a.fiber))
            })
        }
        if (note.isNotBlank()) o.put("note", note)
        return o.toString()
    }

    companion object {
        fun shortName(d: DayOfWeek): String = d.getDisplayName(TextStyle.SHORT, Locale.getDefault())

        fun decode(s: String): WeekdayPlan {
            if (s.isBlank()) return WeekdayPlan()
            val o = runCatching { JSONObject(s) }.getOrNull() ?: return WeekdayPlan()
            fun JSONObject.num(k: String) = optDouble(k, 0.0).takeIf { it.isFinite() } ?: 0.0
            val days = DayOfWeek.entries.mapNotNull { d ->
                val a = o.optJSONObject(d.name) ?: return@mapNotNull null
                DayAdjust(a.num("kcal"), a.num("protein"), a.num("carbs"), a.num("fat"), a.num("fiber")).takeIf { !it.isZero }?.let { d to it }
            }.toMap()
            return WeekdayPlan(days, if (o.isNull("note")) "" else o.optString("note", ""))
        }
    }
}

/** Where a day's target comes from. */
enum class TargetBasis { PLAN, WEEKDAY, DAY }

/** The target that applies on one day, with why it differs from the base (if it does). */
data class ResolvedTarget(
    val kcal: Double,
    val protein: Double,
    val carbs: Double,
    val fat: Double,
    val fiber: Double?,
    val base: TargetEntity,
    val basis: TargetBasis,
    val dayTarget: DayTargetEntity? = null,
    /** kcal added (or taken off) by the weekly budget; already in the numbers above. */
    val weeklyAdjust: Double = 0.0,
    /** The weekly budget's reason ("+90 kcal: 360 under so far this week"), when it changed the day. */
    val weeklyNote: String? = null,
) {
    /** The weekday plan's values for that day, i.e. what [dayTarget] replaced. */
    fun planned(day: LocalDate): ResolvedTarget = base.forWeekday(day.dayOfWeek)

    /** For screens that show one set of numbers (Today, Trends, the export). */
    fun asEntity(): TargetEntity = base.copy(
        kcal = kcal, protein = protein, carbs = carbs, fat = fat, fiber = fiber,
        source = dayTarget?.source ?: base.source,
        note = dayTarget?.note?.takeIf { it.isNotBlank() } ?: base.note,
        // Already applied: these numbers are for that one day.
        weekdays = "",
    )

    fun label(day: LocalDate): String? = listOfNotNull(planLabel(day), weeklyNote).joinToString(" · ").ifBlank { null }

    /** Why the plan for [day] differs from the base targets, without the weekly change. */
    fun planLabel(day: LocalDate): String? = when (basis) {
        TargetBasis.PLAN -> null
        TargetBasis.WEEKDAY -> "${day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())} plan: ${base.weekdayPlan[day.dayOfWeek].summary()}"
        TargetBasis.DAY -> if (dayTarget?.source == TargetSource.AI) "Adjusted for this day by AI" else "Changed for this day"
    }
}

/** Base values plus the weekday change, never below zero. */
fun TargetEntity.forWeekday(d: DayOfWeek): ResolvedTarget {
    // A fibre change can't apply without a base fibre target.
    val a = weekdayPlan[d].let { if (fiber == null) it.copy(fiber = 0.0) else it }
    return ResolvedTarget(
        kcal = (kcal + a.kcal).coerceAtLeast(0.0),
        protein = (protein + a.protein).coerceAtLeast(0.0),
        carbs = (carbs + a.carbs).coerceAtLeast(0.0),
        fat = (fat + a.fat).coerceAtLeast(0.0),
        fiber = fiber?.let { (it + a.fiber).coerceAtLeast(0.0) },
        base = this,
        basis = if (a.isZero) TargetBasis.PLAN else TargetBasis.WEEKDAY,
    )
}

/**
 * The target for [day] from a list sorted by effectiveFromDay: that day's own target if it has
 * one, else the targets that applied then plus their weekday change. Null before any targets.
 */
fun List<TargetEntity>.resolve(day: LocalDate, dayTargets: Map<Long, DayTargetEntity> = emptyMap()): ResolvedTarget? {
    val base = targetFor(day.toEpochDay()) ?: return null
    val own = dayTargets[day.toEpochDay()]
    return if (own != null) {
        ResolvedTarget(own.kcal, own.protein, own.carbs, own.fat, own.fiber ?: base.forWeekday(day.dayOfWeek).fiber, base, TargetBasis.DAY, own)
    } else {
        base.forWeekday(day.dayOfWeek)
    }
}
