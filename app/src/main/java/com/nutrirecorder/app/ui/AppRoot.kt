package com.nutrirecorder.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nutrirecorder.app.data.MealSlot
import kotlinx.coroutines.flow.collectLatest
import java.time.LocalDate
import java.time.LocalTime

private enum class Tab(val label: String, val icon: ImageVector) {
    TODAY("Today", Icons.Filled.Home),
    FOODS("Foods", Icons.Filled.Search),
    TRENDS("Trends", Icons.Filled.DateRange),
    PROFILE("Profile", Icons.Filled.Person),
    SETTINGS("Settings", Icons.Filled.Settings),
}

/** Full-screen flows shown over the tabs. Saveable, so a camera round-trip survives process death. */
sealed class Overlay {
    data class AddFood(val day: LocalDate, val slot: MealSlot, val mode: AddMode) : Overlay()
    data class Photo(val day: LocalDate, val slot: MealSlot) : Overlay()
    /** [logDay]/[logSlot]: opened from "Add", so the saved food is logged there; [label]: start with the label camera. */
    data class FoodEditor(
        val foodId: Long?,
        val barcode: String?,
        val logDay: LocalDate? = null,
        val logSlot: MealSlot? = null,
        val label: Boolean = false,
    ) : Overlay()
    data class MealEditor(val mealId: Long?) : Overlay()

    fun encode(): String = when (this) {
        is AddFood -> "add|$day|${slot.name}|${mode.name}"
        is Photo -> "photo|$day|${slot.name}"
        // Barcode last: a CODE_128 value may contain '|'.
        is FoodEditor -> "food|${foodId ?: ""}|${logDay ?: ""}|${logSlot?.name ?: ""}|$label|${barcode ?: ""}"
        is MealEditor -> "meal|${mealId ?: ""}"
    }

    companion object {
        fun decode(s: String?): Overlay? = runCatching {
            val p = s?.split('|') ?: return null
            when (p[0]) {
                "add" -> AddFood(LocalDate.parse(p[1]), MealSlot.valueOf(p[2]), AddMode.valueOf(p[3]))
                "photo" -> Photo(LocalDate.parse(p[1]), MealSlot.valueOf(p[2]))
                "food" -> s.split('|', limit = 6).let { f ->
                    FoodEditor(
                        foodId = f[1].toLongOrNull(),
                        barcode = f[5].ifBlank { null },
                        logDay = f[2].ifBlank { null }?.let(LocalDate::parse),
                        logSlot = f[3].ifBlank { null }?.let(MealSlot::valueOf),
                        label = f[4] == "true",
                    )
                }
                "meal" -> MealEditor(p[1].toLongOrNull())
                else -> null
            }
        }.getOrNull()

        val Saver = Saver<Overlay?, String>(save = { it?.encode() ?: "" }, restore = { decode(it) })
    }
}

@Composable
fun AppRoot(
    diaryVm: DiaryViewModel = viewModel(),
    foodsVm: FoodsViewModel = viewModel(),
    photoVm: PhotoViewModel = viewModel(),
    profileVm: ProfileViewModel = viewModel(),
    settingsVm: SettingsViewModel = viewModel(),
    updateVm: com.nutrirecorder.app.update.UpdateViewModel = viewModel(),
    widgetAction: com.nutrirecorder.app.widget.WidgetAction? = null,
    onWidgetActionHandled: () -> Unit = {},
) {
    LaunchedEffect(Unit) { updateVm.checkOnLaunch() }
    com.nutrirecorder.app.update.UpdateDialog(updateVm)
    var tab by rememberSaveable { mutableIntStateOf(Tab.TODAY.ordinal) }
    var overlay by rememberSaveable(stateSaver = Overlay.Saver) { mutableStateOf<Overlay?>(null) }
    // Kept here so returning from an editor shows the same Foods section.
    var foodsSection by rememberSaveable { mutableIntStateOf(0) }
    val day by diaryVm.day.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val selection by diaryVm.selection.collectAsStateWithLifecycle()
    // collectLatest: a new message replaces the one showing, so an Undo always belongs to the latest action.
    LaunchedEffect(Unit) {
        diaryVm.messages.collectLatest { m ->
            val result = snackbar.showSnackbar(
                m.text,
                actionLabel = if (m.undo != null) "Undo" else null,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) m.undo?.invoke()
        }
    }

    var addSheet by rememberSaveable { mutableStateOf(false) }
    var quickSlot by rememberSaveable { mutableStateOf<MealSlot?>(null) }

    // A tap on a home-screen widget: always about today, logged to the meal for the time of day.
    LaunchedEffect(widgetAction) {
        val action = widgetAction ?: return@LaunchedEffect
        onWidgetActionHandled()
        val today = LocalDate.now()
        val slot = MealSlot.forTime(LocalTime.now())
        diaryVm.clearSelection()
        diaryVm.setDay(today)
        tab = Tab.TODAY.ordinal
        addSheet = action == com.nutrirecorder.app.widget.WidgetAction.ADD
        quickSlot = if (action == com.nutrirecorder.app.widget.WidgetAction.QUICK) slot else null
        overlay = when (action) {
            com.nutrirecorder.app.widget.WidgetAction.PHOTO -> { photoVm.refreshProvider(); Overlay.Photo(today, slot) }
            com.nutrirecorder.app.widget.WidgetAction.BARCODE -> Overlay.AddFood(today, slot, AddMode.BARCODE)
            com.nutrirecorder.app.widget.WidgetAction.SEARCH -> Overlay.AddFood(today, slot, AddMode.SEARCH)
            else -> null
        }
    }

    when (val o = overlay) {
        is Overlay.AddFood -> {
            BackHandler { overlay = null }
            AddFoodScreen(
                foodsVm, o.day, o.slot, o.mode,
                onClose = { overlay = null },
                onCreateFood = { barcode, label -> overlay = Overlay.FoodEditor(null, barcode, o.day, o.slot, label) },
            )
            return
        }
        is Overlay.Photo -> {
            PhotoScreen(photoVm, o.day, o.slot, onClose = { overlay = null }, onOpenAiSettings = { overlay = null; tab = Tab.SETTINGS.ordinal })
            return
        }
        is Overlay.FoodEditor -> {
            BackHandler { overlay = null }
            FoodEditorScreen(
                foodsVm, o.foodId, o.barcode,
                onClose = { overlay = null },
                logTo = if (o.logDay != null && o.logSlot != null) o.logDay to o.logSlot else null,
                scanLabel = o.label,
            )
            return
        }
        is Overlay.MealEditor -> {
            BackHandler { overlay = null }
            MealEditorScreen(foodsVm, o.mealId, onClose = { overlay = null })
            return
        }
        null -> Unit
    }

    fun openAdd(slot: MealSlot, mode: AddMode) {
        overlay = when (mode) {
            AddMode.PHOTO -> { photoVm.refreshProvider(); Overlay.Photo(day, slot) }
            AddMode.LABEL -> Overlay.FoodEditor(null, null, day, slot, label = true)
            else -> Overlay.AddFood(day, slot, mode)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (tab == Tab.TODAY.ordinal && selection.isEmpty()) {
                FloatingActionButton(onClick = { addSheet = true }, modifier = Modifier.testTag("fab_add")) { Icon(Icons.Filled.Add, "Add food") }
            }
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t.ordinal,
                        onClick = {
                            if (t != Tab.TODAY) diaryVm.clearSelection()
                            tab = t.ordinal
                            if (t == Tab.PROFILE) profileVm.refreshSources()
                            if (t == Tab.SETTINGS) settingsVm.refreshHc()
                        },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label) },
                        modifier = Modifier.testTag("tab_${t.name}"),
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            when (Tab.entries[tab]) {
                Tab.TODAY -> TodayScreen(diaryVm, onAdd = ::openAdd)
                Tab.FOODS -> FoodsTab(
                    foodsVm,
                    tab = foodsSection,
                    onTab = { foodsSection = it },
                    onEditFood = { overlay = Overlay.FoodEditor(it, null) },
                    onEditMeal = { overlay = Overlay.MealEditor(it) },
                    onCreateFoodForBarcode = { code, label -> overlay = Overlay.FoodEditor(null, code, label = label) },
                )
                Tab.TRENDS -> TrendsScreen(diaryVm, onOpenDay = { diaryVm.setDay(it); tab = Tab.TODAY.ordinal })
                Tab.PROFILE -> ProfileScreen(profileVm)
                Tab.SETTINGS -> SettingsScreen(settingsVm, onSettingsRestored = profileVm::reload)
            }
        }
    }
    if (addSheet) {
        val slot = if (day == LocalDate.now()) MealSlot.forTime(LocalTime.now()) else MealSlot.SNACK
        AddSheet(onDismiss = { addSheet = false }) { mode ->
            addSheet = false
            if (mode == AddMode.QUICK) {
                quickSlot = slot
            } else openAdd(slot, mode)
        }
    }
    quickSlot?.let { s ->
        QuickAddDialog(s, onDismiss = { quickSlot = null }) { name, n, chosen -> diaryVm.quickAdd(name, n, chosen); quickSlot = null }
    }
}
