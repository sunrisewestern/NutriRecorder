package com.nutrirecorder.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nutrirecorder.app.data.LogEntryEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.data.fmtKcal
import com.nutrirecorder.app.data.targetFor
import com.nutrirecorder.app.ui.theme.CarbsColor
import com.nutrirecorder.app.ui.theme.FatColor
import com.nutrirecorder.app.ui.theme.FiberColor
import com.nutrirecorder.app.ui.theme.ProteinColor
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class AddMode(val label: String, val description: String) {
    SEARCH("Search food", "Your foods, Open Food Facts and USDA"),
    MEALS("My meals", "Log a saved meal or recipe"),
    PHOTO("Photo (AI)", "Take a picture and let AI estimate it"),
    BARCODE("Scan barcode", "Look up a packaged food"),
    QUICK("Quick add", "Type calories and macros"),
}

data class TodayState(
    val day: LocalDate,
    val today: LocalDate,
    val entries: List<LogEntryEntity>,
    val target: TargetEntity?,
    val burned: Double?,
) {
    val total: Nutrients get() = Nutrients.sum(entries.map { it.nutrients })
}

@Composable
fun TodayScreen(vm: DiaryViewModel, onAdd: (MealSlot, AddMode) -> Unit) {
    val day by vm.day.collectAsStateWithLifecycle()
    val entries by vm.entries.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()
    val burned by vm.burned.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshBurned() }

    var addFor by remember { mutableStateOf<MealSlot?>(null) }
    var quickFor by remember { mutableStateOf<MealSlot?>(null) }
    var editing by remember { mutableStateOf<LogEntryEntity?>(null) }
    var saveMealFor by remember { mutableStateOf<MealSlot?>(null) }

    TodayContent(
        state = TodayState(day, LocalDate.now(), entries, targets.targetFor(day.toEpochDay()), burned),
        onShiftDay = vm::shiftDay,
        onPickDay = vm::setDay,
        onAdd = { addFor = it },
        onEdit = { editing = it },
        onSaveSlotAsMeal = { saveMealFor = it },
        onCopySlotToToday = vm::copySlotToToday,
    )

    addFor?.let { slot ->
        AddSheet(
            onDismiss = { addFor = null },
            onPick = { mode ->
                addFor = null
                if (mode == AddMode.QUICK) quickFor = slot else onAdd(slot, mode)
            },
        )
    }
    quickFor?.let { slot ->
        QuickAddDialog(slot, onDismiss = { quickFor = null }) { name, n, s -> vm.quickAdd(name, n, s); quickFor = null }
    }
    editing?.let { e ->
        EntryEditDialog(e, onDismiss = { editing = null }, onSave = { vm.update(it); editing = null }, onDelete = { vm.delete(e); editing = null })
    }
    saveMealFor?.let { slot ->
        NameDialog(
            title = "Save ${slot.label.lowercase()} as a meal",
            initial = "${slot.label} ${day.format(DateTimeFormatter.ofPattern("d MMM"))}",
            confirm = "Save",
            onDismiss = { saveMealFor = null },
        ) { vm.saveSlotAsMeal(slot, it); saveMealFor = null }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayContent(
    state: TodayState,
    onShiftDay: (Long) -> Unit,
    onPickDay: (LocalDate) -> Unit,
    onAdd: (MealSlot) -> Unit,
    onEdit: (LogEntryEntity) -> Unit,
    onSaveSlotAsMeal: (MealSlot) -> Unit,
    onCopySlotToToday: (MealSlot) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize().testTag("today_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onShiftDay(-1) }) { Icon(Icons.Filled.KeyboardArrowLeft, "Previous day") }
                Column(Modifier.weight(1f).clickable { picking = true }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(dayTitle(state.day, state.today), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("day_title"))
                    Text(state.day.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { onShiftDay(1) }) { Icon(Icons.Filled.KeyboardArrowRight, "Next day") }
            }
        }
        item { SummaryCard(state) }
        MealSlot.entries.forEach { slot ->
            val list = state.entries.filter { it.slot == slot }
            item(key = "slot_${slot.name}") {
                SlotCard(
                    slot = slot,
                    entries = list,
                    canCopyToToday = state.day != state.today,
                    onAdd = { onAdd(slot) },
                    onEdit = onEdit,
                    onSaveAsMeal = { onSaveSlotAsMeal(slot) },
                    onCopyToToday = { onCopySlotToToday(slot) },
                )
            }
        }
        item { Spacer(Modifier.height(72.dp)) }
    }
    if (picking) {
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = state.day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { onPickDay(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    picking = false
                }) { Text("Go") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state = pickerState) }
    }
}

fun dayTitle(day: LocalDate, today: LocalDate): String = when (day) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    today.plusDays(1) -> "Tomorrow"
    else -> day.format(DateTimeFormatter.ofPattern("EEE d MMM"))
}

@Composable
private fun SummaryCard(state: TodayState) {
    val t = state.target
    val total = state.total
    SectionCard(title = "Summary", subtitle = if (t == null) "Set targets in Profile to track progress" else null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            CalorieRing(total.kcal, t?.kcal)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MacroBar("Protein", total.protein, t?.protein, ProteinColor)
                MacroBar("Carbs", total.carbs, t?.carbs, CarbsColor)
                MacroBar("Fat", total.fat, t?.fat, FatColor)
                MacroBar("Fibre", total.fiber ?: 0.0, t?.fiber, FiberColor)
            }
        }
        state.burned?.let {
            Text(
                "Active energy burned: ${fmtKcal(it)} kcal (Health Connect, for information; your target already includes your usual activity)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("burned"),
            )
        }
    }
}

@Composable
private fun SlotCard(
    slot: MealSlot,
    entries: List<LogEntryEntity>,
    canCopyToToday: Boolean,
    onAdd: () -> Unit,
    onEdit: (LogEntryEntity) -> Unit,
    onSaveAsMeal: () -> Unit,
    onCopyToToday: () -> Unit,
) {
    val sum = Nutrients.sum(entries.map { it.nutrients })
    var menu by remember { mutableStateOf(false) }
    SectionCard(
        title = slot.label,
        subtitle = if (entries.isEmpty()) null else "${fmtKcal(sum.kcal)} kcal",
        modifier = Modifier.testTag("slot_card_${slot.name}"),
        trailing = {
            Row {
                IconButton(onClick = onAdd, modifier = Modifier.testTag("add_${slot.name}")) { Icon(Icons.Filled.Add, "Add to ${slot.label}") }
                if (entries.isNotEmpty()) {
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "${slot.label} options") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Save as meal") }, onClick = { menu = false; onSaveAsMeal() })
                            if (canCopyToToday) DropdownMenuItem(text = { Text("Copy to today") }, onClick = { menu = false; onCopyToToday() })
                        }
                    }
                }
            }
        },
    ) {
        if (entries.isEmpty()) {
            EmptyHint("Nothing logged")
        } else {
            entries.forEachIndexed { i, e ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                EntryRow(e, onClick = { onEdit(e) })
            }
            MacroLine(sum, Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun EntryRow(e: LogEntryEntity, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 6.dp).testTag("entry_${e.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        e.photoPath?.let { PhotoThumb(it, Modifier.size(40.dp)); Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f)) {
            Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (e.amountLabel.isNotBlank()) Text(e.amountLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("${fmtKcal(e.nutrients.kcal)} kcal", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun PhotoThumb(path: String, modifier: Modifier = Modifier) {
    val bmp = remember(path) {
        runCatching {
            val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
            BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
        }.getOrNull()
    }
    if (bmp != null) Image(bmp, contentDescription = "Food photo", contentScale = ContentScale.Crop, modifier = modifier.clip(RoundedCornerShape(8.dp)))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSheet(onDismiss: () -> Unit, onPick: (AddMode) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            AddMode.entries.forEach { m ->
                ListItem(
                    headlineContent = { Text(m.label) },
                    supportingContent = { Text(m.description) },
                    modifier = Modifier.clickable { onPick(m) }.testTag("add_mode_${m.name}"),
                )
            }
        }
    }
}

@Composable
fun QuickAddDialog(slot: MealSlot, onDismiss: () -> Unit, onAdd: (String, Nutrients, MealSlot) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var kcal by rememberSaveable { mutableStateOf("") }
    var p by rememberSaveable { mutableStateOf("") }
    var c by rememberSaveable { mutableStateOf("") }
    var f by rememberSaveable { mutableStateOf("") }
    var s by remember { mutableStateOf(slot) }
    val macroKcal = (p.toAmount() ?: 0.0) * 4 + (c.toAmount() ?: 0.0) * 4 + (f.toAmount() ?: 0.0) * 9
    val kcalValue = kcal.toAmount()?.takeIf { it > 0 } ?: macroKcal
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Quick add") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("quick_name"))
                NumberField("Calories", kcal, { kcal = it }, Modifier.fillMaxWidth(), "kcal", testTag = "quick_kcal")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField("Protein", p, { p = it }, Modifier.weight(1f), "g", testTag = "quick_protein")
                    NumberField("Carbs", c, { c = it }, Modifier.weight(1f), "g", testTag = "quick_carbs")
                    NumberField("Fat", f, { f = it }, Modifier.weight(1f), "g", testTag = "quick_fat")
                }
                if (kcal.isBlank() && macroKcal > 0) Text("≈ ${fmtKcal(macroKcal)} kcal from macros", style = MaterialTheme.typography.bodySmall)
                SlotChipsWrapped(s) { s = it }
            }
        },
        confirmButton = {
            TextButton(
                enabled = kcalValue > 0,
                onClick = { onAdd(name, Nutrients(kcalValue, p.toAmount() ?: 0.0, c.toAmount() ?: 0.0, f.toAmount() ?: 0.0), s) },
                modifier = Modifier.testTag("quick_confirm"),
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun EntryEditDialog(entry: LogEntryEntity, onDismiss: () -> Unit, onSave: (LogEntryEntity) -> Unit, onDelete: () -> Unit) {
    var name by remember(entry.id) { mutableStateOf(entry.name) }
    var amount by remember(entry.id) { mutableStateOf(entry.amountLabel) }
    var kcal by remember(entry.id) { mutableStateOf(entry.nutrients.kcal.toField()) }
    var p by remember(entry.id) { mutableStateOf(entry.nutrients.protein.toField()) }
    var c by remember(entry.id) { mutableStateOf(entry.nutrients.carbs.toField()) }
    var f by remember(entry.id) { mutableStateOf(entry.nutrients.fat.toField()) }
    var fiber by remember(entry.id) { mutableStateOf(entry.nutrients.fiber.toField()) }
    var slot by remember(entry.id) { mutableStateOf(entry.slot) }
    var confirmDelete by remember { mutableStateOf(false) }
    // Sugar and sodium aren't shown; they follow the scale chips.
    var scaled by remember(entry.id) { mutableStateOf(1.0) }
    val macroKcal = (p.toAmount() ?: 0.0) * 4 + (c.toAmount() ?: 0.0) * 4 + (f.toAmount() ?: 0.0) * 9
    val kcalValue = kcal.toAmount()?.takeIf { it > 0 } ?: macroKcal

    fun scale(k: Double) {
        scaled *= k
        fun String.times(): String = toAmount()?.let { (it * k).toField() } ?: this
        kcal = kcal.times(); p = p.times(); c = c.times(); f = f.times(); fiber = fiber.times()
        amount = if (amount.isBlank()) "× ${com.nutrirecorder.app.data.fmt(k)}" else "$amount × ${com.nutrirecorder.app.data.fmt(k)}"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit entry") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                entry.photoPath?.let { PhotoThumb(it, Modifier.fillMaxWidth().height(140.dp)) }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("edit_name"))
                OutlinedTextField(amount, { amount = it }, label = { Text("Amount") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0.5, 1.5, 2.0).forEach { k -> AssistChip(onClick = { scale(k) }, label = { Text("× ${com.nutrirecorder.app.data.fmt(k)}") }) }
                }
                NumberField("Calories", kcal, { kcal = it }, Modifier.fillMaxWidth(), "kcal", testTag = "edit_kcal")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField("Protein", p, { p = it }, Modifier.weight(1f), "g")
                    NumberField("Carbs", c, { c = it }, Modifier.weight(1f), "g")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField("Fat", f, { f = it }, Modifier.weight(1f), "g")
                    NumberField("Fibre", fiber, { fiber = it }, Modifier.weight(1f), "g")
                }
                SlotChipsWrapped(slot) { slot = it }
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("edit_save"),
                enabled = kcalValue > 0,
                onClick = {
                    onSave(
                        entry.copy(
                            name = name.trim().ifBlank { entry.name },
                            amountLabel = amount.trim(),
                            slot = slot,
                            nutrients = entry.nutrients.copy(
                                sugar = entry.nutrients.sugar?.times(scaled),
                                sodiumMg = entry.nutrients.sodiumMg?.times(scaled),
                                kcal = kcalValue,
                                protein = p.toAmount() ?: 0.0,
                                carbs = c.toAmount() ?: 0.0,
                                fat = f.toAmount() ?: 0.0,
                                fiber = fiber.toAmount(),
                            ),
                        ),
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { confirmDelete = true }, modifier = Modifier.testTag("edit_delete")) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${entry.name}?") },
            text = { Text("It is also removed from Health Connect if it was synced.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }, modifier = Modifier.testTag("confirm_delete")) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("name_field")) },
        confirmButton = { TextButton(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank(), modifier = Modifier.testTag("name_confirm")) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
