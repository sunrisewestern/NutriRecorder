package com.nutrirecorder.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nutrirecorder.app.ai.EstimatedItem
import com.nutrirecorder.app.ai.NutritionAi
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.fmt
import com.nutrirecorder.app.data.fmtKcal
import com.nutrirecorder.app.food.FoodMatch
import com.nutrirecorder.app.food.matchGrams
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoScreen(vm: PhotoViewModel, day: LocalDate, slot: MealSlot, onClose: () -> Unit, onOpenAiSettings: () -> Unit) {
    val photos by vm.photos.collectAsStateWithLifecycle()
    val preparing by vm.preparing.collectAsStateWithLifecycle()
    val hasPhotos = photos.isNotEmpty() || preparing > 0
    val ui by vm.ui.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val provider by vm.provider.collectAsStateWithLifecycle()
    val matches by vm.matches.collectAsStateWithLifecycle()
    var hint by rememberSaveable { mutableStateOf("") }
    var chosenSlot by rememberSaveable { mutableStateOf(slot) }
    var saveMeal by remember { mutableStateOf(false) }

    val source = rememberPhotoSource(vm::addPhoto)

    fun close() { vm.discard(); onClose() }
    BackHandler { close() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI estimate · ${dayTitle(day, LocalDate.now())}") },
                navigationIcon = { IconButton(onClick = ::close, modifier = Modifier.testTag("close_photo")) { Icon(Icons.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                if (provider == null) {
                    SectionCard("AI provider needed", subtitle = "AI estimates use your own AI provider (Claude, GPT, Gemini, …); for photos, a model that accepts images.") {
                        Button(onClick = onOpenAiSettings) { Text("Set up AI") }
                    }
                } else {
                    Text("Using $provider", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("photo_provider"))
                }
            }
            // Without photos the text is the description of the food; with them, instructions for the estimate.
            // Either way it can be typed first and goes with the first estimate.
            if (items.isEmpty()) item {
                VoiceTextField(
                    hint, { hint = it },
                    voiceTag = "photo_hint_mic",
                    label = { Text(if (!hasPhotos) "Describe what you ate, or add photos" else "Instructions for the AI (optional)") },
                    placeholder = {
                        Text(
                            if (!hasPhotos) "e.g. two scrambled eggs with butter, a slice of sourdough toast and a latte"
                            else "e.g. large bowl, cooked in olive oil, I ate half, ignore the drink",
                        )
                    },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth().testTag("photo_hint"),
                )
            }
            // Up to MAX_AI_PHOTOS photos of the same meal: other angles, close-ups, its packaging or label.
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PhotoPicker(
                        PhotoAttachments(photos, preparing, vm::addPhoto, vm::removePhoto),
                        source,
                        tag = "estimate",
                        enabled = ui !is PhotoUi.Analyzing,
                        primaryTake = true,
                    )
                    if (photos.size == 1 && ui !is PhotoUi.Analyzing) Text(
                        "Add more photos of the same meal (another angle, the packaging or its label) for a better estimate.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Photos, a description, or both.
            if (ui !is PhotoUi.Analyzing && (hasPhotos || items.isEmpty())) {
                item {
                    val ready = provider != null && (photos.isNotEmpty() || hint.isNotBlank()) && preparing == 0
                    if (items.isEmpty()) Button(onClick = { vm.analyze(hint) }, enabled = ready, modifier = Modifier.fillMaxWidth().testTag("analyze")) {
                        Text(
                            when {
                                photos.size > 1 -> "Estimate from ${photos.size} photos"
                                photos.isEmpty() && preparing == 0 -> "Estimate from description"
                                else -> "Estimate nutrition"
                            },
                        )
                    } else OutlinedButton(onClick = { vm.analyze(hint) }, enabled = ready, modifier = Modifier.fillMaxWidth().testTag("analyze")) {
                        Text("Estimate again from scratch")
                    }
                }
            }
            when (val s = ui) {
                is PhotoUi.Analyzing -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(if (s.chars == 0) (if (photos.isNotEmpty()) "Looking at your food…" else "Thinking about your food…") else "Writing the estimate… (${s.chars} characters)", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = vm::cancel) { Text("Cancel") }
                    }
                }
                is PhotoUi.Error -> item { Text(s.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("photo_error")) }
                is PhotoUi.Review -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("photo_adjust_error")) }
                        PhotoReviewContent(
                            items = items,
                            notes = s.notes,
                            provider = s.provider,
                            slot = chosenSlot,
                            onSlot = { chosenSlot = it },
                            onItems = vm::setItems,
                            onLog = { vm.log(day, chosenSlot, onClose) },
                            onSaveMeal = { saveMeal = true },
                            onAdjust = if (provider != null) { text -> vm.analyze(text, adjust = true) } else null,
                            matches = matches,
                            onPick = vm::pick,
                            onSearchOnline = vm::searchOnline,
                        )
                    }
                }
                PhotoUi.Idle -> Unit
            }
        }
    }
    if (saveMeal) {
        NameDialog("Save as a meal", items.firstOrNull()?.name.orEmpty(), "Save", onDismiss = { saveMeal = false }) { vm.saveAsMeal(it); saveMeal = false }
    }
}

@Composable
fun PhotoPreview(path: String, modifier: Modifier = Modifier, maxHeight: androidx.compose.ui.unit.Dp = 260.dp) {
    SizedPhoto(path, modifier.fillMaxWidth().heightIn(max = maxHeight).clip(RoundedCornerShape(16.dp))) {
        Image(it, contentDescription = "Food photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth())
    }
}

/** Editable list of what the AI found. Stateless so it can be tested with fake estimates. */
@Composable
fun PhotoReviewContent(
    items: List<EstimatedItem>,
    notes: String,
    provider: String,
    slot: MealSlot,
    onSlot: (MealSlot) -> Unit,
    onItems: (List<EstimatedItem>) -> Unit,
    onLog: () -> Unit,
    onSaveMeal: () -> Unit,
    /** Asks the AI to change the estimate as the text says; null hides that box. */
    onAdjust: ((String) -> Unit)? = null,
    /** What each item may be, by [PhotoViewModel.matchKey]. */
    matches: Map<String, ItemMatches> = emptyMap(),
    /** Uses a food for item i, or the AI's values again (null). */
    onPick: ((Int, FoodMatch?) -> Unit)? = null,
    /** Looks item i up in the online food databases. */
    onSearchOnline: ((Int) -> Unit)? = null,
) {
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var adjust by rememberSaveable { mutableStateOf("") }
    val total = Nutrients.sum(items.map { it.nutrients })
    SectionCard("Estimate", subtitle = provider) {
        if (notes.isNotBlank()) Text(notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        items.forEachIndexed { i, it ->
            Row(Modifier.fillMaxWidth().clickable { editing = i }.padding(vertical = 6.dp).testTag("estimate_item_$i"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(it.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(it.grams?.let { g -> "${fmt(g)} g" }, it.confidence.takeIf { c -> c.isNotBlank() }?.let { c -> "$c confidence" }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MacroLine(it.nutrients)
                }
                Text("${fmtKcal(it.nutrients.kcal)} kcal")
                IconButton(onClick = { onItems(items.filterIndexed { j, _ -> j != i }) }) { Icon(Icons.Filled.Clear, "Remove ${it.name}") }
            }
            if (onPick != null) MatchChips(i, it, matches[PhotoViewModel.matchKey(it)], onPick, onSearchOnline)
        }
        TextButton(onClick = { editing = -1 }) { Icon(Icons.Filled.Add, null); Text("Add item") }
        Text("Total ${fmtKcal(total.kcal)} kcal", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("estimate_total"))
        MacroLine(total)
        NutritionAi.consistencyNote(total)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
        if (onAdjust != null) {
            VoiceTextField(
                adjust, { adjust = it },
                voiceTag = "photo_adjust_mic",
                label = { Text("Tell the AI what to change") },
                placeholder = { Text("e.g. the rice was about 200 g, no dressing, add a glass of orange juice") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().testTag("photo_adjust_text"),
            )
            OutlinedButton(
                onClick = { onAdjust(adjust.trim()); adjust = "" },
                enabled = adjust.isNotBlank() && items.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().testTag("photo_adjust"),
            ) { Text("Adjust with AI") }
        }
        SlotChipsWrapped(slot, onSlot)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onLog, enabled = items.isNotEmpty(), modifier = Modifier.weight(1f).testTag("log_estimate")) { Text("Log ${items.size} item(s)") }
            OutlinedButton(onClick = onSaveMeal, enabled = items.isNotEmpty()) { Text("Save as meal") }
        }
    }
    editing?.let { idx ->
        EstimatedItemDialog(
            initial = items.getOrNull(idx),
            onDismiss = { editing = null },
            onSave = { item ->
                onItems(if (idx in items.indices) items.mapIndexed { j, x -> if (j == idx) item else x } else items + item)
                editing = null
            },
        )
    }
}

/**
 * What item [index] may be: the person's foods and meals, else database foods, as chips. The picked
 * one is ticked; tapping it again goes back to the AI's estimate.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MatchChips(index: Int, item: EstimatedItem, found: ItemMatches?, onPick: (Int, FoodMatch?) -> Unit, onSearchOnline: ((Int) -> Unit)?) {
    // The picked food stays on show (so it can be undone) even if the lookups were redone without it.
    val options = found?.options.orEmpty().let { list ->
        val picked = item.pick?.match
        if (picked != null && list.none { it.key == picked.key }) listOf(picked) + list else list
    }
    val online = found?.online ?: OnlineSearch.NOT_YET
    // Online is offered unless the item is one of the person's own foods by name.
    val showOnline = onSearchOnline != null && found != null && options.none { it.exact } && online != OnlineSearch.DONE
    val weight = item.matchGrams
    if (options.isEmpty() && !showOnline && item.pick == null && online != OnlineSearch.DONE) return
    Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item.pick?.let { pick ->
            Text(
                "AI estimate: ${fmtKcal(pick.ai.nutrients.kcal)} kcal" + (pick.ai.name.takeIf { n -> n != item.name }?.let { n -> " for \"$n\"" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("match_ai_$index"),
            )
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEachIndexed { j, option ->
                val selected = item.pick?.match?.key == option.key
                val kcal = option.portion(weight).nutrients.kcal
                androidx.compose.material3.FilterChip(
                    selected = selected,
                    onClick = { onPick(index, if (selected) null else option) },
                    label = { Text("${option.sourceLabel}: ${option.name} · ${fmtKcal(kcal)} kcal", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = if (selected) ({ Icon(Icons.Filled.Check, null) }) else null,
                    modifier = Modifier.testTag("match_${index}_$j"),
                )
            }
            if (showOnline) {
                androidx.compose.material3.AssistChip(
                    onClick = { onSearchOnline?.invoke(index) },
                    enabled = online != OnlineSearch.SEARCHING,
                    label = {
                        Text(
                            when (online) {
                                OnlineSearch.SEARCHING -> "Searching online…"
                                OnlineSearch.FAILED -> "Online search failed: retry"
                                else -> "Search online"
                            },
                        )
                    },
                    modifier = Modifier.testTag("match_online_$index"),
                )
            }
        }
        if (online == OnlineSearch.DONE && found?.onlineAdded == 0) {
            Text("Nothing new found online.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("match_none_$index"))
        }
    }
}

/** Edit one estimated item. Changing the weight scales the nutrients with it. */
@Composable
private fun EstimatedItemDialog(initial: EstimatedItem?, onDismiss: () -> Unit, onSave: (EstimatedItem) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial?.name.orEmpty()) }
    var grams by rememberSaveable { mutableStateOf(initial?.grams.toField()) }
    var kcal by rememberSaveable { mutableStateOf(initial?.nutrients?.kcal.toField()) }
    var p by rememberSaveable { mutableStateOf(initial?.nutrients?.protein.toField()) }
    var c by rememberSaveable { mutableStateOf(initial?.nutrients?.carbs.toField()) }
    var f by rememberSaveable { mutableStateOf(initial?.nutrients?.fat.toField()) }
    val baseGrams = initial?.grams
    // Scaling always starts from a fixed anchor (weight + values), so typing a weight digit by
    // digit doesn't compound. Editing a value by hand moves the anchor to what's on screen.
    var anchorGrams by rememberSaveable { mutableStateOf(baseGrams ?: 0.0) }
    var anchor by rememberSaveable { mutableStateOf(listOf(kcal, p, c, f)) }
    // Values typed by hand: then they are the person's own, no longer a picked food's.
    var valuesEdited by rememberSaveable { mutableStateOf(false) }

    fun onGrams(v: String) {
        grams = v
        val new = v.toAmount() ?: return
        if (anchorGrams > 0 && new > 0) {
            val k = new / anchorGrams
            val scaled = anchor.map { it.toAmount()?.let { x -> (x * k).toField() } ?: it }
            kcal = scaled[0]; p = scaled[1]; c = scaled[2]; f = scaled[3]
        }
    }

    fun reanchor() {
        valuesEdited = true
        anchor = listOf(kcal, p, c, f)
        grams.toAmount()?.takeIf { it > 0 }?.let { anchorGrams = it }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add item" else "Edit item") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("est_name"))
                NumberField("Weight", grams, ::onGrams, Modifier.fillMaxWidth(), "g", testTag = "est_grams")
                if (baseGrams != null) Text("Changing the weight scales the values.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                NumberField("Calories", kcal, { kcal = it; reanchor() }, Modifier.fillMaxWidth(), "kcal", testTag = "est_kcal")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField("Protein", p, { p = it; reanchor() }, Modifier.weight(1f), "g")
                    NumberField("Carbs", c, { c = it; reanchor() }, Modifier.weight(1f), "g")
                    NumberField("Fat", f, { f = it; reanchor() }, Modifier.weight(1f), "g")
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    val base = initial?.nutrients ?: Nutrients()
                    val oldG = baseGrams
                    val newG = grams.toAmount()
                    val k = if (oldG != null && oldG > 0 && newG != null) newG / oldG else 1.0
                    val edited = EstimatedItem(
                        name = name.trim(),
                        grams = newG,
                        nutrients = base.scale(k).copy(kcal = kcal.toAmount() ?: 0.0, protein = p.toAmount() ?: 0.0, carbs = c.toAmount() ?: 0.0, fat = f.toAmount() ?: 0.0),
                        confidence = initial?.confidence.orEmpty(),
                        // The English name only fits while the name is the same.
                        searchName = if (initial != null && name.trim() == initial.name) initial.searchName else "",
                    )
                    // A picked food stays picked through a new weight, not through new values, a new name or no weight.
                    val pick = initial?.pick?.takeIf { !valuesEdited && edited.name == initial.name && (newG != null || initial.grams == null) }
                    onSave(
                        if (pick == null) edited else {
                            val portion = pick.match.portion(newG ?: initial.matchGrams)
                            edited.copy(nutrients = portion.nutrients, grams = portion.grams ?: newG, pick = pick)
                        },
                    )
                },
                modifier = Modifier.testTag("est_save"),
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
