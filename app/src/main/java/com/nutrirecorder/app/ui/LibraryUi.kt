package com.nutrirecorder.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.PortionUnit
import com.nutrirecorder.app.data.fmt
import com.nutrirecorder.app.data.fmtKcal

// ---------------------------------------------------------------------------------------------
// My foods / My meals: sorting, detail pop-ups, long-press menu
// ---------------------------------------------------------------------------------------------

/** "Sort" button with a menu of orders; picking the current order again reverses it. */
@Composable
fun LibrarySortButton(sort: LibrarySort, onSort: (LibrarySort) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { open = true }, modifier = Modifier.testTag("sort_button").semantics { contentDescription = "Sort: ${sort.label}" }) {
            Text(sort.shortLabel, maxLines = 1, style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Filled.ArrowDropDown, null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            LibrarySortKey.entries.forEach { k ->
                val current = k == sort.key
                DropdownMenuItem(
                    text = { Text(if (current) sort.label else k.label) },
                    onClick = { onSort(sort.pick(k)); open = false },
                    leadingIcon = { if (current) Icon(Icons.Filled.Check, null) else Box(Modifier.size(24.dp)) },
                    modifier = Modifier.testTag("sort_${k.name}"),
                )
            }
        }
    }
}

/** Long-press menu of a food or meal row; put it in a Box with the row so it opens over it. */
@Composable
fun LibraryItemMenu(expanded: Boolean, onDismiss: () -> Unit, onAdd: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text("Add to meal") }, leadingIcon = { Icon(Icons.Filled.Add, null) }, onClick = { onDismiss(); onAdd() }, modifier = Modifier.testTag("menu_add"))
        DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { onDismiss(); onEdit() }, modifier = Modifier.testTag("menu_edit"))
        DropdownMenuItem(
            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
            leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
            onClick = { onDismiss(); onDelete() },
            modifier = Modifier.testTag("menu_delete"),
        )
    }
}

@Composable
fun ConfirmDeleteDialog(name: String, what: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete $name?") },
        text = { Text("It's removed from $what. Diary entries you already logged keep their values.") },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("confirm_delete")) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** One button per meal of the day; [suggested] (the meal for now, or the one being added to) is the filled one. */
@Composable
fun AddToSlotButtons(suggested: MealSlot, enabled: Boolean, onAdd: (MealSlot) -> Unit) {
    Text("Add to", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        MealSlot.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { s ->
                    val m = Modifier.weight(1f).testTag("detail_add_${s.name}")
                    val pad = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    val label = @Composable { Text(s.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    if (s == suggested) Button(onClick = { onAdd(s) }, enabled = enabled, modifier = m, contentPadding = pad) { label() }
                    else OutlinedButton(onClick = { onAdd(s) }, enabled = enabled, modifier = m, contentPadding = pad) { label() }
                }
            }
        }
    }
}

/** Every nutrient that is known, one per line. */
@Composable
fun NutrientTable(n: Nutrients, modifier: Modifier = Modifier) {
    val rows = listOfNotNull(
        "Calories" to "${fmtKcal(n.kcal)} kcal",
        "Protein" to "${fmt(n.protein)} g",
        "Carbs" to "${fmt(n.carbs)} g",
        n.sugar?.let { "  of which sugar" to "${fmt(it)} g" },
        n.fiber?.let { "Fibre" to "${fmt(it)} g" },
        "Fat" to "${fmt(n.fat)} g",
        n.sodiumMg?.let { "Sodium" to "${fmt(it)} mg" },
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEach { (label, value) ->
            Row(Modifier.fillMaxWidth()) {
                Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }
        }
    }
}

/**
 * A library food: its picture and nutrition, and buttons that add an amount of it to a meal of the day.
 * [onEdit] null hides the Edit button.
 */
@Composable
fun FoodDetailDialog(
    food: FoodEntity,
    suggested: MealSlot,
    onDismiss: () -> Unit,
    onAdd: (amount: Double, unit: PortionUnit, slot: MealSlot) -> Unit,
    onEdit: (() -> Unit)? = null,
) {
    // Saved with the amount, so the two never disagree (an amount typed in servings read as grams).
    var savedUnit by rememberSaveable(food.id, food.sourceId) { mutableStateOf(food.defaultUnit) }
    val unit = savedUnit.takeIf { it in food.units } ?: food.defaultUnit
    var amountText by rememberSaveable(food.id, food.sourceId) { mutableStateOf(defaultAmountText(food)) }
    val amount = amountText.toAmount() ?: 0.0
    val n = food.nutrientsFor(amount, unit)
    val basis = if (food.per100g) "per 100 g" else "per ${food.servingLabel.ifBlank { "serving" }}" + (food.servingGrams?.let { " (${fmt(it)} g)" } ?: "")
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("food_detail"),
        title = { Text(food.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                food.photoPath?.let { PhotoPreview(it, maxHeight = 160.dp) }
                val sub = listOf(food.brand, food.source.label, food.barcode?.let { "Barcode $it" }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Nutrition $basis", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                NutrientTable(food.nutrients, Modifier.testTag("detail_nutrients"))
                HorizontalDivider()
                PortionInput(food, amountText, { amountText = it }, unit, { savedUnit = it })
                Text("${fmtKcal(n.kcal)} kcal", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("detail_kcal"))
                MacroLine(n)
                AddToSlotButtons(suggested, enabled = amount > 0) { s -> onAdd(amount, unit, s) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("detail_close")) { Text("Close") } },
        dismissButton = onEdit?.let { edit -> { TextButton(onClick = edit, modifier = Modifier.testTag("detail_edit")) { Text("Edit") } } },
    )
}

/** A saved meal: its ingredients and nutrition per serving, and buttons that add servings of it to a meal of the day. */
@Composable
fun MealDetailDialog(
    meal: MealWithItems,
    suggested: MealSlot,
    onDismiss: () -> Unit,
    onAdd: (servings: Double, slot: MealSlot) -> Unit,
    onEdit: (() -> Unit)? = null,
) {
    var servings by rememberSaveable(meal.meal.id) { mutableStateOf("1") }
    val k = servings.toAmount() ?: 0.0
    val n = meal.perServing.scale(k)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("meal_detail"),
        title = { Text(meal.meal.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                meal.meal.photoPath?.let { PhotoPreview(it, maxHeight = 160.dp) }
                if (meal.meal.notes.isNotBlank()) Text(meal.meal.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val makes = if (meal.meal.servings != 1.0) " (makes ${fmt(meal.meal.servings)} servings)" else ""
                Text("Ingredients$makes", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (meal.items.isEmpty()) Text("No ingredients.", style = MaterialTheme.typography.bodySmall)
                meal.items.forEachIndexed { i, item ->
                    Row(Modifier.fillMaxWidth().testTag("detail_item_$i"), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (item.amountLabel.isNotBlank()) Text(item.amountLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("${fmtKcal(item.nutrients.kcal)} kcal", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp))
                    }
                }
                Text("Nutrition per serving", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                NutrientTable(meal.perServing, Modifier.testTag("detail_nutrients"))
                HorizontalDivider()
                NumberField("Servings", servings, { servings = it }, Modifier.fillMaxWidth(), testTag = "meal_servings")
                Text("${fmtKcal(n.kcal)} kcal", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("detail_kcal"))
                MacroLine(n)
                AddToSlotButtons(suggested, enabled = k > 0) { s -> onAdd(k, s) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("detail_close")) { Text("Close") } },
        dismissButton = onEdit?.let { edit -> { TextButton(onClick = edit, modifier = Modifier.testTag("detail_edit")) { Text("Edit") } } },
    )
}
