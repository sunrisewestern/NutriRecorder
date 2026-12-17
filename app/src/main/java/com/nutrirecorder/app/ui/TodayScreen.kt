package com.nutrirecorder.app.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.nutrirecorder.app.data.LibraryThumbs
import com.nutrirecorder.app.data.LogEntryEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.PortionAmount
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.data.fmtKcal
import com.nutrirecorder.app.data.resolve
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
    PHOTO("Photo (AI)", "Take a picture or describe what you ate; AI estimates it"),
    BARCODE("Scan barcode", "Look up a packaged food"),
    LABEL("New food with AI", "Photograph the food or its nutrition label; AI fills in a food to keep"),
    QUICK("Quick add", "Type calories and macros"),
}

data class TodayState(
    val day: LocalDate,
    val today: LocalDate,
    val entries: List<LogEntryEntity>,
    val target: TargetEntity?,
    val burned: Double?,
    /** Why the day's target differs from the base ("Sunday plan: +600 kcal", "Adjusted by AI"). */
    val targetNote: String? = null,
    /** The weekly budget for this day, when it's on. */
    val weekly: com.nutrirecorder.app.data.WeeklyBudget? = null,
) {
    val total: Nutrients get() = Nutrients.sum(entries.map { it.nutrients })
}

@Composable
fun TodayScreen(vm: DiaryViewModel, onAdd: (MealSlot, AddMode) -> Unit) {
    val thumbs by vm.libraryThumbs.collectAsStateWithLifecycle()
    androidx.compose.runtime.CompositionLocalProvider(LocalLibraryThumbs provides thumbs) { TodayScreenBody(vm, onAdd) }
}

/** Thumbnails of library foods and meals, for the diary entries logged from them. */
val LocalLibraryThumbs = androidx.compose.runtime.compositionLocalOf { LibraryThumbs() }

/** The picture for [e]: its own photo, else its food's or meal's thumbnail. */
@Composable
fun entryThumb(e: LogEntryEntity): String? = LocalLibraryThumbs.current.forEntry(e)

@Composable
private fun TodayScreenBody(vm: DiaryViewModel, onAdd: (MealSlot, AddMode) -> Unit) {
    val day by vm.day.collectAsStateWithLifecycle()
    val entries by vm.entries.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()
    val burned by vm.burned.collectAsStateWithLifecycle()
    val dayTargets by vm.dayTargets.collectAsStateWithLifecycle()
    val dayAi by vm.dayAi.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshBurned() }
    val resolved = targets.resolve(day, dayTargets)
    // Only once it is for the shown day (the flow restarts when the day changes).
    val weekly = vm.weekly.collectAsStateWithLifecycle().value?.takeIf { it.day == day }
    val shown = weekly?.target ?: resolved
    var adjusting by remember { mutableStateOf(false) }
    var showWeek by remember { mutableStateOf(false) }

    var addFor by remember { mutableStateOf<MealSlot?>(null) }
    var quickFor by remember { mutableStateOf<MealSlot?>(null) }
    var editing by remember { mutableStateOf<LogEntryEntity?>(null) }
    var saveMealFor by remember { mutableStateOf<MealSlot?>(null) }
    val selection by vm.selection.collectAsStateWithLifecycle()
    var placing by remember { mutableStateOf<PlaceAction?>(null) }
    var namingSelection by remember { mutableStateOf(false) }
    var copyFromFor by remember { mutableStateOf<MealSlot?>(null) }
    BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }

    TodayContent(
        state = TodayState(
            day, LocalDate.now(), entries, shown?.asEntity(), burned,
            if (weekly != null) shown?.planLabel(day) else resolved?.label(day), weekly,
        ),
        onShiftDay = vm::shiftDay,
        onPickDay = vm::setDay,
        onAdd = { addFor = it },
        onEdit = { editing = it },
        onSaveSlotAsMeal = { saveMealFor = it },
        onCopySlotToToday = vm::copySlotToToday,
        selection = selection,
        selectionActions = SelectionActions(
            toggle = { vm.toggleSelected(it.id) },
            selectAll = { vm.select(entries.map { it.id }) },
            clear = vm::clearSelection,
            copy = { placing = PlaceAction.COPY },
            move = { placing = PlaceAction.MOVE },
            saveAsMeal = { namingSelection = true },
            delete = vm::deleteSelected,
        ),
        onSelectSlot = { slot -> vm.select(entries.filter { it.slot == slot }.map { it.id }) },
        onCopyFromDay = { copyFromFor = it },
        onAdjustTarget = if (resolved != null) ({ adjusting = true }) else null,
        onWeekly = { showWeek = true },
    )
    if (showWeek && weekly != null) {
        WeekBudgetDialog(weekly, LocalDate.now(), onSetCount = vm::setDayCount, onDismiss = { showWeek = false })
    }
    if (adjusting && resolved != null) {
        DayTargetDialog(
            day = day,
            current = shown ?: resolved,
            weeklyPlan = weekly?.weeklyPlan,
            weekly = weekly,
            ai = dayAi,
            onAskAi = vm::askDayAi,
            onSet = { k, p, c, f, fib, src, note, share -> vm.setDayTarget(k, p, c, f, fib, src, note, share); adjusting = false },
            onBackToPlan = { vm.clearDayTarget(); adjusting = false },
            onDismiss = { vm.dismissDayAi(); adjusting = false },
        )
    }
    placing?.let { action ->
        PlaceDialog(
            title = "${action.label} ${if (selection.size == 1) "1 item" else "${selection.size} items"} to…",
            confirm = action.label,
            today = LocalDate.now(),
            onDismiss = { placing = null },
        ) { d, s ->
            placing = null
            if (action == PlaceAction.COPY) vm.copySelected(d, s) else vm.moveSelected(d, s)
        }
    }
    if (namingSelection) {
        NameDialog(
            title = "Save ${selection.size} item(s) as a meal",
            initial = entries.firstOrNull { it.id in selection }?.slot?.let { "${it.label} ${day.format(DateTimeFormatter.ofPattern("d MMM"))}" }.orEmpty(),
            confirm = "Save",
            onDismiss = { namingSelection = false },
        ) { vm.saveSelectedAsMeal(it); namingSelection = false }
    }
    copyFromFor?.let { slot ->
        CopyFromDayDialog(
            targetDay = day,
            targetSlot = slot,
            load = vm::entriesOn,
            onDismiss = { copyFromFor = null },
        ) { list -> vm.copyEntries(list, day, slot); copyFromFor = null }
    }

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
    selection: Set<Long> = emptySet(),
    selectionActions: SelectionActions = SelectionActions(),
    onSelectSlot: (MealSlot) -> Unit = {},
    onCopyFromDay: (MealSlot) -> Unit = {},
    onAdjustTarget: (() -> Unit)? = null,
    onWeekly: () -> Unit = {},
) {
    var picking by remember { mutableStateOf(false) }
    val selecting = selection.isNotEmpty()
    Column(Modifier.fillMaxSize()) {
    if (selecting) SelectionBar(selection.size, state.entries.size, selectionActions)
    LazyColumn(
        Modifier.fillMaxWidth().weight(1f).testTag("today_list"),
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
        item { SummaryCard(state, onAdjustTarget, onWeekly) }
        MealSlot.entries.forEach { slot ->
            val list = state.entries.filter { it.slot == slot }
            item(key = "slot_${slot.name}") {
                SlotCard(
                    slot = slot,
                    entries = list,
                    canCopyToToday = state.day != state.today,
                    onAdd = { onAdd(slot) },
                    onEdit = { e -> if (selecting) selectionActions.toggle(e) else onEdit(e) },
                    onSaveAsMeal = { onSaveSlotAsMeal(slot) },
                    onCopyToToday = { onCopySlotToToday(slot) },
                    selection = selection,
                    onLongPress = selectionActions.toggle,
                    onSelectAll = { onSelectSlot(slot) },
                    onCopyFromDay = { onCopyFromDay(slot) },
                )
            }
        }
        item { Spacer(Modifier.height(72.dp)) }
    }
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
private fun SummaryCard(state: TodayState, onAdjust: (() -> Unit)?, onWeekly: () -> Unit = {}) {
    val t = state.target
    val total = state.total
    SectionCard(
        title = "Summary",
        subtitle = if (t == null) "Set targets in Profile to track progress" else state.targetNote,
        trailing = onAdjust?.let { { TextButton(onClick = it, modifier = Modifier.testTag("adjust_day_target")) { Text("Adjust") } } },
    ) {
        state.weekly?.let { WeeklyNoteRow(it, onWeekly) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            CalorieRing(total.kcal, t?.kcal, macros = total)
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
    selection: Set<Long> = emptySet(),
    onLongPress: (LogEntryEntity) -> Unit = {},
    onSelectAll: () -> Unit = {},
    onCopyFromDay: () -> Unit = {},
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
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.testTag("slot_menu_${slot.name}")) { Icon(Icons.Filled.MoreVert, "${slot.label} options") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (entries.isNotEmpty()) {
                            DropdownMenuItem(text = { Text("Select items") }, onClick = { menu = false; onSelectAll() }, modifier = Modifier.testTag("menu_select"))
                            DropdownMenuItem(text = { Text("Save as meal") }, onClick = { menu = false; onSaveAsMeal() })
                            if (canCopyToToday) DropdownMenuItem(text = { Text("Copy to today") }, onClick = { menu = false; onCopyToToday() })
                        }
                        DropdownMenuItem(text = { Text("Copy from another day…") }, onClick = { menu = false; onCopyFromDay() }, modifier = Modifier.testTag("menu_copy_from"))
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
                EntryRow(e, selecting = selection.isNotEmpty(), selected = e.id in selection, onClick = { onEdit(e) }, onLongClick = { onLongPress(e) })
            }
            MacroLine(sum, Modifier.padding(top = 4.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(e: LogEntryEntity, selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
            .padding(vertical = 6.dp).testTag("entry_${e.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) Checkbox(checked = selected, onCheckedChange = { onClick() }, modifier = Modifier.testTag("entry_check_${e.id}"))
        entryThumb(e)?.let { PhotoThumb(it, Modifier.size(40.dp).testTag("entry_thumb_${e.id}")); Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f)) {
            Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (e.amountLabel.isNotBlank()) Text(e.amountLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("${fmtKcal(e.nutrients.kcal)} kcal", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun PhotoThumb(path: String, modifier: Modifier = Modifier) {
    CroppedPhoto(path, "Food photo", modifier.clip(RoundedCornerShape(8.dp)))
}

/** Photo file [path] in a pop-up, larger and uncropped. A tap on it, outside it, or back closes it. */
@Composable
fun PhotoViewer(path: String, onDismiss: () -> Unit) {
    val bmp = remember(path) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            // Under ~1600 px a side: plenty for a pop-up, far less memory than a full camera photo.
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        }.getOrNull()
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.testTag("photo_viewer")) {
            Box {
                if (bmp != null) {
                    Image(
                        bmp, contentDescription = "Food photo, enlarged", contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)
                            .clickable(onClickLabel = "Close") { onDismiss() }.testTag("photo_viewer_image"),
                    )
                } else {
                    Text("Couldn't open the photo.", modifier = Modifier.padding(24.dp))
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(36.dp)
                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f), androidx.compose.foundation.shape.CircleShape)
                        .testTag("photo_viewer_close"),
                ) {
                    Icon(Icons.Filled.Close, "Close photo", tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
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
    var slot by remember(entry.id) { mutableStateOf(entry.slot) }
    // Changing the amount scales the calories, macros, weight and label with it.
    val portion = remember(entry.id) { PortionAmount(entry.amountLabel, entry.grams) }
    val values = remember(entry.id) { ScaledNutrients(entry.nutrients) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit entry") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                entryThumb(entry)?.let { photo ->
                    var viewing by remember { mutableStateOf(false) }
                    PhotoThumb(photo, Modifier.fillMaxWidth().height(140.dp).clickable(onClickLabel = "Show photo larger") { viewing = true }.testTag("edit_photo"))
                    if (viewing) PhotoViewer(photo) { viewing = false }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("edit_name"))
                PortionAmountField(portion, values.factor, values::scaleTo, testTag = "edit_amount")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0.5, 1.5, 2.0).forEach { k ->
                        AssistChip(onClick = { values.scaleTo(values.factor * k) }, label = { Text("× ${com.nutrirecorder.app.data.fmt(k)}") }, modifier = Modifier.testTag("edit_scale_$k"))
                    }
                }
                NumberField("Calories", values.kcal, values::editKcal, Modifier.fillMaxWidth(), "kcal", testTag = "edit_kcal")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField("Protein", values.protein, values::editProtein, Modifier.weight(1f), "g", testTag = "edit_protein")
                    NumberField("Carbs", values.carbs, values::editCarbs, Modifier.weight(1f), "g", testTag = "edit_carbs")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField("Fat", values.fat, values::editFat, Modifier.weight(1f), "g", testTag = "edit_fat")
                    NumberField("Fibre", values.fiber, values::editFiber, Modifier.weight(1f), "g")
                }
                SlotChipsWrapped(slot) { slot = it }
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("edit_save"),
                enabled = values.kcalValue > 0,
                onClick = {
                    onSave(
                        entry.copy(
                            name = name.trim().ifBlank { entry.name },
                            amountLabel = portion.labelFor(values.factor),
                            grams = portion.gramsFor(values.factor),
                            slot = slot,
                            nutrients = values.result(),
                        ),
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete, modifier = Modifier.testTag("edit_delete")) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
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

enum class PlaceAction(val label: String) { COPY("Copy"), MOVE("Move") }

/** What the selection bar does; defaults do nothing so previews and tests can leave them out. */
class SelectionActions(
    val toggle: (LogEntryEntity) -> Unit = {},
    val selectAll: () -> Unit = {},
    val clear: () -> Unit = {},
    val copy: () -> Unit = {},
    val move: () -> Unit = {},
    val saveAsMeal: () -> Unit = {},
    val delete: () -> Unit = {},
)

@Composable
private fun SelectionBar(count: Int, total: Int, a: SelectionActions) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().testTag("selection_bar")) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = a.clear, modifier = Modifier.testTag("sel_clear")) { Icon(Icons.Filled.Close, "Cancel selection") }
                Text("$count selected", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).testTag("selection_count"))
                if (count < total) TextButton(onClick = a.selectAll, modifier = Modifier.testTag("sel_all")) { Text("Select all") }
            }
            val pad = PaddingValues(horizontal = 8.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = a.copy, contentPadding = pad, modifier = Modifier.testTag("sel_copy")) { Text("Copy to…") }
                TextButton(onClick = a.move, contentPadding = pad, modifier = Modifier.testTag("sel_move")) { Text("Move to…") }
                TextButton(onClick = a.saveAsMeal, contentPadding = pad, modifier = Modifier.testTag("sel_meal")) { Text("Save meal") }
                TextButton(onClick = a.delete, contentPadding = pad, modifier = Modifier.testTag("sel_delete")) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/** Picks a day and meal to copy or move entries to. A null meal keeps each entry's own meal. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaceDialog(title: String, confirm: String, today: LocalDate, onDismiss: () -> Unit, onConfirm: (LocalDate, MealSlot?) -> Unit) {
    var day by remember { mutableStateOf(today) }
    var slot by remember { mutableStateOf<MealSlot?>(null) }
    var picking by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Day", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(today.minusDays(1), today, today.plusDays(1)).forEach { d ->
                        FilterChip(selected = day == d, onClick = { day = d }, label = { Text(dayTitle(d, today)) }, modifier = Modifier.testTag("place_day_${d.toEpochDay() - today.toEpochDay()}"))
                    }
                }
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth().testTag("place_pick_date")) {
                    Text(day.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy")))
                }
                Text("Meal", style = MaterialTheme.typography.labelLarge)
                FilterChip(selected = slot == null, onClick = { slot = null }, label = { Text("Same meal as now") }, modifier = Modifier.testTag("place_same_slot"))
                MealSlot.entries.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { s ->
                            FilterChip(selected = slot == s, onClick = { slot = s }, label = { Text(s.label) }, modifier = Modifier.width(120.dp).testTag("place_slot_${s.name}"))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(day, slot) }, modifier = Modifier.testTag("place_confirm")) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (picking) {
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state = pickerState) }
    }
}

/**
 * Browses another day and copies the ticked entries into [targetSlot] of [targetDay]. Starts on
 * the day before, with the same meal ticked ("same breakfast as yesterday").
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CopyFromDayDialog(
    targetDay: LocalDate,
    targetSlot: MealSlot,
    load: suspend (LocalDate) -> List<LogEntryEntity>,
    onDismiss: () -> Unit,
    onCopy: (List<LogEntryEntity>) -> Unit,
) {
    var source by remember { mutableStateOf(targetDay.minusDays(1)) }
    var list by remember { mutableStateOf<List<LogEntryEntity>?>(null) }
    var picked by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(source) {
        list = null
        val l = load(source)
        list = l
        picked = l.filter { it.slot == targetSlot }.map { it.id }.toSet()
    }
    val chosen = list.orEmpty().filter { it.id in picked }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Copy into ${targetSlot.label.lowercase()}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { source = source.minusDays(1) }, modifier = Modifier.testTag("copy_from_prev")) { Icon(Icons.Filled.KeyboardArrowLeft, "Earlier day") }
                    TextButton(onClick = { picking = true }, modifier = Modifier.weight(1f).testTag("copy_from_day")) {
                        Text(source.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy")))
                    }
                    IconButton(onClick = { source = source.plusDays(1) }) { Icon(Icons.Filled.KeyboardArrowRight, "Later day") }
                }
                val l = list
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    when {
                        l == null -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        l.isEmpty() -> EmptyHint("Nothing logged that day")
                        else -> MealSlot.entries.forEach { slot ->
                            val inSlot = l.filter { it.slot == slot }
                            if (inSlot.isEmpty()) return@forEach
                            val allOn = inSlot.all { it.id in picked }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(slot.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = { picked = if (allOn) picked - inSlot.map { it.id }.toSet() else picked + inSlot.map { it.id } }) {
                                    Text(if (allOn) "None" else "All")
                                }
                            }
                            inSlot.forEach { e ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { picked = if (e.id in picked) picked - e.id else picked + e.id }.testTag("copy_from_entry_${e.id}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = e.id in picked, onCheckedChange = null)
                                    Column(Modifier.weight(1f)) {
                                        Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (e.amountLabel.isNotBlank()) Text(e.amountLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text("${fmtKcal(e.nutrients.kcal)} kcal", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onCopy(chosen) }, enabled = chosen.isNotEmpty(), modifier = Modifier.testTag("copy_from_confirm")) {
                Text(if (chosen.isEmpty()) "Copy" else "Copy ${chosen.size}")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (picking) {
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = source.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { source = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state = pickerState) }
    }
}

/**
 * This day's targets: the plan (base + weekday), a minor AI adjustment for what the day holds, or
 * your own numbers. Without the weekly budget only this day changes; with it, the day keeps
 * following the week and the days left give the change back.
 */
@Composable
fun DayTargetDialog(
    day: LocalDate,
    current: com.nutrirecorder.app.data.ResolvedTarget,
    ai: DayAiUi,
    onAskAi: (String) -> Unit,
    /** kcal, protein, carbs, fat, fibre, source, note, and the week's share the numbers started from. */
    onSet: (Double, Double, Double, Double, Double?, com.nutrirecorder.app.data.TargetSource, String, Double) -> Unit,
    onBackToPlan: () -> Unit,
    onDismiss: () -> Unit,
    /** The plan to start from and compare with; the weekday plan when null (with the weekly budget: plus the week's share). */
    weeklyPlan: com.nutrirecorder.app.data.ResolvedTarget? = null,
    /** The weekly budget, when it's on: a change here is given back over the days left. */
    weekly: com.nutrirecorder.app.data.WeeklyBudget? = null,
) {
    val planned = weeklyPlan ?: current.planned(day)
    /** "With the weekly budget: 2,240 kcal for this day; the days left give back the rest." */
    @Composable
    fun WeeklyOutcome(newKcal: Double) {
        val w = weekly ?: return
        if (w.heldBy != null || kotlin.math.abs(newKcal - planned.kcal) < 1) return
        val ends = w.dayKcalWith(newKcal)
        Text(
            "With the weekly budget: ${fmtKcal(ends)} kcal for this day; the ${if (w.daysLeft == 1) "week" else "days left"} give back the rest.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("day_weekly_outcome"),
        )
    }
    var note by rememberSaveable { mutableStateOf("") }
    var manual by remember { mutableStateOf(false) }
    // Typed numbers start from (and are saved with) the week's share the edit starts from, not the day's live change.
    val editFrom = weekly?.editFrom ?: current
    val editShare = weekly?.share ?: current.dayTarget?.weeklyKcal ?: 0.0
    var kcal by remember { mutableStateOf(editFrom.kcal.toField0()) }
    var p by remember { mutableStateOf(editFrom.protein.toField0()) }
    var c by remember { mutableStateOf(editFrom.carbs.toField0()) }
    var f by remember { mutableStateOf(editFrom.fat.toField0()) }
    fun line(k: Double, pr: Double, cb: Double, ft: Double) = "${fmtKcal(k)} kcal · P ${pr.toInt()} · C ${cb.toInt()} · F ${ft.toInt()} g"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Targets for ${dayTitle(day, LocalDate.now()).lowercase()}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Plan: " + line(planned.kcal, planned.protein, planned.carbs, planned.fat) + (planned.label(day)?.let { "\n$it" } ?: ""), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("day_plan"))
                if (current.basis == com.nutrirecorder.app.data.TargetBasis.DAY) {
                    Text("Now: " + line(current.kcal, current.protein, current.carbs, current.fat), fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("day_current"))
                    current.dayTarget?.note?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                HorizontalDivider()
                if (manual) {
                    NumberField("Calories", kcal, { kcal = it }, Modifier.fillMaxWidth(), "kcal", testTag = "day_kcal")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        NumberField("Protein", p, { p = it }, Modifier.weight(1f), "g")
                        NumberField("Carbs", c, { c = it }, Modifier.weight(1f), "g")
                        NumberField("Fat", f, { f = it }, Modifier.weight(1f), "g")
                    }
                    kcal.toAmount()?.let { WeeklyOutcome(it) }
                } else when (ai) {
                    is DayAiUi.Loading -> {
                        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(if (ai.chars == 0) "Thinking…" else "Writing… (${ai.chars} characters)", style = MaterialTheme.typography.bodySmall)
                    }
                    is DayAiUi.Result -> {
                        val s = ai.suggestion
                        Text(ai.provider, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(line(s.kcal, s.protein, s.carbs, s.fat), fontWeight = FontWeight.Bold, modifier = Modifier.testTag("day_ai_values"))
                        Text("${com.nutrirecorder.app.data.DayAdjust.signed(s.kcal - planned.kcal)} kcal compared with the plan", style = MaterialTheme.typography.bodySmall)
                        WeeklyOutcome(s.kcal)
                        if (s.reason.isNotBlank()) Text(s.reason, style = MaterialTheme.typography.bodyMedium)
                        if (s.capped) Text("Limited to a minor change (±${(com.nutrirecorder.app.ai.NutritionAi.MAX_DAILY_CHANGE * 100).toInt()} % calories).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                    else -> {
                        Text(
                            "Let your AI fine-tune this day for its training and plans. It sees the plan, what you've eaten, your recent training and the next day's plan" +
                                if (weeklyPlan != null) ", and how this week stands against its budget." else ".",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        VoiceTextField(note, { note = it }, voiceTag = "day_ai_note_mic", placeholder = { Text("e.g. ran 28 km this morning, or rest day") }, modifier = Modifier.fillMaxWidth().testTag("day_ai_note"))
                        if (ai is DayAiUi.Error) Text(ai.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("day_ai_error"))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onAskAi(note) }, modifier = Modifier.testTag("day_ai_ask")) { Text("Ask AI") }
                            TextButton(onClick = { manual = true }, modifier = Modifier.testTag("day_manual")) { Text("Set myself") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                manual -> TextButton(
                    onClick = { onSet(kcal.toAmount() ?: planned.kcal, p.toAmount() ?: planned.protein, c.toAmount() ?: planned.carbs, f.toAmount() ?: planned.fat, planned.fiber, com.nutrirecorder.app.data.TargetSource.MANUAL, "", editShare) },
                    enabled = (kcal.toAmount() ?: 0.0) >= 1000,
                    modifier = Modifier.testTag("day_save"),
                ) { Text("Use for this day") }
                ai is DayAiUi.Result -> TextButton(
                    onClick = { ai.suggestion.let { onSet(it.kcal, it.protein, it.carbs, it.fat, it.fiber, com.nutrirecorder.app.data.TargetSource.AI, it.reason, ai.weeklyKcal) } },
                    modifier = Modifier.testTag("day_ai_apply"),
                ) { Text("Use for this day") }
                else -> Unit
            }
        },
        dismissButton = {
            Row {
                if (current.basis == com.nutrirecorder.app.data.TargetBasis.DAY) TextButton(onClick = onBackToPlan, modifier = Modifier.testTag("day_back_to_plan")) { Text("Back to plan") }
                TextButton(onClick = onDismiss) { Text(if (ai is DayAiUi.Loading) "Cancel" else "Close") }
            }
        },
    )
}

private fun Double.toField0(): String = kotlin.math.round(this).toLong().toString()
