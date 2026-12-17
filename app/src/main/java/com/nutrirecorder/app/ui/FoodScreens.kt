package com.nutrirecorder.app.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.nutrirecorder.app.ai.FoodSuggestion
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.PortionAmount
import com.nutrirecorder.app.data.fmt
import com.nutrirecorder.app.data.fmtKcal
import com.nutrirecorder.app.food.FoodHit
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.time.LocalDate

// ---------------------------------------------------------------------------------------------
// Search pane (used when adding to the diary, in the Foods tab, and when adding ingredients)
// ---------------------------------------------------------------------------------------------

@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, barcode: BarcodeInput?, modifier: Modifier = Modifier) {
    // The keyboard's search key only closes the keyboard: local results are already showing, and
    // online databases are searched only from the "Search online" button (they rate-limit).
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        modifier = modifier.fillMaxWidth().testTag("search_field"),
        placeholder = { Text("Search foods, e.g. oatmeal, 鸡胸肉") },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = {
            Row {
                if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Clear, "Clear") }
                if (barcode != null) BarcodeScanButton(barcode)
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        shape = RoundedCornerShape(14.dp),
    )
}

/**
 * Local first: your foods and the built-in USDA copy while typing. Open Food Facts and USDA online
 * are searched only when you tap "Search online", which stays at the top of the results.
 */
fun LazyListScope.searchResults(state: SearchState, onPick: (FoodEntity) -> Unit, onSubmit: () -> Unit) {
    if (state.query.isBlank()) {
        item { EmptyHint("Type a food. Your own foods and the built-in USDA database show up as you type; tap \"Search online\" to look further.") }
        return
    }
    val q = state.query.trim()
    val offlineHits = state.offline.distinctBy { it.sourceId }
    if (state.submitted != q && q.length >= 2) {
        item(key = "online_bar") {
            val n = state.local.size + offlineHits.size
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (n == 0) "No matches on this phone" else "$n on this phone",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("local_count"),
                )
                OutlinedButton(onClick = onSubmit, modifier = Modifier.testTag("search_online")) { Text("Search online") }
            }
        }
    }
    if (state.local.isNotEmpty()) {
        item { ResultHeader("My foods") }
        items(state.local, key = { "local_${it.id}" }) { f -> FoodRow(f, onClick = { onPick(f) }) }
    }
    val offline = offlineHits
    if (offline.isNotEmpty()) {
        item(key = "h_offline") { ResultHeader("USDA (offline)") }
        items(offline, key = { "offline_${it.sourceId}" }) { hit -> HitRow(hit, onClick = { onPick(hit.toEntity()) }) }
    }
    if (state.submitted != q) return
    onlineSection("Open Food Facts", state.off, "off", onPick)
    // Foods already listed from the offline copy aren't repeated.
    val shown = offline.mapTo(HashSet()) { it.sourceId }
    onlineSection("USDA FoodData Central", state.usda.copy(results = state.usda.results.filterNot { it.sourceId in shown }), "usda", onPick)
}

private fun LazyListScope.onlineSection(title: String, s: SourceState, key: String, onPick: (FoodEntity) -> Unit) {
    item(key = "h_$key") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ResultHeader(title, Modifier.weight(1f))
            if (s.loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        }
    }
    when {
        s.error != null -> item(key = "e_$key") { EmptyHint("$title: ${s.error}") }
        !s.loading && s.results.isEmpty() -> item(key = "n_$key") { EmptyHint("No matches") }
        else -> items(s.results.distinctBy { it.sourceId }, key = { "${key}_${it.sourceId}" }) { hit -> HitRow(hit, onClick = { onPick(hit.toEntity()) }) }
    }
}

@Composable
private fun ResultHeader(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = modifier.padding(top = 12.dp, bottom = 4.dp))
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun FoodRow(f: FoodEntity, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, trailing: @Composable (() -> Unit)? = null) {
    val basis = if (f.per100g) "per 100 g" else "per ${f.servingLabel.ifBlank { "serving" }}"
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClick?.let { "More options" }).padding(vertical = 8.dp, horizontal = 4.dp).testTag("food_${f.id}_${f.sourceId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        f.photoPath?.let { PhotoThumb(it, Modifier.size(44.dp).testTag("food_thumb_${f.id}")); Spacer(Modifier.size(10.dp)) }
        Column(Modifier.weight(1f)) {
            Text(f.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(f.brand, "${fmtKcal(f.nutrients.kcal)} kcal $basis", f.source.label).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MacroLine(f.nutrients)
        }
        trailing?.invoke()
    }
}

@Composable
fun HitRow(h: FoodHit, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp).testTag("hit_${h.source.name}_${h.sourceId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(h.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(h.brand, "${fmtKcal(h.per100.kcal)} kcal per 100 g", h.servingLabel.takeIf { it.isNotBlank() }?.let { "serving $it" } ?: "")
                    .filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MacroLine(h.per100)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MealRow(m: MealWithItems, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, trailing: @Composable (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClick?.let { "More options" }).padding(vertical = 8.dp, horizontal = 4.dp).testTag("meal_${m.meal.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        m.meal.photoPath?.let { PhotoThumb(it, Modifier.size(44.dp).testTag("meal_thumb_${m.meal.id}")); Spacer(Modifier.size(10.dp)) }
        Column(Modifier.weight(1f)) {
            Text(m.meal.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val per = if (m.meal.servings != 1.0) " per serving (makes ${fmt(m.meal.servings)})" else ""
            Text(
                "${m.items.size} item(s) · ${fmtKcal(m.perServing.kcal)} kcal$per",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MacroLine(m.perServing)
        }
        trailing?.invoke()
    }
}

// ---------------------------------------------------------------------------------------------
// Barcode scanning (Google Play services code scanner: no camera permission)
// ---------------------------------------------------------------------------------------------

/** Returns the scanned code, null when cancelled; throws with a readable message otherwise. */
suspend fun scanBarcode(context: Context): String? {
    val options = GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E, Barcode.FORMAT_CODE_128)
        .build()
    val scanner = GmsBarcodeScanning.getClient(context, options)
    // The scanner UI is a Play services module; ask for it up front so a first scan doesn't fail.
    try {
        ModuleInstall.getClient(context).installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build()).await()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        // The scan below reports a readable error if the module still isn't there.
    }
    // Listeners instead of await(): closing the scanner is a normal "no code", not a coroutine cancellation.
    return suspendCancellableCoroutine { cont ->
        scanner.startScan()
            .addOnSuccessListener { cont.resume(it.rawValue) }
            .addOnCanceledListener { cont.resume(null) }
            .addOnFailureListener { e ->
                cont.resumeWithException(
                    IllegalStateException("Barcode scanner unavailable: ${e.message?.ifBlank { null } ?: "Google Play services module not ready yet, try again in a moment"}"),
                )
            }
    }
}

// ---------------------------------------------------------------------------------------------
// Add-to-diary screen
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddFoodScreen(
    vm: FoodsViewModel,
    day: LocalDate,
    slot: MealSlot,
    startMode: AddMode,
    onClose: () -> Unit,
    /** Opens the food editor; [fromLabel] starts it with the camera open for "Fill in with AI". */
    onCreateFood: (barcode: String?, fromLabel: Boolean) -> Unit,
) {
    val search by vm.search.collectAsStateWithLifecycle()
    val foods by vm.foods.collectAsStateWithLifecycle()
    val meals by vm.meals.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(if (startMode == AddMode.MEALS) 2 else 0) }
    var picked by remember { mutableStateOf<FoodEntity?>(null) }
    var detailFood by remember { mutableStateOf<FoodEntity?>(null) }
    val sortedFoods = remember(foods, sort) { foods.sortedFoods(sort) }
    val sortedMeals = remember(meals, sort) { meals.sortedMeals(sort) }
    var pickedMeal by remember { mutableStateOf<MealWithItems?>(null) }
    var notFound by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val barcode = rememberBarcodeInput(
        onCode = { code ->
            when (val r = vm.lookupBarcode(code)) {
                is BarcodeResult.Found -> picked = r.food
                is BarcodeResult.NotFound -> notFound = r.code
                is BarcodeResult.Failed -> scope.launch { snackbar.showSnackbar(r.message) }
            }
        },
        onError = { snackbar.showSnackbar(it) },
    )
    // Scan once when opened in barcode mode, not again after rotation.
    var autoScanned by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(startMode) { if (startMode == AddMode.BARCODE && !autoScanned) { autoScanned = true; barcode.camera() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Add to ${slot.label.lowercase()} · ${dayTitle(day, LocalDate.now())}") },
                navigationIcon = { IconButton(onClick = onClose, modifier = Modifier.testTag("close_add")) { Icon(Icons.Filled.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().padding(horizontal = 16.dp)) {
            SegmentedSwitcher(tab, listOf("Search", "My foods", "My meals"), { tab = it })
            Spacer(Modifier.height(8.dp))
            when (tab) {
                0 -> {
                    SearchField(search.query, vm::setQuery, barcode)
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        searchResults(search, onPick = { picked = it }, onSubmit = vm::submitSearch)
                    }
                }
                1 -> key(sort) { LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { onCreateFood(null, false) }, modifier = Modifier.testTag("add_new_food")) { Icon(Icons.Filled.Add, null); Text("New food") }
                            TextButton(onClick = { onCreateFood(null, true) }, modifier = Modifier.testTag("add_from_label")) { Text("Photo + AI") }
                            Spacer(Modifier.weight(1f))
                            if (foods.isNotEmpty()) LibrarySortButton(sort, vm::setSort)
                        }
                    }
                    if (foods.isEmpty()) item { EmptyHint("No saved foods yet. Foods you log from a search are kept here.") }
                    items(sortedFoods, key = { it.id }) { f -> FoodRow(f, onClick = { detailFood = f }) }
                } }
                else -> key(sort) { LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (meals.isNotEmpty()) item { Row { Spacer(Modifier.weight(1f)); LibrarySortButton(sort, vm::setSort) } }
                    if (meals.isEmpty()) item { EmptyHint("No meals yet. Create them in the Foods tab, or save a meal from the diary.") }
                    items(sortedMeals, key = { it.meal.id }) { m -> MealRow(m, onClick = { pickedMeal = m }) }
                } }
            }
        }
    }

    picked?.let { f ->
        PortionDialog(
            food = f,
            slot = slot,
            confirmLabel = "Add",
            onDismiss = { picked = null },
            onConfirm = { amount, unit, s -> vm.logFood(day, s, f, amount, unit); picked = null },
        )
    }
    detailFood?.let { f ->
        FoodDetailDialog(f, slot, onDismiss = { detailFood = null }, onAdd = { amount, unit, s -> vm.logFood(day, s, f, amount, unit); detailFood = null })
    }
    pickedMeal?.let { m ->
        MealDetailDialog(m, slot, onDismiss = { pickedMeal = null }, onAdd = { servings, s -> vm.logMeal(day, s, m, servings); pickedMeal = null })
    }
    notFound?.let { code ->
        BarcodeNotFoundDialog(
            code, foods,
            onDismiss = { notFound = null },
            onCreate = { label -> notFound = null; onCreateFood(code, label) },
            onLink = { f -> notFound = null; scope.launch { vm.linkBarcode(f, code)?.let { picked = it } } },
        )
    }
}

/**
 * A scanned barcode that nobody knows: create a food for it (label photo or typed values), or register it on a
 * food already saved. Either way, scanning it next time finds that food.
 */
@Composable
fun BarcodeNotFoundDialog(
    code: String,
    foods: List<FoodEntity>,
    onDismiss: () -> Unit,
    onCreate: (fromLabel: Boolean) -> Unit,
    onLink: (FoodEntity) -> Unit,
) {
    var linking by rememberSaveable(code) { mutableStateOf(false) }
    if (linking) {
        LinkBarcodeDialog(code, foods, onDismiss = { linking = false }, onPick = onLink)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("barcode_not_found"),
        title = { Text("Product not found") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Barcode $code isn't in Open Food Facts or your foods. Create a food for it, or give it to a food you already have. Next time the barcode finds it.")
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { onCreate(true) }, modifier = Modifier.fillMaxWidth().testTag("not_found_label")) { Text("New food: photo of label") }
                TextButton(onClick = { onCreate(false) }, modifier = Modifier.fillMaxWidth().testTag("not_found_type")) { Text("New food: type values") }
                TextButton(
                    onClick = { linking = true },
                    enabled = foods.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().testTag("not_found_link"),
                ) { Text("Link to one of my foods") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Picks a saved food to register [code] on; asks first when that food already has another barcode. */
@Composable
fun LinkBarcodeDialog(code: String, foods: List<FoodEntity>, onDismiss: () -> Unit, onPick: (FoodEntity) -> Unit) {
    var filter by rememberSaveable { mutableStateOf("") }
    var replacing by remember { mutableStateOf<FoodEntity?>(null) }
    val shown = remember(foods, filter) {
        foods.filter { filter.isBlank() || it.name.contains(filter, true) || it.brand.contains(filter, true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("link_barcode"),
        title = { Text("Link barcode $code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Which food is it? Scanning this barcode will open it.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    filter, { filter = it },
                    placeholder = { Text("Filter") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    modifier = Modifier.fillMaxWidth().testTag("link_filter"),
                )
                LazyColumn(Modifier.heightIn(max = 360.dp).testTag("link_list")) {
                    if (shown.isEmpty()) item { EmptyHint("No food matches.") }
                    items(shown, key = { it.id }) { f ->
                        FoodRow(f, onClick = { if (f.barcode != null && f.barcode != code) replacing = f else onPick(f) })
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    replacing?.let { f ->
        AlertDialog(
            onDismissRequest = { replacing = null },
            title = { Text("Replace its barcode?") },
            text = { Text("${f.name} already has barcode ${f.barcode}. A food keeps one barcode, so that one will no longer find it.") },
            confirmButton = { TextButton(onClick = { replacing = null; onPick(f) }, modifier = Modifier.testTag("confirm_replace_barcode")) { Text("Replace") } },
            dismissButton = { TextButton(onClick = { replacing = null }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Foods tab: library, meals, online search
// ---------------------------------------------------------------------------------------------

@Composable
fun FoodsTab(
    vm: FoodsViewModel,
    tab: Int,
    onTab: (Int) -> Unit,
    onEditFood: (Long?) -> Unit,
    onEditMeal: (Long?) -> Unit,
    /** Opens the editor for a new food with this barcode; [fromLabel] starts with the label camera. */
    onCreateFoodForBarcode: (code: String, fromLabel: Boolean) -> Unit,
) {
    val search by vm.search.collectAsStateWithLifecycle()
    val foods by vm.foods.collectAsStateWithLifecycle()
    val meals by vm.meals.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    var picked by remember { mutableStateOf<FoodEntity?>(null) }
    // Detail pop-ups and long-press menus hold ids, so they show the latest values after an edit.
    var detailFood by remember { mutableStateOf<Long?>(null) }
    var detailMeal by remember { mutableStateOf<Long?>(null) }
    var menuFood by remember { mutableStateOf<Long?>(null) }
    var menuMeal by remember { mutableStateOf<Long?>(null) }
    var deleteFood by remember { mutableStateOf<FoodEntity?>(null) }
    var deleteMeal by remember { mutableStateOf<MealWithItems?>(null) }
    var filter by rememberSaveable { mutableStateOf("") }
    var mealFilter by rememberSaveable { mutableStateOf("") }
    var notFound by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    val barcode = rememberBarcodeInput(
        onCode = { code ->
            when (val r = vm.lookupBarcode(code)) {
                is BarcodeResult.Found -> picked = r.food
                is BarcodeResult.NotFound -> notFound = r.code
                is BarcodeResult.Failed -> scope.launch { snackbar.showSnackbar(r.message) }
            }
        },
        onError = { snackbar.showSnackbar(it) },
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            when (tab) {
                0 -> ExtendedFloatingActionButton(onClick = { onEditFood(null) }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("New food") }, modifier = Modifier.testTag("new_food"))
                1 -> ExtendedFloatingActionButton(onClick = { onEditMeal(null) }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("New meal") }, modifier = Modifier.testTag("new_meal"))
                else -> Unit
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().padding(horizontal = 16.dp).padding(top = 12.dp)) {
            SegmentedSwitcher(tab, listOf("My foods", "My meals", "Search"), onTab)
            Spacer(Modifier.height(8.dp))
            when (tab) {
                0 -> {
                    LibraryFilter(filter, { filter = it }, sort, vm::setSort, "food_filter")
                    val shown = remember(foods, sort, filter) {
                        foods.sortedFoods(sort).filter { filter.isBlank() || it.name.contains(filter, true) || it.brand.contains(filter, true) }
                    }
                    // A new order starts at the top (keyed state), not wherever the old first item moved to.
                    key(sort) { LazyColumn(Modifier.fillMaxSize().testTag("food_list"), contentPadding = PaddingValues(bottom = 88.dp)) {
                        if (shown.isEmpty()) item { EmptyHint("Your foods: ones you create, and online foods you log or save.") }
                        items(shown, key = { it.id }) { f ->
                            Box {
                                FoodRow(f, onClick = { detailFood = f.id }, onLongClick = { menuFood = f.id }) {
                                    IconButton(onClick = { vm.toggleFavorite(f) }) {
                                        Icon(if (f.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (f.favorite) "Unfavourite" else "Favourite", tint = if (f.favorite) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                LibraryItemMenu(
                                    expanded = menuFood == f.id,
                                    onDismiss = { menuFood = null },
                                    onAdd = { detailFood = f.id },
                                    onEdit = { onEditFood(f.id) },
                                    onDelete = { deleteFood = f },
                                )
                            }
                        }
                    } }
                }
                1 -> {
                    LibraryFilter(mealFilter, { mealFilter = it }, sort, vm::setSort, "meal_filter")
                    val shown = remember(meals, sort, mealFilter) {
                        meals.sortedMeals(sort).filter { mealFilter.isBlank() || it.meal.name.contains(mealFilter, true) }
                    }
                    key(sort) { LazyColumn(Modifier.fillMaxSize().testTag("meal_list"), contentPadding = PaddingValues(bottom = 88.dp)) {
                        if (shown.isEmpty()) item { EmptyHint("Meals you build here (or save from the diary) can be logged in one tap.") }
                        items(shown, key = { it.meal.id }) { m ->
                            Box {
                                MealRow(m, onClick = { detailMeal = m.meal.id }, onLongClick = { menuMeal = m.meal.id })
                                LibraryItemMenu(
                                    expanded = menuMeal == m.meal.id,
                                    onDismiss = { menuMeal = null },
                                    onAdd = { detailMeal = m.meal.id },
                                    onEdit = { onEditMeal(m.meal.id) },
                                    onDelete = { deleteMeal = m },
                                )
                            }
                        }
                    } }
                }
                else -> {
                    SearchField(search.query, vm::setQuery, barcode)
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        searchResults(search, onPick = { picked = it }, onSubmit = vm::submitSearch)
                    }
                }
            }
        }
    }

    val now = MealSlot.forTime(java.time.LocalTime.now())
    picked?.let { f ->
        PortionDialog(
            food = f,
            slot = now,
            confirmLabel = "Log today",
            onDismiss = { picked = null },
            onConfirm = { amount, unit, s -> vm.logFood(LocalDate.now(), s, f, amount, unit); picked = null },
            extraAction = if (f.id == 0L || !f.favorite) "Save" to { vm.saveToLibrary(f); picked = null } else null,
        )
    }
    // A food or meal deleted while its pop-up was about to open: forget it (outside composition).
    LaunchedEffect(detailFood, detailMeal, foods, meals) {
        if (detailFood != null && foods.none { it.id == detailFood }) detailFood = null
        if (detailMeal != null && meals.none { it.meal.id == detailMeal }) detailMeal = null
    }
    detailFood?.let { id -> foods.firstOrNull { it.id == id } }?.let { f ->
        FoodDetailDialog(
            f, now,
            onDismiss = { detailFood = null },
            onAdd = { amount, unit, s -> vm.logFood(LocalDate.now(), s, f, amount, unit); detailFood = null },
            onEdit = { detailFood = null; onEditFood(f.id) },
        )
    }
    detailMeal?.let { id -> meals.firstOrNull { it.meal.id == id } }?.let { m ->
        MealDetailDialog(
            m, now,
            onDismiss = { detailMeal = null },
            onAdd = { servings, s -> vm.logMeal(LocalDate.now(), s, m, servings); detailMeal = null },
            onEdit = { detailMeal = null; onEditMeal(m.meal.id) },
        )
    }
    deleteFood?.let { f ->
        ConfirmDeleteDialog(f.name, "My foods", onDismiss = { deleteFood = null }) { vm.deleteFood(f); deleteFood = null }
    }
    notFound?.let { code ->
        BarcodeNotFoundDialog(
            code, foods,
            onDismiss = { notFound = null },
            onCreate = { label -> notFound = null; onCreateFoodForBarcode(code, label) },
            onLink = { f -> notFound = null; scope.launch { vm.linkBarcode(f, code)?.let { detailFood = it.id } } },
        )
    }
    deleteMeal?.let { m ->
        ConfirmDeleteDialog(m.meal.name, "My meals", onDismiss = { deleteMeal = null }) { vm.deleteMeal(m.meal); deleteMeal = null }
    }
}

/** Filter box with the sort button beside it. */
@Composable
private fun LibraryFilter(text: String, onText: (String) -> Unit, sort: LibrarySort, onSort: (LibrarySort) -> Unit, tag: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, onText, placeholder = { Text("Filter") }, singleLine = true, modifier = Modifier.weight(1f).testTag(tag), shape = RoundedCornerShape(14.dp))
        LibrarySortButton(sort, onSort)
    }
}

// ---------------------------------------------------------------------------------------------
// Custom food editor
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoodEditorScreen(
    vm: FoodsViewModel,
    foodId: Long?,
    barcode: String?,
    onClose: () -> Unit,
    /** Day and meal to log the food to after saving (opened from "Add"); null just saves it. */
    logTo: Pair<LocalDate, MealSlot>? = null,
    /** Open the camera for "Fill in with AI" straight away (a nutrition label or the food). */
    scanLabel: Boolean = false,
) {
    var original by remember { mutableStateOf<FoodEntity?>(null) }
    var loaded by remember { mutableStateOf(foodId == null) }
    LaunchedEffect(foodId) {
        if (foodId != null) { original = vm.food(foodId); loaded = true }
    }
    // Same frame as the editor while the food loads, instead of an empty screen for a moment.
    if (!loaded) { EditorPlaceholder("Edit food", onClose); return }
    val base = original ?: vm.newFood(barcode)
    var confirmDelete by remember { mutableStateOf(false) }
    // Saved from "Add" and waiting to be logged; saveable so a rotation can't lead to saving it twice.
    var savedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var saving by remember { mutableStateOf(false) }
    var toLog by remember { mutableStateOf<FoodEntity?>(null) }
    LaunchedEffect(savedId) { toLog = savedId?.let { vm.food(it) } }
    val aiHelp by vm.aiHelp.collectAsStateWithLifecycle()
    val aiPhotos = vm.aiPhotos.attachments()
    val activity = LocalContext.current.findActivity()
    // A rotation keeps a running AI request (a photo would otherwise have to be taken again).
    DisposableEffect(Unit) { onDispose { if (activity?.isChangingConfigurations != true) vm.closeAiHelp() } }
    FoodEditorContent(
        initial = base,
        isNew = original == null,
        onClose = onClose,
        onSave = { food ->
            if (!saving && savedId == null) {
                saving = true
                vm.saveFood(food) { id -> saving = false; if (logTo == null) onClose() else savedId = id }
            }
        },
        onDelete = { confirmDelete = true },
        aiHelp = aiHelp,
        onAskAi = vm::askFoodAi,
        onAiDone = vm::resetAiHelp,
        cameraOnOpen = scanLabel,
        aiPhotos = aiPhotos,
        drawPicture = vm::drawPicture,
        barcodeOwner = vm::foodWithBarcode,
    )
    // Saved from "Add": log it right away (dismissing keeps it in My foods without logging).
    val log = logTo
    toLog?.let { f ->
        if (log != null) PortionDialog(
            food = f,
            slot = log.second,
            confirmLabel = "Add",
            onDismiss = { toLog = null; savedId = null; onClose() },
            onConfirm = { amount, unit, s -> vm.logFood(log.first, s, f, amount, unit); toLog = null; savedId = null; onClose() },
        )
    }
    if (confirmDelete && original != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${original!!.name}?") },
            text = { Text("Diary entries and meals that used it keep their values.") },
            confirmButton = { TextButton(onClick = { vm.deleteFood(original!!); confirmDelete = false; onClose() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoodEditorContent(
    initial: FoodEntity,
    isNew: Boolean,
    onClose: () -> Unit,
    onSave: (FoodEntity) -> Unit,
    onDelete: () -> Unit,
    aiHelp: AiHelpState = AiHelpState.Idle,
    /** Request text, "per 100 g" basis and the values already in the form (null if none); null hides the AI card. */
    onAskAi: ((String, Boolean, FoodSuggestion?) -> Unit)? = null,
    onAiDone: () -> Unit = {},
    /** Open the camera for "Fill in with AI" when the editor first shows. */
    cameraOnOpen: Boolean = false,
    /** Photos for "Fill in with AI"; null hides its photo buttons. */
    aiPhotos: PhotoAttachments? = null,
    /** Draws a picture from a prompt and returns its thumbnail's path; null hides "AI picture". */
    drawPicture: (suspend (String) -> String)? = null,
    /** The food that has a barcode now (to say saving moves it); null hides the barcode row. */
    barcodeOwner: (suspend (String) -> FoodEntity?)? = null,
) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var brand by rememberSaveable { mutableStateOf(initial.brand) }
    var per100 by rememberSaveable { mutableStateOf(initial.per100g) }
    var servingGrams by rememberSaveable { mutableStateOf(initial.servingGrams.toField()) }
    var servingLabel by rememberSaveable { mutableStateOf(initial.servingLabel) }
    var kcal by rememberSaveable { mutableStateOf(if (isNew) "" else initial.nutrients.kcal.toField()) }
    var p by rememberSaveable { mutableStateOf(if (isNew) "" else initial.nutrients.protein.toField()) }
    var c by rememberSaveable { mutableStateOf(if (isNew) "" else initial.nutrients.carbs.toField()) }
    var f by rememberSaveable { mutableStateOf(if (isNew) "" else initial.nutrients.fat.toField()) }
    var fiber by rememberSaveable { mutableStateOf(initial.nutrients.fiber.toField()) }
    var sugar by rememberSaveable { mutableStateOf(initial.nutrients.sugar.toField()) }
    var sodium by rememberSaveable { mutableStateOf(initial.nutrients.sodiumMg.toField()) }
    var photoPath by rememberSaveable { mutableStateOf(initial.photoPath) }
    var barcode by rememberSaveable { mutableStateOf(initial.barcode) }
    var barcodeError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val macroKcal = (p.toAmount() ?: 0.0) * 4 + (c.toAmount() ?: 0.0) * 4 + (f.toAmount() ?: 0.0) * 9
    val resolvedKcal = kcal.toAmount()?.takeIf { it > 0 } ?: macroKcal
    val valid = name.isNotBlank() && resolvedKcal > 0
    var aiNote by rememberSaveable { mutableStateOf("") }
    // What's in the form, sent along so the AI can adjust it; null while nothing is filled in.
    val current = Nutrients(
        kcal = resolvedKcal, protein = p.toAmount() ?: 0.0, carbs = c.toAmount() ?: 0.0, fat = f.toAmount() ?: 0.0,
        fiber = fiber.toAmount(), sugar = sugar.toAmount(), sodiumMg = sodium.toAmount(),
    ).takeIf { it.kcal > 0 }?.let { FoodSuggestion(name.trim(), brand.trim(), per100, servingLabel.trim(), servingGrams.toAmount()?.takeIf { g -> g > 0 }, it, "") }
    // A finished AI answer fills the form once; everything stays editable before saving.
    LaunchedEffect(aiHelp) {
        val r = aiHelp as? AiHelpState.Food ?: return@LaunchedEffect
        val sg = r.suggestion
        // A new food takes the AI's cleaned-up name (a label's printed one only if none was typed); an adjusted
        // one takes whatever the AI kept or changed.
        if (sg.name.isNotBlank() && (name.isBlank() || r.adjusted || (isNew && !sg.fromLabel))) name = sg.name
        if (sg.brand.isNotBlank() && (brand.isBlank() || r.adjusted)) brand = sg.brand
        // Adjusting on the same basis: an optional value the answer leaves out keeps what was there.
        val keepMissing = r.adjusted && sg.per100g == per100
        per100 = sg.per100g
        if (sg.servingLabel.isNotBlank() && sg.servingLabel != servingLabel) {
            servingLabel = sg.servingLabel
            servingGrams = sg.servingGrams?.toField().orEmpty() // a new serving never keeps the old one's weight
        } else sg.servingGrams?.let { servingGrams = it.toField() }
        kcal = sg.nutrients.kcal.toField(); p = sg.nutrients.protein.toField(); c = sg.nutrients.carbs.toField(); f = sg.nutrients.fat.toField()
        if (sg.nutrients.fiber != null || !keepMissing) fiber = sg.nutrients.fiber.toField()
        if (sg.nutrients.sugar != null || !keepMissing) sugar = sg.nutrients.sugar.toField()
        if (sg.nutrients.sodiumMg != null || !keepMissing) sodium = sg.nutrients.sodiumMg.toField()
        aiNote = listOf(
            "${if (sg.fromLabel) "Read from the label" else if (r.adjusted) "Adjusted" else "Filled in"} by ${r.providerLabel}. Check the values before saving.",
            sg.notes,
        ).filter { it.isNotBlank() }.joinToString(" ")
        // The photos go away with the answer; the first one becomes the picture, unless that was only the label.
        val photos = aiPhotos?.paths.orEmpty()
        if (photoPath == null && photos.isNotEmpty() && !(sg.fromLabel && photos.size == 1)) photoPath = thumbnailOf(context, photos.first())
        onAiDone()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isNew) "New food" else "Edit food") },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "Back") } },
                actions = {
                    if (!isNew) TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                },
            )
        },
    ) { pad ->
        Column(
            // imePadding: the form scrolls above the keyboard, so the focused field stays in view.
            Modifier.padding(pad).consumeWindowInsets(pad).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (onAskAi != null) {
                AiHelpCard(
                    hint = if (current != null) "What to change, e.g. \"make it per 1 slice (30 g)\" or \"it's the light version\""
                    else "Describe it or add instructions, e.g. \"Costco rotisserie chicken\", \"per 1 cookie\", \"use the per 100 g column\"",
                    state = aiHelp,
                    note = aiNote,
                    onAsk = { onAskAi(it, per100, current) },
                    onCancel = onAiDone,
                    photos = aiPhotos,
                    startOpen = isNew,
                    closedSubtitle = "Ask AI to change it, e.g. per serving instead of per 100 g",
                    askLabel = if (current != null) "Adjust" else "Fill in",
                    cameraOnOpen = cameraOnOpen,
                )
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("food_name"))
            OutlinedTextField(brand, { brand = it }, label = { Text("Brand (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("food_brand"))
            ThumbnailRow(
                photoPath, { photoPath = it }, tag = "food",
                draw = drawPicture?.let { d -> { d(com.nutrirecorder.app.ai.ImageGen.prompt(name, brand)) } },
                drawEnabled = name.isNotBlank(),
            )
            if (barcodeOwner != null) {
                BarcodeRow(barcode, initial.id, barcodeOwner, barcodeError, onError = { barcodeError = it }) { barcode = it; barcodeError = null }
            } else barcode?.let { Text("Barcode $it", style = MaterialTheme.typography.bodySmall) }
            if (initial.source != FoodSource.CUSTOM) Text("From ${initial.source.label}; your edits are kept.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Values are", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = per100, onClick = { per100 = true }, label = { Text("per 100 g") }, modifier = Modifier.testTag("basis_100g"))
                FilterChip(selected = !per100, onClick = { per100 = false }, label = { Text("per serving") }, modifier = Modifier.testTag("basis_serving"))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(servingLabel, { servingLabel = it }, label = { Text("Serving name") }, placeholder = { Text("1 cup") }, singleLine = true, modifier = Modifier.weight(1f))
                NumberField("Serving weight", servingGrams, { servingGrams = it }, Modifier.weight(1f), "g")
            }
            if (!per100 && servingGrams.toAmount() == null) Text("Without a serving weight this food can only be logged in servings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            NumberField("Calories", kcal, { kcal = it }, Modifier.fillMaxWidth(), "kcal", testTag = "food_kcal")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Protein", p, { p = it }, Modifier.weight(1f), "g", testTag = "food_protein")
                NumberField("Carbs", c, { c = it }, Modifier.weight(1f), "g", testTag = "food_carbs")
                NumberField("Fat", f, { f = it }, Modifier.weight(1f), "g", testTag = "food_fat")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Fibre", fiber, { fiber = it }, Modifier.weight(1f), "g")
                NumberField("Sugar", sugar, { sugar = it }, Modifier.weight(1f), "g")
                NumberField("Sodium", sodium, { sodium = it }, Modifier.weight(1f), "mg")
            }
            if ((kcal.toAmount() ?: 0.0) <= 0 && macroKcal > 0) Text("Calories will be ${fmtKcal(macroKcal)} kcal (from macros).", style = MaterialTheme.typography.bodySmall)
            com.nutrirecorder.app.profile.TargetCalculator.mismatch(kcal.toAmount() ?: 0.0, p.toAmount() ?: 0.0, c.toAmount() ?: 0.0, f.toAmount() ?: 0.0)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
            Button(
                onClick = {
                    onSave(
                        initial.copy(
                            name = name.trim(),
                            brand = brand.trim(),
                            per100g = per100,
                            servingGrams = servingGrams.toAmount()?.takeIf { it > 0 },
                            servingLabel = servingLabel.trim(),
                            nutrients = Nutrients(
                                kcal = resolvedKcal,
                                protein = p.toAmount() ?: 0.0,
                                carbs = c.toAmount() ?: 0.0,
                                fat = f.toAmount() ?: 0.0,
                                fiber = fiber.toAmount(),
                                sugar = sugar.toAmount(),
                                sodiumMg = sodium.toAmount(),
                            ),
                            favorite = if (isNew) true else initial.favorite,
                            photoPath = photoPath,
                            barcode = barcode,
                        ),
                    )
                },
                enabled = valid,
                modifier = Modifier.fillMaxWidth().testTag("food_save"),
            ) { Text("Save") }
        }
    }
}

/**
 * The food's barcode, with Scan (camera, picture or typed) to set or change it and Remove. Says when the code
 * belongs to another food now: saving moves it here.
 */
@Composable
private fun BarcodeRow(
    code: String?,
    foodId: Long,
    owner: suspend (String) -> FoodEntity?,
    error: String?,
    onError: (String?) -> Unit,
    onCode: (String?) -> Unit,
) {
    val input = rememberBarcodeInput(onCode = { onCode(it) }, onError = { onError(it) }, typedLabel = "Use")
    var otherFood by remember { mutableStateOf<FoodEntity?>(null) }
    LaunchedEffect(code, foodId) {
        otherFood = null
        otherFood = code?.let { runCatching { owner(it) }.getOrNull() }?.takeIf { it.id != foodId }
    }
    Column(Modifier.fillMaxWidth().testTag("barcode_row")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Barcode", style = MaterialTheme.typography.labelLarge)
                Text(
                    code ?: "None. Add one so scanning the package finds this food.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (code != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("barcode_value"),
                )
            }
            if (input.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            BarcodeScanButton(input, if (code == null) "Add" else "Change")
            if (code != null) TextButton(onClick = { onCode(null) }, modifier = Modifier.testTag("barcode_remove")) { Text("Remove") }
        }
        otherFood?.let {
            Text(
                "${it.name} has this barcode now; saving moves it to this food.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.testTag("barcode_moves"),
            )
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

// ---------------------------------------------------------------------------------------------
// Meal editor
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MealEditorScreen(vm: FoodsViewModel, mealId: Long?, onClose: () -> Unit) {
    var loaded by remember { mutableStateOf(mealId == null) }
    var original by remember { mutableStateOf<MealWithItems?>(null) }
    LaunchedEffect(mealId) {
        if (mealId != null) original = vm.meal(mealId)
        vm.openDraft(mealId ?: 0L, original?.items.orEmpty())
        loaded = true
    }
    if (!loaded) { EditorPlaceholder("Edit meal", onClose); return }
    fun close() { vm.closeDraft(); onClose() }
    // Leaving without saving drops the draft, so reopening the meal shows what's saved.
    BackHandler { close() }
    var confirmDelete by remember { mutableStateOf(false) }
    val search by vm.search.collectAsStateWithLifecycle()
    val foods by vm.foods.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val aiHelp by vm.aiHelp.collectAsStateWithLifecycle()
    val aiPhotos = vm.aiPhotos.attachments()
    val activity = LocalContext.current.findActivity()
    DisposableEffect(Unit) { onDispose { if (activity?.isChangingConfigurations != true) vm.closeAiHelp() } }
    MealEditorContent(
        initial = original,
        items = vm.mealDraft,
        search = search,
        libraryFoods = foods,
        onQuery = vm::setQuery,
        onSubmit = vm::submitSearch,
        onClose = ::close,
        onSave = { meal, items -> vm.saveMeal(meal, items) { close() } },
        onDelete = { confirmDelete = true },
        aiHelp = aiHelp,
        onAskAi = vm::askMealAi,
        onAiDone = vm::resetAiHelp,
        aiPhotos = aiPhotos,
        drawPicture = vm::drawPicture,
        sort = sort,
        onSort = vm::setSort,
    )
    if (confirmDelete && original != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${original!!.meal.name}?") },
            text = { Text("Diary entries already logged from it are kept.") },
            confirmButton = { TextButton(onClick = { vm.deleteMeal(original!!.meal); confirmDelete = false; close() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MealEditorContent(
    initial: MealWithItems?,
    /** The ingredient list being edited (owned by the caller so it survives rotation). */
    items: SnapshotStateList<MealItemEntity>,
    search: SearchState,
    libraryFoods: List<FoodEntity>,
    onQuery: (String) -> Unit,
    onSubmit: () -> Unit,
    onClose: () -> Unit,
    onSave: (MealEntity, List<MealItemEntity>) -> Unit,
    onDelete: () -> Unit,
    aiHelp: AiHelpState = AiHelpState.Idle,
    /** Request text, "makes servings", the meal name and the current ingredients; null hides the AI card. */
    onAskAi: ((String, Double?, String, List<MealItemEntity>) -> Unit)? = null,
    onAiDone: () -> Unit = {},
    /** Photos for "Fill in with AI"; null hides its photo buttons. */
    aiPhotos: PhotoAttachments? = null,
    /** Draws a picture from a prompt and returns its thumbnail's path; null hides "AI picture". */
    drawPicture: (suspend (String) -> String)? = null,
    /** Order of My foods in the ingredient picker; null [onSort] hides its sort button. */
    sort: LibrarySort = LibrarySort(),
    onSort: ((LibrarySort) -> Unit)? = null,
) {
    var name by rememberSaveable { mutableStateOf(initial?.meal?.name.orEmpty()) }
    var servings by rememberSaveable { mutableStateOf(fmt(initial?.meal?.servings ?: 1.0)) }
    var notes by rememberSaveable { mutableStateOf(initial?.meal?.notes.orEmpty()) }
    var photoPath by rememberSaveable { mutableStateOf(initial?.meal?.photoPath) }
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    var portionFor by remember { mutableStateOf<FoodEntity?>(null) }
    var editItem by remember { mutableStateOf<Int?>(null) }
    var manual by remember { mutableStateOf(false) }
    val total = Nutrients.sum(items.map { it.nutrients })
    val perServing = total.scale(1.0 / (servings.toAmount()?.takeIf { it > 0 } ?: 1.0))
    var aiNote by rememberSaveable { mutableStateOf("") }
    // AI ingredients are added to an empty list, or replace the list it was asked to update; each one stays editable.
    LaunchedEffect(aiHelp) {
        val r = aiHelp as? AiHelpState.Meal ?: return@LaunchedEffect
        val sg = r.suggestion
        val base = r.base
        if (base == null) {
            val wasEmpty = items.isEmpty()
            sg.items.forEach { e -> items += aiMealItem(e, null).copy(position = items.size) }
            if (name.isBlank() && sg.name.isNotBlank()) name = sg.name
            if (wasEmpty && sg.servingsGiven) servings = fmt(sg.servings)
            aiNote = listOf("${sg.items.size} ingredient(s) from ${r.providerLabel}. Check them before saving.", sg.notes).filter { it.isNotBlank() }.joinToString(" ")
        } else if (items.toList() != base) {
            // Ingredients were changed while the AI worked; its list would undo that.
            aiNote = "The ingredients changed while the AI was working, so its update wasn't applied. Ask again."
        } else {
            val used = mutableSetOf<Int>()
            val updated = sg.items.mapIndexed { i, e ->
                val old = e.ref?.takeIf { used.add(it) }?.let { base.getOrNull(it - 1) }
                aiMealItem(e, old).copy(position = i)
            }
            items.clear()
            items.addAll(updated)
            if (sg.name.isNotBlank()) name = sg.name
            if (sg.servingsGiven) servings = fmt(sg.servings)
            aiNote = listOf("Updated by ${r.providerLabel}: ${updated.size} ingredient(s). Check them before saving.", sg.notes).filter { it.isNotBlank() }.joinToString(" ")
        }
        // The photos go away with the answer; the first one becomes the meal's picture if it has none.
        aiPhotos?.paths?.firstOrNull()?.let { if (photoPath == null) photoPath = thumbnailOf(context, it) }
        onAiDone()
    }

    BackHandler(enabled = picking) { picking = false }
    if (picking) {
        IngredientPicker(
            search = search,
            libraryFoods = libraryFoods,
            sort = sort,
            onSort = onSort,
            onQuery = onQuery,
            onSubmit = onSubmit,
            onPick = { portionFor = it },
            onManual = { picking = false; manual = true },
            onClose = { picking = false },
        )
    } else {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (initial == null) "New meal" else "Edit meal") },
                    navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "Back") } },
                    actions = { if (initial != null) TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
                )
            },
        ) { pad ->
            LazyColumn(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize().testTag("meal_editor_list"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (onAskAi != null) {
                    item {
                        AiHelpCard(
                            hint = if (items.isNotEmpty()) "What to change, e.g. \"double the rice\", \"butter instead of oil\" or \"add a fried egg\""
                            else "Describe it or add instructions, e.g. \"chicken burrito bowl, large\", a recipe, or \"cooked in olive oil\"",
                            state = aiHelp,
                            note = aiNote,
                            onAsk = { onAskAi(it, servings.toAmount()?.takeIf { s -> s > 0 }, name.trim(), items.toList()) },
                            onCancel = onAiDone,
                            photos = aiPhotos,
                            startOpen = initial == null,
                            closedSubtitle = "Ask AI to change it, e.g. \"double the rice\"",
                            askLabel = if (items.isNotEmpty()) "Update" else "Fill in",
                        )
                    }
                }
                item { OutlinedTextField(name, { name = it }, label = { Text("Meal name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("meal_name")) }
                item {
                    ThumbnailRow(
                        photoPath, { photoPath = it }, tag = "meal",
                        draw = drawPicture?.let { d -> { d(com.nutrirecorder.app.ai.ImageGen.prompt(name, ingredients = items.map { it.name })) } },
                        drawEnabled = name.isNotBlank(),
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        NumberField("Makes servings", servings, { servings = it }, Modifier.weight(1f), testTag = "meal_makes")
                        Column(Modifier.weight(1.4f)) {
                            Text("${fmtKcal(perServing.kcal)} kcal / serving", fontWeight = FontWeight.Bold, modifier = Modifier.testTag("meal_per_serving"))
                            MacroLine(perServing)
                        }
                    }
                }
                item { ResultHeader("Ingredients (${items.size}) · ${fmtKcal(total.kcal)} kcal total") }
                if (items.isEmpty()) item { EmptyHint("Add ingredients from your foods, the online databases, or type them in.") }
                items(items.size) { i ->
                    val it = items[i]
                    Row(Modifier.fillMaxWidth().clickable { editItem = i }.padding(vertical = 6.dp).testTag("meal_item_$i"), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(it.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(it.amountLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("${fmtKcal(it.nutrients.kcal)} kcal")
                        IconButton(onClick = { if (i in items.indices) items.removeAt(i) }) { Icon(Icons.Filled.Clear, "Remove ${it.name}") }
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onQuery(""); picking = true }, modifier = Modifier.testTag("add_ingredient")) { Icon(Icons.Filled.Add, null); Text("Ingredient") }
                        OutlinedButton(onClick = { manual = true }, modifier = Modifier.testTag("add_manual_item")) { Text("Type values") }
                    }
                }
                item { OutlinedTextField(notes, { notes = it }, label = { Text("Notes (optional)") }, modifier = Modifier.fillMaxWidth()) }
                item {
                    Button(
                        onClick = {
                            onSave(
                                (initial?.meal ?: MealEntity(name = "")).copy(name = name.trim(), notes = notes.trim(), servings = servings.toAmount()?.takeIf { it > 0 } ?: 1.0, photoPath = photoPath),
                                items.toList(),
                            )
                        },
                        enabled = name.isNotBlank() && items.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth().testTag("meal_save"),
                    ) { Text("Save meal") }
                }
            }
        }
    }

    portionFor?.let { f ->
        PortionDialog(
            food = f,
            slot = null,
            confirmLabel = "Add",
            onDismiss = { portionFor = null },
            onConfirm = { amount, unit, _ ->
                items += MealItemEntity(
                    mealId = 0, position = items.size,
                    name = if (f.brand.isNotBlank()) "${f.name} (${f.brand})" else f.name,
                    amountLabel = f.portionLabel(amount, unit),
                    grams = f.gramsFor(amount, unit),
                    nutrients = f.nutrientsFor(amount, unit),
                    foodId = f.id.takeIf { it != 0L },
                )
                portionFor = null
                picking = false
            },
        )
    }
    if (manual || editItem != null) {
        val existing = editItem?.let { items.getOrNull(it) }
        ItemValuesDialog(
            initial = existing,
            onDismiss = { manual = false; editItem = null },
            onSave = { item ->
                val idx = editItem
                if (idx != null && idx < items.size) items[idx] = item else items += item
                manual = false; editItem = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IngredientPicker(
    search: SearchState,
    libraryFoods: List<FoodEntity>,
    sort: LibrarySort,
    onSort: ((LibrarySort) -> Unit)?,
    onQuery: (String) -> Unit,
    onSubmit: () -> Unit,
    onPick: (FoodEntity) -> Unit,
    onManual: () -> Unit,
    onClose: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Add ingredient") },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "Back") } },
                actions = { TextButton(onClick = onManual) { Text("Type values") } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().padding(horizontal = 16.dp)) {
            SearchField(search.query, onQuery, barcode = null)
            val sorted = remember(libraryFoods, sort) { libraryFoods.sortedFoods(sort) }
            // A new order starts at the top of the list.
            key(sort) { LazyColumn(Modifier.fillMaxSize().testTag("ingredient_list")) {
                if (search.query.isBlank()) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ResultHeader("My foods", Modifier.weight(1f))
                            if (onSort != null && libraryFoods.isNotEmpty()) LibrarySortButton(sort, onSort)
                        }
                    }
                    items(sorted, key = { "lib_${it.id}" }) { f -> FoodRow(f, onClick = { onPick(f) }) }
                } else {
                    searchResults(search, onPick, onSubmit)
                }
            } }
        }
    }
}

@Composable
private fun ItemValuesDialog(initial: MealItemEntity?, onDismiss: () -> Unit, onSave: (MealItemEntity) -> Unit) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    // A new ingredient is typed in; an existing one changes amount with its values scaling along.
    var amount by remember { mutableStateOf(initial?.amountLabel.orEmpty()) }
    var grams by remember { mutableStateOf(initial?.grams.toField()) }
    val portion = remember { initial?.let { PortionAmount(it.amountLabel, it.grams) } }
    val values = remember { ScaledNutrients(initial?.nutrients ?: Nutrients(), blank = initial == null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Ingredient" else "Edit ingredient") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("item_name"))
                if (portion != null) PortionAmountField(portion, values.factor, values::scaleTo, testTag = "item_amount")
                else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(amount, { amount = it }, label = { Text("Amount") }, singleLine = true, modifier = Modifier.weight(1f))
                    NumberField("Weight", grams, { grams = it }, Modifier.weight(1f), "g", testTag = "item_grams")
                }
                NumberField("Calories", values.kcal, values::editKcal, Modifier.fillMaxWidth(), "kcal", testTag = "item_kcal")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField("Protein", values.protein, values::editProtein, Modifier.weight(1f), "g", testTag = "item_protein")
                    NumberField("Carbs", values.carbs, values::editCarbs, Modifier.weight(1f), "g", testTag = "item_carbs")
                    NumberField("Fat", values.fat, values::editFat, Modifier.weight(1f), "g", testTag = "item_fat")
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && values.kcalValue > 0,
                onClick = {
                    onSave(
                        MealItemEntity(
                            mealId = initial?.mealId ?: 0, position = initial?.position ?: 0, name = name.trim(),
                            amountLabel = portion?.labelFor(values.factor) ?: amount.trim().ifBlank { grams.toAmount()?.let { "${fmt(it)} g" }.orEmpty() },
                            grams = if (portion != null) portion.gramsFor(values.factor) else grams.toAmount(),
                            nutrients = values.result(),
                            foodId = initial?.foodId,
                        ),
                    )
                },
                modifier = Modifier.testTag("item_save"),
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * "Fill in with AI" at the top of the food and meal editors: photos (the food, its package or its nutrition
 * label) and/or a description or instructions. With values already in the editor the AI adjusts them.
 */
@Composable
fun AiHelpCard(
    hint: String,
    state: AiHelpState,
    note: String,
    onAsk: (String) -> Unit,
    onCancel: () -> Unit,
    /** Photos sent with the text; null hides the photo buttons. */
    photos: PhotoAttachments? = null,
    /** Shown open (new foods and meals); otherwise behind "Use AI". */
    startOpen: Boolean = true,
    closedSubtitle: String = "Describe it and your AI estimates the values",
    /** The button's text without photos ("Fill in", "Adjust"). */
    askLabel: String = "Fill in",
    /** Opens the camera once when first shown (not again after rotation). */
    cameraOnOpen: Boolean = false,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val hasPhotos = photos != null && (photos.paths.isNotEmpty() || photos.preparing > 0)
    var open by rememberSaveable { mutableStateOf(startOpen || hasPhotos || cameraOnOpen) }
    LaunchedEffect(hasPhotos) { if (hasPhotos) open = true }
    val source = photos?.let { p -> rememberPhotoSource { uri, file -> open = true; p.onAdd(uri, file) } }
    var autoOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (cameraOnOpen && !autoOpened && source != null) { autoOpened = true; source.capture() } }
    val loading = state is AiHelpState.Loading
    SectionCard(
        title = "Fill in with AI",
        subtitle = if (!open) closedSubtitle else if (photos != null) "Take photos of the food or its nutrition label, and/or describe it" else null,
        modifier = Modifier.testTag("ai_help_card"),
        trailing = { if (!open) TextButton(onClick = { open = true }, modifier = Modifier.testTag("ai_help_open")) { Text("Use AI") } },
    ) {
        if (open) {
            if (source != null && photos != null) PhotoPicker(photos, source, tag = "ai", enabled = !loading, primaryTake = true)
            VoiceTextField(
                text, { text = it },
                voiceTag = "ai_help_mic",
                label = { Text("Description or instructions") },
                placeholder = { Text(hint) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().testTag("ai_help_text"),
            )
            when (state) {
                is AiHelpState.Loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("ai_help_loading")) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(if (state.chars > 0) "Thinking… ${state.chars} characters" else "Asking your AI…", modifier = Modifier.weight(1f))
                    TextButton(onClick = onCancel) { Text("Stop") }
                }
                else -> Button(
                    onClick = { onAsk(text) },
                    enabled = (text.isNotBlank() || hasPhotos) && (photos?.preparing ?: 0) == 0,
                    modifier = Modifier.fillMaxWidth().testTag("ai_help_ask"),
                ) {
                    val n = photos?.paths?.size ?: 0
                    Text(if (n > 1) "Fill in from $n photos" else if (n == 1) "Fill in from photo" else askLabel)
                }
            }
            if (state is AiHelpState.Error) Text(state.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("ai_help_error"))
        }
        if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("ai_help_note"))
    }
}

/** An AI ingredient as a meal item: [old] (the ingredient it updates) is kept as it was if nothing changed. */
private fun aiMealItem(e: com.nutrirecorder.app.ai.EstimatedItem, old: MealItemEntity?): MealItemEntity {
    val label = e.grams?.let { "${fmt(it)} g" }.orEmpty()
    if (old == null) return MealItemEntity(mealId = 0, position = 0, name = e.name, amountLabel = label, grams = e.grams, nutrients = e.nutrients)
    val n = e.nutrients
    val o = old.nutrients
    val sameName = old.name.equals(e.name, ignoreCase = true)
    val unchanged = sameName && near(old.grams, e.grams) &&
        near(o.kcal, n.kcal) && near(o.protein, n.protein) && near(o.carbs, n.carbs) && near(o.fat, n.fat) &&
        near(o.fiber, n.fiber) && near(o.sugar, n.sugar) && near(o.sodiumMg, n.sodiumMg)
    if (unchanged) return old
    // The old amount ("1 cup") only still fits the same ingredient at the same known weight.
    val keepLabel = sameName && old.grams != null && near(old.grams, e.grams)
    return old.copy(name = e.name, grams = e.grams, amountLabel = if (keepLabel) old.amountLabel else label, nutrients = n)
}

private fun near(a: Double?, b: Double?): Boolean =
    if (a == null || b == null) a == b else kotlin.math.abs(a - b) <= maxOf(0.5, kotlin.math.abs(a) * 0.01)

private tailrec fun Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}


/**
 * [ActivityResultContracts.TakePicture] that asks the camera app to open on the back camera. There is no
 * standard extra; these are the ones camera apps (Samsung, Google, AOSP and others) are known to read.
 */
class BackCameraTakePicture : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: Context, input: Uri): android.content.Intent = super.createIntent(context, input).apply {
        putExtra("android.intent.extras.CAMERA_FACING", 0) // CameraCharacteristics.LENS_FACING_BACK in the old API
        putExtra("android.intent.extras.LENS_FACING_BACK", 1)
        putExtra("android.intent.extra.USE_FRONT_CAMERA", false)
        putExtra("com.google.assistant.extra.USE_FRONT_CAMERA", false)
    }
}

/** Camera and gallery launchers that hand back images: (uri, the camera's own file to delete or null). */
class PhotoSource internal constructor(private val onCapture: () -> Unit, private val onPick: (Int) -> Unit, private val errorState: androidx.compose.runtime.State<String?>) {
    fun capture() = onCapture()
    /** Opens the gallery for up to [max] photos. */
    fun pick(max: Int = 1) = onPick(max)
    /** Set when no camera app could be opened. */
    val error: String? get() = errorState.value
}

@Composable
fun rememberPhotoSource(onImage: (Uri, File?) -> Unit): PhotoSource {
    val context = LocalContext.current
    // The camera app's output file; saveable so the result still arrives after process death.
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val error = remember { mutableStateOf<String?>(null) }
    val takePicture = rememberLauncherForActivityResult(BackCameraTakePicture()) { ok ->
        val file = pending?.let(::File) ?: return@rememberLauncherForActivityResult
        pending = null
        if (ok && file.exists() && file.length() > 0L) onImage(Uri.fromFile(file), file) else file.delete()
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { error.value = null; onImage(it, null) } }
    // How many the open multi-picker may hand back (the picker's own limit is fixed when it is registered).
    var pickMax by rememberSaveable { mutableStateOf(MAX_AI_PHOTOS) }
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_AI_PHOTOS)) { uris ->
        if (uris.isNotEmpty()) error.value = null
        uris.take(pickMax).forEach { onImage(it, null) }
    }
    return remember(takePicture, pickPhoto, pickPhotos, context) {
        PhotoSource(
            onCapture = {
                error.value = null
                pending?.let { File(it).delete() } // a capture that never reported back
                val file = Photos.newCaptureFile(context)
                pending = file.absolutePath
                try {
                    takePicture.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
                } catch (e: Exception) {
                    pending = null
                    file.delete()
                    error.value = if (e is android.content.ActivityNotFoundException) "No camera app found. Pick a photo from the gallery instead."
                    else "Couldn't open the camera: ${e.message ?: e.javaClass.simpleName}"
                }
            },
            onPick = { max ->
                error.value = null
                try {
                    val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    if (max <= 1) pickPhoto.launch(request) else { pickMax = max; pickPhotos.launch(request) }
                } catch (e: android.content.ActivityNotFoundException) {
                    error.value = "No photo picker found on this device."
                }
            },
            errorState = error,
        )
    }
}

/** Photos attached to an AI request, as the editor cards show them. */
class PhotoAttachments(
    val paths: List<String> = emptyList(),
    /** Photos still being prepared; the request waits for them. */
    val preparing: Int = 0,
    val onAdd: (Uri, File?) -> Unit = { _, _ -> },
    val onRemove: (String) -> Unit = {},
) {
    val room: Int get() = (MAX_AI_PHOTOS - paths.size - preparing).coerceAtLeast(0)
    val ready: Boolean get() = paths.isNotEmpty() && preparing == 0
}

@Composable
fun FoodsViewModel.AiPhotoSet.attachments(): PhotoAttachments {
    val paths by paths.collectAsStateWithLifecycle()
    val preparing by preparing.collectAsStateWithLifecycle()
    return PhotoAttachments(paths, preparing, ::add, ::remove)
}

/**
 * Thumbnails of the attached photos (each removable) and the camera / gallery buttons, while there is room.
 * Tags start with [tag]: `${tag}_photos`, `${tag}_photo_<i>`, `${tag}_photo_remove_<i>`, `${tag}_take`, `${tag}_pick`.
 */
@Composable
internal fun PhotoPicker(photos: PhotoAttachments, source: PhotoSource, tag: String, enabled: Boolean, primaryTake: Boolean = false) {
    if (photos.paths.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("${tag}_photos"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            photos.paths.forEachIndexed { i, path ->
                Box(Modifier.size(88.dp)) {
                    AttachedPhotoThumb(path, Modifier.matchParentSize().testTag("${tag}_photo_$i"))
                    if (enabled) FilledTonalIconButton(
                        onClick = { photos.onRemove(path) },
                        modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(28.dp).testTag("${tag}_photo_remove_$i"),
                    ) { Icon(Icons.Filled.Close, "Remove photo ${i + 1}", Modifier.size(16.dp)) }
                }
            }
        }
    }
    if (enabled) {
        if (photos.room > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val takeLabel = if (photos.paths.isEmpty() && photos.preparing == 0) "Take photo" else "Add photo"
            if (primaryTake && photos.paths.isEmpty()) Button(onClick = source::capture, modifier = Modifier.weight(1f).testTag("${tag}_take")) { Text(takeLabel) }
            else OutlinedButton(onClick = source::capture, modifier = Modifier.weight(1f).testTag("${tag}_take")) { Text(takeLabel) }
            OutlinedButton(onClick = { source.pick(photos.room) }, modifier = Modifier.weight(1f).testTag("${tag}_pick")) { Text("From gallery") }
        } else Text("Up to $MAX_AI_PHOTOS photos. Remove one to add another.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("${tag}_photos_full"))
    }
    if (photos.preparing > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("${tag}_photo_loading")) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(if (photos.preparing > 1) "Preparing ${photos.preparing} photos…" else "Preparing the photo…", style = MaterialTheme.typography.bodySmall)
    }
    source.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

/** A thumbnail copy of photo file [path], or null if it can't be read. */
private suspend fun thumbnailOf(context: Context, path: String): String? = try {
    Photos.thumbnail(context, Uri.fromFile(File(path)))
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/**
 * The picture of a food or meal, shown next to it in lists and in the diary: take, pick or remove it.
 * [onChange] gets the new thumbnail's path (in [Photos.thumbDir]) or null. Tags start with [tag]: `${tag}_thumb`, …
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ThumbnailRow(
    path: String?,
    onChange: (String?) -> Unit,
    tag: String,
    /** Draws a picture with AI and returns its thumbnail's path; null hides the button. */
    draw: (suspend () -> String)? = null,
    /** False while there's nothing to draw yet (no name). */
    drawEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var drawing by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val source = rememberPhotoSource { uri, captured ->
        busy = true
        error = null
        scope.launch {
            try {
                onChange(Photos.thumbnail(context, uri))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Couldn't read the photo"
            } finally {
                captured?.delete()
                busy = false
            }
        }
    }
    Row(Modifier.fillMaxWidth().testTag("${tag}_thumb_row"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                // A picture opens large; with none yet, a tap takes one.
                .clickable(enabled = !busy, onClickLabel = if (path != null) "Show picture larger" else "Take a picture") {
                    if (path != null) viewing = true else source.capture()
                }
                .testTag("${tag}_thumb_box"),
            contentAlignment = Alignment.Center,
        ) {
            when {
                busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                path != null -> PhotoThumb(path, Modifier.matchParentSize().testTag("${tag}_thumb"))
                else -> Icon(Icons.Filled.Add, "Add a picture", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(if (drawing) "Drawing a picture…" else "Picture", style = MaterialTheme.typography.labelLarge)
            androidx.compose.foundation.layout.FlowRow {
                TextButton(onClick = source::capture, enabled = !busy, modifier = Modifier.testTag("${tag}_thumb_take")) { Text(if (path == null) "Camera" else "Retake") }
                TextButton(onClick = { source.pick(1) }, enabled = !busy, modifier = Modifier.testTag("${tag}_thumb_pick")) { Text("Gallery") }
                if (draw != null) TextButton(
                    onClick = {
                        busy = true
                        drawing = true
                        error = null
                        scope.launch {
                            try {
                                onChange(draw())
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message ?: "Couldn't draw a picture"
                            } finally {
                                busy = false
                                drawing = false
                            }
                        }
                    },
                    enabled = !busy && drawEnabled,
                    modifier = Modifier.testTag("${tag}_thumb_ai"),
                ) { Text("AI picture") }
                if (path != null) TextButton(onClick = { onChange(null) }, enabled = !busy, modifier = Modifier.testTag("${tag}_thumb_remove")) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            }
            (error ?: source.error)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("${tag}_thumb_error"))
            }
        }
    }
    if (viewing && path != null) PhotoViewer(path) { viewing = false }
}

/** A small square crop of a photo in the cache. */
@Composable
private fun AttachedPhotoThumb(path: String, modifier: Modifier = Modifier) {
    CroppedPhoto(path, "Attached photo", modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
}

/** The editor's empty frame (top bar on the app background), shown for the moment its data loads. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorPlaceholder(title: String, onClose: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad -> Box(Modifier.padding(pad).fillMaxSize()) }
}
