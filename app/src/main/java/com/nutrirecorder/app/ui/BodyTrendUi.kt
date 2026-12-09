package com.nutrirecorder.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nutrirecorder.app.data.BodyDay
import com.nutrirecorder.app.data.BodyTrend
import com.nutrirecorder.app.data.PlanCheck
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val WeightColor = Color(0xFF6EA8FE)
private val IntakeColor = Color(0xFFFFB648)

/**
 * Weight (and body composition) next to what was eaten over [range], and how the plan worked over
 * [check]'s stretch: measured rate against the planned one, and the maintenance it implies.
 */
@Composable
fun BodyTrendCard(
    range: List<LocalDate>,
    kcalByDay: Map<Long, Double>,
    body: List<BodyDay>,
    /** Each day's own calorie target (weekday plan and one-day changes included). */
    targetByDay: Map<Long, Double>,
    check: PlanCheck?,
    note: String?,
    syncing: Boolean,
    onSync: () -> Unit,
) {
    if (range.isEmpty()) return
    val inRange = body.filter { it.epochDay in range.first().toEpochDay()..range.last().toEpochDay() }.sortedBy { it.epochDay }
    val weights = inRange.mapNotNull { d -> d.weightKg?.let { d.epochDay to it } }
    SectionCard(
        title = "Weight & intake",
        subtitle = "Weigh-ins from Health Connect / Samsung Health against your diary",
        modifier = Modifier.testTag("body_trend"),
        trailing = {
            if (syncing) CircularProgressIndicator(Modifier.size(20.dp).testTag("body_syncing"), strokeWidth = 2.dp)
            else IconButton(onClick = onSync, modifier = Modifier.testTag("body_sync")) { Icon(Icons.Filled.Refresh, "Read weight again") }
        },
    ) {
        if (weights.isEmpty()) {
            Text(
                note ?: "No weigh-ins in this period.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("body_empty"),
            )
        } else {
            IntakeWeightChart(range, kcalByDay, weights.toMap(), targetByDay)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Swatch(IntakeColor.copy(alpha = 0.55f), "kcal eaten")
                Swatch(WeightColor, "weight")
                if (targetByDay.isNotEmpty()) Text("— kcal target", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fun change(values: List<Double>, unit: String, decimals: Int): String =
                    "%.${decimals}f".format(values.last()) + unit + if (values.size >= 2) "  " + BodyTrend.signed(values.last() - values.first(), decimals) else ""
                StatTile("weight", change(weights.map { it.second }, " kg", 1), Modifier.weight(1f).testTag("body_weight"))
                inRange.mapNotNull { it.bodyFatPct }.takeIf { it.isNotEmpty() }?.let {
                    StatTile("body fat", change(it, " %", 1), Modifier.weight(1f).testTag("body_fat"))
                }
                (inRange.mapNotNull { it.muscleKg }.takeIf { it.isNotEmpty() }?.let { "skeletal muscle" to it }
                    ?: inRange.mapNotNull { it.leanKg }.takeIf { it.isNotEmpty() }?.let { "lean mass" to it })?.let { (label, v) ->
                    StatTile(label, change(v, " kg", 1), Modifier.weight(1f).testTag("body_muscle"))
                }
            }
            if (note != null) Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (check != null) PlanCheckSection(check)
    }
}

@Composable
private fun PlanCheckSection(c: PlanCheck) {
    val fmt = DateTimeFormatter.ofPattern("d MMM")
    Column(Modifier.fillMaxWidth().testTag("plan_check"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("How the plan worked · ${c.from.format(fmt)} – ${c.to.format(fmt)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(c.verdict, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("plan_verdict"))
        val lines = buildList {
            c.kgPerWeek?.let { rate ->
                add("Trend ${BodyTrend.signed(rate, 2)} kg/week" + (c.plannedKgPerWeek?.let { " (planned ${BodyTrend.signed(it, 2)})" } ?: ""))
            } ?: add("Weigh in on more days across at least a week to see a trend.")
            c.avgIntake?.let { add("Ate ${it.roundToInt()} kcal/day on ${c.loggedDays} logged days" + (c.avgTarget?.let { t -> " (target ${t.roundToInt()})" } ?: "")) }
            c.maintenance?.let { add("Estimated maintenance ${it.roundToInt()} kcal/day") }
            if (c.kgPerWeek != null && c.maintenance == null) add("Maintenance needs two weeks or more of weigh-ins with most days logged.")
            c.intakeForGoal?.let { add("For your goal: about ${it.roundToInt()} kcal/day") }
        }
        lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun Swatch(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Daily kcal as bars (left scale) with the day's weight as a line (right scale) and its trend. */
@Composable
fun IntakeWeightChart(range: List<LocalDate>, kcalByDay: Map<Long, Double>, allWeights: Map<Long, Double>, targetByDay: Map<Long, Double>) {
    if (range.isEmpty()) return
    val days = range.first().toEpochDay()..range.last().toEpochDay()
    val weights = allWeights.filterKeys { it in days }.toSortedMap()
    if (weights.isEmpty()) return
    val targets = targetByDay.filterKeys { it in days }
    val measurer = rememberTextMeasurer()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val labelStyle = TextStyle(fontSize = 10.sp, color = labelColor)
    val first = range.first().toEpochDay()
    val n = range.size
    val maxKcal = (listOfNotNull(kcalByDay.filterKeys { it in days }.values.maxOrNull(), targets.values.maxOrNull()).maxOrNull() ?: 0.0).coerceAtLeast(1.0) * 1.1
    val wMin = weights.values.min(); val wMax = weights.values.max()
    val pad = ((2.0 - (wMax - wMin)) / 2).coerceAtLeast(0.3)
    val lo = wMin - pad; val hi = wMax + pad
    // The dashed trend only where the plan check would also call it one.
    val slope = if (weights.size >= 3 && weights.lastKey() - weights.firstKey() >= BodyTrend.MIN_SPAN_DAYS) BodyTrend.slopePerDay(weights.toList()) else null
    val labelFmt = DateTimeFormatter.ofPattern("d MMM")
    val desc = "Weight from ${"%.1f".format(weights.values.first())} to ${"%.1f".format(weights.values.last())} kg"

    Column {
        Canvas(Modifier.fillMaxWidth().height(170.dp).clipToBounds().testTag("intake_weight_chart").semantics { contentDescription = desc }) {
            val right = 34.dp.toPx(); val left = 30.dp.toPx()
            val plotW = size.width - left - right
            val plotH = size.height - 6.dp.toPx()
            fun x(day: Long) = left + plotW * ((day - first) + 0.5f) / n
            fun yK(k: Double) = (plotH * (1 - k / maxKcal)).toFloat()
            fun yW(w: Double) = (plotH * (1 - (w - lo) / (hi - lo))).toFloat()

            listOf(0.0, 0.5, 1.0).forEach { f ->
                val y = plotH * f.toFloat()
                drawLine(gridColor, Offset(left, y), Offset(left + plotW, y), 1f)
            }
            val barW = (plotW / n * 0.6f).coerceAtLeast(1.5f)
            kcalByDay.forEach { (day, k) ->
                if (day - first in 0 until n && k > 0) {
                    val top = yK(k)
                    drawRect(IntakeColor.copy(alpha = 0.55f), Offset(x(day) - barW / 2, top), Size(barW, plotH - top))
                }
            }
            // Each day's own target as a short dash across its slot.
            val slot = plotW / n
            targets.forEach { (day, k) ->
                if (k > 0) drawLine(labelColor, Offset(x(day) - slot * 0.45f, yK(k)), Offset(x(day) + slot * 0.45f, yK(k)), 1.5f)
            }
            val pts = weights.entries.map { Offset(x(it.key), yW(it.value)) }
            if (pts.size >= 2) {
                val path = Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) } }
                drawPath(path, WeightColor, style = Stroke(width = 2.dp.toPx()))
            }
            pts.forEach { drawCircle(WeightColor, radius = if (n > 40) 2.dp.toPx() else 3.dp.toPx(), center = it) }
            if (slope != null) {
                val xs = weights.keys.toList(); val mx = xs.average(); val my = weights.values.average()
                val a = xs.min(); val b = xs.max()
                drawLine(
                    WeightColor.copy(alpha = 0.6f),
                    Offset(x(a), yW(my + slope * (a - mx))), Offset(x(b), yW(my + slope * (b - mx))),
                    1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
                )
            }
            drawText(measurer, maxKcal.roundToInt().toString(), Offset(0f, 0f), labelStyle)
            drawText(measurer, "0", Offset(0f, plotH - 12.sp.toPx()), labelStyle)
            drawText(measurer, "%.1f".format(hi), Offset(left + plotW + 4f, 0f), labelStyle.copy(color = WeightColor))
            drawText(measurer, "%.1f".format(lo), Offset(left + plotW + 4f, plotH - 12.sp.toPx()), labelStyle.copy(color = WeightColor))
        }
        Row(Modifier.fillMaxWidth()) {
            Box(Modifier.width(30.dp))
            Text(range.first().format(labelFmt), style = MaterialTheme.typography.labelSmall, color = labelColor, modifier = Modifier.weight(1f))
            Text(range.last().format(labelFmt), style = MaterialTheme.typography.labelSmall, color = labelColor)
            Box(Modifier.width(34.dp))
        }
    }
}
