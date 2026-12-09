package com.nutrirecorder.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nutrirecorder.app.data.AmountUnit
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.PortionAmount
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.PortionUnit
import com.nutrirecorder.app.data.fmt
import com.nutrirecorder.app.data.fmtKcal
import com.nutrirecorder.app.ui.theme.CarbsColor
import com.nutrirecorder.app.ui.theme.FatColor
import com.nutrirecorder.app.ui.theme.FiberColor
import com.nutrirecorder.app.ui.theme.ProteinColor
import kotlin.math.roundToInt

/** A card with a title row and optional trailing content. */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                trailing?.invoke()
            }
            content()
        }
    }
}

/** Ring showing eaten vs target kcal, with remaining in the middle. */
@Composable
fun CalorieRing(eaten: Double, target: Double?, modifier: Modifier = Modifier, size: Dp = 132.dp, macros: com.nutrirecorder.app.data.Nutrients? = null) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val over = target != null && eaten > target * 1.05
    val fraction = if (target == null || target <= 0) 0f else (eaten / target).toFloat().coerceIn(0f, 1f)
    val remaining = target?.let { it - eaten }
    // "Macro split": the filled part is divided by where the calories came from.
    val shares = if (com.nutrirecorder.app.ui.theme.LocalThemeConfig.current.ringStyle == com.nutrirecorder.app.ui.theme.RingStyle.MACROS) macros?.macroShares else null
    // Without a target the split still shows, as a full ring.
    val fill = if (shares != null && (target == null || target <= 0) && eaten > 0) 1f else fraction
    Box(
        modifier.size(size).semantics { contentDescription = "Calories ${fmtKcal(eaten)} of ${target?.let(::fmtKcal) ?: "no target"}" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().then(if (shares != null) Modifier.testTag("ring_macro_split") else Modifier)) {
            val stroke = 12.dp.toPx()
            val inset = stroke / 2
            val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
            drawArc(track, -90f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            if (shares != null && fill > 0f) {
                drawMacroSplit(shares, fill, Offset(inset, inset), arcSize, stroke)
            } else if (fraction > 0f) {
                val brush = if (over) Brush.sweepGradient(listOf(tertiary, Color(0xFFFF5252), tertiary))
                else Brush.sweepGradient(listOf(primary, secondary, tertiary, primary))
                drawArc(brush, -90f, 360f * fraction, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(fmtKcal(eaten), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("kcal_eaten"))
            Text(
                when {
                    remaining == null -> "kcal"
                    remaining >= 0 -> "${fmtKcal(remaining)} left"
                    else -> "${fmtKcal(-remaining)} over"
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (remaining != null && remaining < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("kcal_remaining"),
            )
            if (target != null && target > 0) Text(
                "of ${fmtKcal(target)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("kcal_target"),
            )
        }
    }
}

@Composable
fun MacroBar(label: String, value: Double, target: Double?, color: Color, modifier: Modifier = Modifier, unit: String = "g") {
    Column(modifier) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            Text(
                if (target != null && target > 0) "${value.roundToInt()} / ${target.roundToInt()} $unit" else "${value.roundToInt()} $unit",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { if (target == null || target <= 0) 0f else (value / target).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(6.dp),
            color = color,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }
}

/** "P 20 · C 30 · F 10" with macro colours. */
@Composable
fun MacroLine(n: Nutrients, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MacroTag("P", n.protein, ProteinColor)
        MacroTag("C", n.carbs, CarbsColor)
        MacroTag("F", n.fat, FatColor)
        n.fiber?.takeIf { it > 0 }?.let { MacroTag("Fib", it, FiberColor) }
    }
}

@Composable
private fun MacroTag(label: String, v: Double, color: Color) {
    Text(
        "$label ${fmt(v)}",
        style = MaterialTheme.typography.labelSmall,
        color = color,
        fontWeight = FontWeight.Medium,
    )
}

/** Decimal number field that keeps the raw text while typing. */
@Composable
fun NumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    suffix: String? = null,
    testTag: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { s -> onValueChange(s.filter { it.isDigit() || it == '.' || it == ',' }.replace(',', '.')) },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        suffix = suffix?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
    )
}

fun String.toAmount(): Double? = trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }

fun Double?.toField(): String = this?.let { fmt(it) }.orEmpty()

@Composable
fun SlotChips(selected: MealSlot, onSelect: (MealSlot) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MealSlot.entries.forEach { s ->
            FilterChip(selected = s == selected, onClick = { onSelect(s) }, label = { Text(s.label) }, modifier = Modifier.testTag("slot_${s.name}"))
        }
    }
}

@Composable
fun EmptyHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(vertical = 8.dp),
    )
}

/**
 * How much of [food] to log or add: amount + unit, live nutrients, and the meal slot when
 * [slot] is given. [extraAction] adds a second button (e.g. "Save to My foods").
 */
@Composable
fun PortionDialog(
    food: FoodEntity,
    slot: MealSlot?,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (amount: Double, unit: PortionUnit, slot: MealSlot) -> Unit,
    extraAction: Pair<String, () -> Unit>? = null,
) {
    // Saved with the amount, so the two never disagree (an amount typed in servings read as grams).
    var savedUnit by rememberSaveable(food.id, food.sourceId) { mutableStateOf(food.defaultUnit) }
    val unit = savedUnit.takeIf { it in food.units } ?: food.defaultUnit
    var amountText by rememberSaveable(food.id, food.sourceId) { mutableStateOf(defaultAmountText(food)) }
    var chosenSlot by remember { mutableStateOf(slot ?: MealSlot.SNACK) }
    val amount = amountText.toAmount() ?: 0.0
    val n = food.nutrientsFor(amount, unit)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(food.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (food.brand.isNotBlank()) Text(food.brand, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                PortionInput(food, amountText, { amountText = it }, unit, { savedUnit = it })
                Text("${fmtKcal(n.kcal)} kcal", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("portion_kcal"))
                MacroLine(n)
                if (slot != null) SlotChipsWrapped(chosenSlot) { chosenSlot = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(amount, unit, chosenSlot) }, enabled = amount > 0, modifier = Modifier.testTag("portion_confirm")) { Text(confirmLabel) }
        },
        dismissButton = {
            Row {
                extraAction?.let { (label, action) -> TextButton(onClick = action) { Text(label) } }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/** The amount a portion of [food] starts at: one serving, or 100 g when servings have no weight. */
fun defaultAmountText(food: FoodEntity): String = if (food.defaultUnit == PortionUnit.GRAM) fmt(food.servingGrams ?: 100.0) else "1"

/** Amount field and unit chips for a portion of [food]; switching units keeps the same quantity. */
@Composable
fun PortionInput(food: FoodEntity, amountText: String, onAmountText: (String) -> Unit, unit: PortionUnit, onUnit: (PortionUnit) -> Unit) {
    val amount = amountText.toAmount() ?: 0.0
    NumberField(
        label = "Amount",
        value = amountText,
        onValueChange = onAmountText,
        modifier = Modifier.fillMaxWidth(),
        suffix = if (unit == PortionUnit.GRAM) "g" else "×",
        testTag = "portion_amount",
    )
    if (food.units.size > 1) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            food.units.forEach { u ->
                FilterChip(
                    selected = u == unit,
                    onClick = {
                        if (u != unit) {
                            val grams = food.gramsFor(amount, unit)
                            onAmountText(
                                when (u) {
                                    PortionUnit.GRAM -> fmt(grams ?: 100.0)
                                    PortionUnit.SERVING -> fmt(((grams ?: 0.0) / (food.servingGrams ?: 1.0)).takeIf { it > 0 } ?: 1.0)
                                },
                            )
                            onUnit(u)
                        }
                    },
                    label = { Text(if (u == PortionUnit.GRAM) "grams" else food.servingLabel.ifBlank { "servings" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
}

/** Slot chips in two rows (fits dialogs). */
@Composable
fun SlotChipsWrapped(selected: MealSlot, onSelect: (MealSlot) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        MealSlot.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { s ->
                    FilterChip(selected = s == selected, onClick = { onSelect(s) }, label = { Text(s.label) }, modifier = Modifier.width(120.dp).testTag("slot_${s.name}"))
                }
            }
        }
    }
}

/**
 * Nutrient fields of something already logged whose amount can change. [base] holds the values at the logged
 * amount (a field typed by hand updates it); the fields show them times [factor].
 */
@Stable
class ScaledNutrients(initial: Nutrients, private val blank: Boolean = false) {
    var factor by mutableDoubleStateOf(1.0)
        private set
    private var base by mutableStateOf(initial)
    private fun field(v: Double?) = if (blank) "" else v.toField()
    var kcal by mutableStateOf(field(initial.kcal)); private set
    var protein by mutableStateOf(field(initial.protein)); private set
    var carbs by mutableStateOf(field(initial.carbs)); private set
    var fat by mutableStateOf(field(initial.fat)); private set
    var fiber by mutableStateOf(field(initial.fiber)); private set

    /** The amount is now [k] times the logged one: every value follows. */
    fun scaleTo(k: Double) {
        if (!k.isFinite() || k <= 0) return
        factor = k
        val n = base.scale(k)
        kcal = n.kcal.toField(); protein = n.protein.toField(); carbs = n.carbs.toField(); fat = n.fat.toField(); fiber = n.fiber.toField()
    }

    fun editKcal(v: String) { kcal = v; v.toAmount()?.let { base = base.copy(kcal = it / factor) } }
    fun editProtein(v: String) { protein = v; base = base.copy(protein = (v.toAmount() ?: 0.0) / factor) }
    fun editCarbs(v: String) { carbs = v; base = base.copy(carbs = (v.toAmount() ?: 0.0) / factor) }
    fun editFat(v: String) { fat = v; base = base.copy(fat = (v.toAmount() ?: 0.0) / factor) }
    fun editFiber(v: String) { fiber = v; base = base.copy(fiber = v.toAmount()?.div(factor)) }

    val macroKcal: Double get() = (protein.toAmount() ?: 0.0) * 4 + (carbs.toAmount() ?: 0.0) * 4 + (fat.toAmount() ?: 0.0) * 9
    /** Calories as saved: the field, or the macros' energy when it is empty. */
    val kcalValue: Double get() = kcal.toAmount()?.takeIf { it > 0 } ?: macroKcal

    /** The values to save. Sugar and sodium have no field and scale with the amount. */
    fun result(): Nutrients = base.scale(factor).let { n -> if ((kcal.toAmount() ?: 0.0) > 0) n else n.copy(kcal = macroKcal) }
}

/**
 * The amount of something already logged, as a number in the unit it was logged in (chips switch to grams
 * when the weight is known too). Typing a valid amount reports the new amount relative to the logged one.
 */
@Composable
fun PortionAmountField(amount: PortionAmount, factor: Double, onFactor: (Double) -> Unit, modifier: Modifier = Modifier, testTag: String = "amount_edit") {
    var unit by remember(amount) { mutableStateOf(amount.units.first()) }
    var text by remember(amount) { mutableStateOf(fmt(unit.amountFor(factor))) }
    // A new factor from elsewhere (the × chips) or another unit rewrites the field; the user's own typing doesn't.
    LaunchedEffect(factor, unit) {
        val typed = text.toAmount()
        if (typed == null || kotlin.math.abs(typed / unit.base - factor) > 1e-6) text = fmt(unit.amountFor(factor))
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        NumberField(
            label = if (unit.kind == AmountUnit.Kind.PORTION) "Portion" else "Amount",
            value = text,
            onValueChange = { t -> text = t; t.toAmount()?.takeIf { it > 0 }?.let { onFactor(it / unit.base) } },
            modifier = Modifier.fillMaxWidth(),
            suffix = unit.suffix,
            testTag = testTag,
        )
        if (amount.units.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            amount.units.forEach { u ->
                FilterChip(
                    selected = u == unit,
                    onClick = { unit = u },
                    label = { Text(u.chip, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.testTag("${testTag}_unit_${u.kind.name}"),
                )
            }
        }
    }
}

/** Protein, carbs and fat as consecutive arcs from 12 o'clock, together [fill] of the circle. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMacroSplit(
    shares: Triple<Double, Double, Double>,
    fill: Float,
    topLeft: Offset,
    arcSize: Size,
    stroke: Float,
) {
    var start = -90f
    val total = 360f * fill
    listOf(shares.first to ProteinColor, shares.second to CarbsColor, shares.third to FatColor).forEach { (share, color) ->
        val sweep = total * share.toFloat()
        if (sweep > 0f) drawArc(color, start, sweep, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Butt))
        start += sweep
    }
}
