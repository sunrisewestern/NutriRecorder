package com.nutrirecorder.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nutrirecorder.app.data.DayTotal
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.data.DayTargetEntity
import com.nutrirecorder.app.data.ResolvedTarget
import com.nutrirecorder.app.data.resolve
import java.time.YearMonth
import com.nutrirecorder.app.ui.theme.CarbsColor
import com.nutrirecorder.app.ui.theme.FatColor
import com.nutrirecorder.app.ui.theme.FiberColor
import com.nutrirecorder.app.ui.theme.ProteinColor
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

/** Averages over the days that have entries; days without any are "not logged", not zero. */
data class TrendStats(
    val days: Int,
    val logged: Int,
    val avgKcal: Double,
    val avgProtein: Double,
    val avgCarbs: Double,
    val avgFat: Double,
    val avgFiber: Double?,
    /** Logged days within ±10 % of that day's calorie target. */
    val onTarget: Int,
    val withTarget: Int,
) {
    companion object {
        fun of(totals: List<DayTotal>, targets: List<TargetEntity>, days: Int, dayTargets: Map<Long, DayTargetEntity> = emptyMap()): TrendStats {
            val logged = totals.filter { it.entries > 0 }
            val n = logged.size.coerceAtLeast(1)
            // Each day against its own target (weekday plan and one-day changes included).
            val withTarget = logged.mapNotNull { d -> targets.resolve(LocalDate.ofEpochDay(d.epochDay), dayTargets)?.let { d to it } }
            return TrendStats(
                days = days,
                logged = logged.size,
                avgKcal = logged.sumOf { it.kcal } / n,
                avgProtein = logged.sumOf { it.protein } / n,
                avgCarbs = logged.sumOf { it.carbs } / n,
                avgFat = logged.sumOf { it.fat } / n,
                avgFiber = logged.mapNotNull { it.fiber }.takeIf { it.isNotEmpty() }?.let { it.sum() / n },
                onTarget = withTarget.count { (d, t) -> t.kcal > 0 && abs(d.kcal - t.kcal) / t.kcal <= 0.10 },
                withTarget = withTarget.size,
            )
        }
    }
}

/** How a day went against its calorie target (±10 % counts as on target). */
enum class DayStatus { ON_TARGET, UNDER, OVER, NO_TARGET, NOT_LOGGED }

fun dayStatus(total: DayTotal?, target: ResolvedTarget?): DayStatus = when {
    total == null || total.entries == 0 -> DayStatus.NOT_LOGGED
    target == null || target.kcal <= 0 -> DayStatus.NO_TARGET
    total.kcal < target.kcal * 0.9 -> DayStatus.UNDER
    total.kcal > target.kcal * 1.1 -> DayStatus.OVER
    else -> DayStatus.ON_TARGET
}

@Composable
fun TrendsScreen(vm: DiaryViewModel, onOpenDay: (LocalDate) -> Unit = {}) {
    val days by vm.trendDays.collectAsStateWithLifecycle()
    val totals by vm.trend.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()
    val dayTargets by vm.dayTargets.collectAsStateWithLifecycle()
    val month by vm.calendarMonth.collectAsStateWithLifecycle()
    val monthTotals by vm.calendarTotals.collectAsStateWithLifecycle()
    val weekStart by vm.weekStart.collectAsStateWithLifecycle()
    val body by vm.bodyWindow.collectAsStateWithLifecycle()
    val checkTotals by vm.checkTotals.collectAsStateWithLifecycle()
    val bodySync by vm.bodySync.collectAsStateWithLifecycle()
    // Reads new weigh-ins when Trends opens (at most every few minutes).
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.syncBody(force = false) }
    TrendsContent(
        days, totals, targets, LocalDate.now(), vm::setTrendDays,
        dayTargets = dayTargets,
        month = month,
        monthTotals = monthTotals,
        onMonth = vm::shiftCalendarMonth,
        onOpenDay = onOpenDay,
        weekStart = weekStart,
        body = body,
        checkTotals = checkTotals,
        plannedKgPerWeek = bodySync.plannedKgPerWeek,
        bodyNote = bodySync.note,
        bodySyncing = bodySync.running,
        onSyncBody = { vm.syncBody(force = true) },
    )
}

@Composable
fun TrendsContent(
    days: Int,
    totals: List<DayTotal>,
    targets: List<TargetEntity>,
    today: LocalDate,
    onDays: (Int) -> Unit,
    dayTargets: Map<Long, DayTargetEntity> = emptyMap(),
    month: YearMonth? = null,
    monthTotals: List<DayTotal> = emptyList(),
    onMonth: (Long) -> Unit = {},
    onOpenDay: (LocalDate) -> Unit = {},
    weekStart: java.time.DayOfWeek = java.time.DayOfWeek.MONDAY,
    /** Weigh-ins for the last [BODY_WINDOW_DAYS] days; null hides the weight card. */
    body: List<com.nutrirecorder.app.data.BodyMeasurementEntity>? = null,
    /** Diary totals for the same window (the plan check looks back at least [MIN_CHECK_DAYS] days). */
    checkTotals: List<DayTotal> = emptyList(),
    plannedKgPerWeek: Double? = null,
    bodyNote: String? = null,
    bodySyncing: Boolean = false,
    onSyncBody: () -> Unit = {},
) {
    val options = listOf(7, 30, 90)
    val stats = TrendStats.of(totals, targets, days, dayTargets)
    val byDay = totals.associateBy { it.epochDay }
    val range = (0 until days).map { today.minusDays((days - 1 - it).toLong()) }
    val labelFmt = DateTimeFormatter.ofPattern(if (days <= 7) "EEE" else "d/M")
    val current = targets.resolve(today, dayTargets)?.asEntity()

    LazyColumn(Modifier.fillMaxSize().testTag("trends"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { SegmentedSwitcher(options.indexOf(days).coerceAtLeast(0), options.map { "$it days" }, { onDays(options[it]) }) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("avg kcal", if (stats.logged == 0) "–" else stats.avgKcal.roundToInt().toString(), Modifier.weight(1f).testTag("avg_kcal"))
                StatTile("days logged", "${stats.logged}/${stats.days}", Modifier.weight(1f).testTag("days_logged"))
                StatTile("on target ±10%", if (stats.withTarget == 0) "–" else "${stats.onTarget}/${stats.withTarget}", Modifier.weight(1f))
            }
        }
        if (body != null) {
            item {
                val bodyDays = com.nutrirecorder.app.data.BodyTrend.daily(body)
                val checkFrom = today.minusDays(maxOf(days, MIN_CHECK_DAYS) - 1L)
                val check = com.nutrirecorder.app.data.BodyTrend.check(bodyDays, checkTotals, targets, dayTargets, checkFrom, today, plannedKgPerWeek)
                BodyTrendCard(
                    range = range,
                    kcalByDay = totals.filter { it.entries > 0 }.associate { it.epochDay to it.kcal },
                    body = bodyDays,
                    targetByDay = range.mapNotNull { d -> targets.resolve(d, dayTargets)?.kcal?.takeIf { it > 0 }?.let { d.toEpochDay() to it } }.toMap(),
                    check = check,
                    note = bodyNote,
                    syncing = bodySyncing,
                    onSync = onSyncBody,
                )
            }
        }
        if (month != null) {
            item { ComplianceCalendar(month, monthTotals, targets, dayTargets, today, onMonth, onOpenDay, weekStart) }
        }
        item {
            ChartCard(
                title = "Calories",
                points = range.map { d -> ChartPoint(d.format(labelFmt), byDay[d.toEpochDay()]?.kcal ?: 0.0) },
                format = { "${it.roundToInt()} kcal" },
                bars = true,
                subtitle = current?.let { "Target ${it.kcal.roundToInt()} kcal" },
                axisFormat = { it.roundToInt().toString() },
            )
        }
        item {
            ChartCard(
                title = "Protein",
                points = range.map { d -> ChartPoint(d.format(labelFmt), byDay[d.toEpochDay()]?.protein ?: 0.0) },
                format = { "${it.roundToInt()} g" },
                bars = days <= 30,
                subtitle = current?.let { "Target ${it.protein.roundToInt()} g" },
                axisFormat = { it.roundToInt().toString() },
            )
        }
        item {
            SectionCard("Average per logged day", subtitle = if (current == null) "Set targets in Profile to compare" else "Compared with today's targets") {
                if (stats.logged == 0) {
                    Text("Nothing logged in this period.", style = MaterialTheme.typography.bodyMedium)
                } else {
                    MacroBar("Protein", stats.avgProtein, current?.protein, ProteinColor)
                    MacroBar("Carbs", stats.avgCarbs, current?.carbs, CarbsColor)
                    MacroBar("Fat", stats.avgFat, current?.fat, FatColor)
                    MacroBar("Fibre", stats.avgFiber ?: 0.0, current?.fiber, FiberColor)
                }
            }
        }
    }
}

/** Days of weigh-ins and diary totals kept for the weight card. */
const val BODY_WINDOW_DAYS = 90
/** The plan check looks back at least this far, even in the 7-day view. */
const val MIN_CHECK_DAYS = 28

private val OnColor = androidx.compose.ui.graphics.Color(0xFF34C759)
private val UnderColor = androidx.compose.ui.graphics.Color(0xFFFFB648)
private val OverColor = androidx.compose.ui.graphics.Color(0xFFFF5C5C)

/**
 * A month of days coloured by how each went against its own calorie target; a dot marks days
 * that also reached the protein target. Tap a day to open it in the diary.
 */
@Composable
fun ComplianceCalendar(
    month: YearMonth,
    totals: List<DayTotal>,
    targets: List<TargetEntity>,
    dayTargets: Map<Long, DayTargetEntity>,
    today: LocalDate,
    onMonth: (Long) -> Unit,
    onOpenDay: (LocalDate) -> Unit,
    firstDow: java.time.DayOfWeek = java.time.DayOfWeek.MONDAY,
) {
    val byDay = totals.associateBy { it.epochDay }
    val first = month.atDay(1)
    val lead = ((first.dayOfWeek.value - firstDow.value) + 7) % 7
    val cells: List<LocalDate?> = List(lead) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
    val statuses = (1..month.lengthOfMonth()).associate { d ->
        val date = month.atDay(d)
        date to dayStatus(byDay[date.toEpochDay()], targets.resolve(date, dayTargets))
    }
    val judged = statuses.values.count { it == DayStatus.ON_TARGET || it == DayStatus.UNDER || it == DayStatus.OVER }
    val on = statuses.values.count { it == DayStatus.ON_TARGET }

    SectionCard(
        title = "Target calendar",
        subtitle = if (judged == 0) "No days with targets logged this month" else "$on of $judged logged days on target (±10 % kcal)",
        modifier = Modifier.testTag("compliance_calendar"),
        trailing = {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.IconButton(onClick = { onMonth(-1) }, modifier = Modifier.testTag("cal_prev")) {
                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.KeyboardArrowLeft, "Previous month")
                }
                Text(month.format(DateTimeFormatter.ofPattern("MMM yyyy")), style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("cal_month"))
                androidx.compose.material3.IconButton(onClick = { onMonth(1) }, enabled = month < YearMonth.from(today), modifier = Modifier.testTag("cal_next")) {
                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.KeyboardArrowRight, "Next month")
                }
            }
        },
    ) {
        Row(Modifier.fillMaxWidth()) {
            (0 until 7).forEach { i ->
                val dow = firstDow.plus(i.toLong())
                Text(
                    dow.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.getDefault()),
                    modifier = Modifier.weight(1f).testTag("cal_head_$i"),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        cells.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                (0 until 7).forEach { i ->
                    val date = week.getOrNull(i)
                    Box(Modifier.weight(1f).aspectRatio(1f)) {
                        if (date != null) {
                            val st = statuses[date] ?: DayStatus.NOT_LOGGED
                            val total = byDay[date.toEpochDay()]
                            val proteinMet = total != null && total.entries > 0 &&
                                targets.resolve(date, dayTargets)?.let { it.protein > 0 && total.protein >= it.protein * 0.9 } == true
                            CalendarDay(date, st, proteinMet, isToday = date == today, future = date.isAfter(today), onClick = { onOpenDay(date) })
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Legend(OnColor, "on target"); Legend(UnderColor, "under"); Legend(OverColor, "over")
            Text("• protein met", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CalendarDay(date: LocalDate, status: DayStatus, proteinMet: Boolean, isToday: Boolean, future: Boolean, onClick: () -> Unit) {
    val color = when (status) {
        DayStatus.ON_TARGET -> OnColor
        DayStatus.UNDER -> UnderColor
        DayStatus.OVER -> OverColor
        DayStatus.NO_TARGET -> MaterialTheme.colorScheme.surfaceVariant
        DayStatus.NOT_LOGGED -> androidx.compose.ui.graphics.Color.Transparent
    }
    val filled = status == DayStatus.ON_TARGET || status == DayStatus.UNDER || status == DayStatus.OVER
    Box(
        Modifier.fillMaxSize()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            .background(if (filled) color.copy(alpha = 0.85f) else color)
            .then(if (isToday) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)) else Modifier)
            .clickable(enabled = !future, onClick = onClick)
            .testTag("cal_day_${date.dayOfMonth}_${status.name}"),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Text(
            date.dayOfMonth.toString(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isToday) androidx.compose.ui.text.font.FontWeight.Bold else null,
            color = when {
                filled -> androidx.compose.ui.graphics.Color(0xFF0B0F17)
                future -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
        if (proteinMet) {
            Box(
                Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = 3.dp).size(4.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(if (filled) androidx.compose.ui.graphics.Color(0xFF0B0F17) else ProteinColor),
            )
        }
    }
}

@Composable
private fun Legend(color: androidx.compose.ui.graphics.Color, label: String) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(10.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).background(color))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
