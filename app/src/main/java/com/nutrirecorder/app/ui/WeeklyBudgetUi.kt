package com.nutrirecorder.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nutrirecorder.app.data.BudgetDay
import com.nutrirecorder.app.data.DayAdjust
import com.nutrirecorder.app.data.DayCount
import com.nutrirecorder.app.data.WeeklyBudget
import com.nutrirecorder.app.data.WeeklySettings
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private fun kcal(v: Double): String = NumberFormat.getIntegerInstance().format(v.roundToInt())
private fun days(n: Int): String = if (n == 1) "1 day" else "$n days"

/** "9,610 kcal left for 4 days", or how far over the week already is. */
private fun leftText(w: WeeklyBudget): String =
    if (w.leftForRest >= 0) "${kcal(w.leftForRest)} kcal left for ${days(w.daysLeft)}" else "${kcal(-w.leftForRest)} kcal over the week's budget"
private fun dayName(d: LocalDate, style: TextStyle = TextStyle.SHORT): String = d.dayOfWeek.getDisplayName(style, Locale.getDefault())

/** The line on Today's summary: why today's target moved, or what's left this week. Opens the week. */
@Composable
fun WeeklyNoteRow(w: WeeklyBudget, onClick: () -> Unit) {
    val text = w.note() ?: w.heldBy ?: "Weekly budget: ${leftText(w)}"
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
            .clickable(onClickLabel = "Show this week", onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("weekly_note"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.DateRange, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Icon(Icons.Filled.KeyboardArrowRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The week behind the day's target: budget, each day, and how the day's change was worked out. */
@Composable
fun WeekBudgetDialog(w: WeeklyBudget, today: LocalDate, onSetCount: (LocalDate, DayCount?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("week_dialog"),
        title = { Text("This week") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "${kcal(w.budget)} kcal budget · ${leftText(w)}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("week_budget"),
                )
                WeekBars(w)
                HorizontalDivider()
                w.days.forEach { d -> DayRow(d, w, today, onSetCount) }
                HorizontalDivider()
                Breakdown(w)
                Text(
                    "Changes are spread over the days left, at most ${kcal(w.cap)} kcal a day; a day's own change is given back the same way. Protein stays as planned. " +
                        "An earlier day counts once it reaches ${(WeeklyBudget.AUTO_COUNT_SHARE * 100).roundToInt()} % of its plan, or when you count it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("week_close")) { Text("Close") } },
    )
}

/** One bar a day: eaten for earlier days (faded when not counted), the target for this day and the plan after it. */
@Composable
private fun WeekBars(w: WeeklyBudget) {
    val values = w.days.map { d -> if (d.past) d.eaten else if (d.date == w.day) w.target.kcal else (d.planned ?: 0.0) + d.change }
    val max = (values + w.days.mapNotNull { it.planned }).maxOrNull()?.takeIf { it > 0 } ?: 1.0
    val primary = MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().height(84.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
        w.days.forEachIndexed { i, d ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                val h = (64 * (values[i] / max)).coerceIn(2.0, 64.0).dp
                val shape = RoundedCornerShape(3.dp)
                val bar = Modifier.fillMaxWidth().height(h)
                Box(
                    when {
                        d.past -> bar.background(if (d.counted) primary else primary.copy(alpha = 0.3f), shape)
                        d.date == w.day -> bar.border(1.5.dp, primary, shape)
                        else -> bar.border(0.5.dp, MaterialTheme.colorScheme.outline, shape)
                    },
                )
                Text(
                    dayName(d.date),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (d.date == w.day) FontWeight.Bold else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DayRow(d: BudgetDay, w: WeeklyBudget, today: LocalDate, onSetCount: (LocalDate, DayCount?) -> Unit) {
    val tag = "week_day_${d.date.dayOfWeek.name.lowercase()}"
    Row(Modifier.fillMaxWidth().testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(dayName(d.date, TextStyle.FULL) + if (d.date == today) " (today)" else "", style = MaterialTheme.typography.bodyMedium)
            val plan = d.planned
            val changed = if (d.change != 0.0) " · changed ${DayAdjust.signed(d.change)}" else ""
            val detail = when {
                plan == null -> "No targets yet"
                d.past -> "${kcal(d.eaten)} of ${kcal(plan)} kcal$changed · " + when {
                    d.counted -> "counted" + if (d.status == null) " (looks fully logged)" else ""
                    d.status == DayCount.LEFT_OUT -> "left out"
                    else -> "not counted (looks unfinished)"
                }
                d.date == w.day -> if (d.status == DayCount.LEFT_OUT) "Left out: ${if (d.change != 0.0) "target ${kcal(w.target.kcal)}" else "plan ${kcal(plan)}"} kcal$changed" else "Target ${kcal(w.target.kcal)} kcal$changed"
                else -> "Plan ${kcal(plan)} kcal$changed"
            }
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("${tag}_detail"))
        }
        if (d.planned != null && (d.past || d.date == w.day) && d.date <= today) {
            val (label, next) = when {
                d.past && d.counted -> "Leave out" to DayCount.LEFT_OUT
                d.past -> "Count it" to DayCount.COUNTED
                d.status == DayCount.LEFT_OUT -> "Include" to null
                else -> "Leave out" to DayCount.LEFT_OUT
            }
            TextButton(onClick = { onSetCount(d.date, next) }, modifier = Modifier.testTag("${tag}_toggle")) { Text(label) }
        }
    }
}

@Composable
private fun Breakdown(w: WeeklyBudget) {
    Column(Modifier.testTag("week_breakdown"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Line("${dayName(w.day, TextStyle.FULL)} plan", kcal(w.days.firstOrNull { it.date == w.day }?.planned ?: (w.planned.kcal - w.change)))
        if (w.change != 0.0) Line("Changed for this day", DayAdjust.signed(w.change))
        val counted = w.days.filter { it.counted }
        when {
            w.heldBy != null -> Line(w.heldBy, "±0")
            counted.isEmpty() && w.reserved == 0.0 -> Line("No earlier days counted yet", "±0")
            else -> {
                // A range only when no day in between is missing.
                val contiguous = counted.zipWithNext().all { (a, b) -> b.date == a.date.plusDays(1) }
                val span = if (counted.size > 1 && contiguous) "${dayName(counted.first().date)}–${dayName(counted.last().date)}"
                else counted.joinToString(", ") { dayName(it.date) }
                val how = if (w.balance >= 0) "under" else "over"
                val parts = listOfNotNull(
                    if (counted.isNotEmpty()) "$span: ${kcal(abs(w.balance))} $how" else null,
                    if (w.reserved != 0.0) "day changes ${DayAdjust.signed(w.reserved)}" else null,
                )
                Line(
                    parts.joinToString(", ") + ", over ${days(w.daysLeft)}" + if (w.capped) " (capped)" else "",
                    (if (w.adjust > 0) "+" else if (w.adjust < 0) "−" else "±") + kcal(abs(w.adjust)),
                )
            }
        }
        Line("Target", kcal(w.target.kcal), bold = true)
    }
}

@Composable
private fun Line(label: String, value: String, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    }
}

/** In Profile's targets card: the weekly budget switch and the first day of the week (also the Trends calendar's first column). */
@Composable
fun WeeklyBudgetSettings(settings: WeeklySettings, onChange: (WeeklySettings) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Weekly budget", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Each day's calories follow what the earlier days of the week left under or ran over, so the week stays on plan. " +
                        "At most ${WeeklyBudget.MAX_KCAL.roundToInt()} kcal a day; protein stays as planned.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = settings.enabled,
                onCheckedChange = { onChange(settings.copy(enabled = it)) },
                modifier = Modifier.testTag("weekly_switch").semantics { contentDescription = "Weekly budget" },
            )
        }
        run {
            var open by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Week starts on", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (settings.enabled) "For the weekly budget and the Trends calendar" else "For the Trends calendar",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    TextButton(onClick = { open = true }, modifier = Modifier.testTag("week_start")) {
                        Text(settings.weekStart.getDisplayName(TextStyle.FULL, Locale.getDefault()))
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        DayOfWeek.entries.forEach { d ->
                            DropdownMenuItem(
                                text = { Text(d.getDisplayName(TextStyle.FULL, Locale.getDefault())) },
                                onClick = { onChange(settings.copy(weekStart = d)); open = false },
                                modifier = Modifier.testTag("week_start_${d.name.lowercase()}"),
                            )
                        }
                    }
                }
            }
        }
    }
}
