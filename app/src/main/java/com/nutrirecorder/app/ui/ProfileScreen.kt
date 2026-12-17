package com.nutrirecorder.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.data.fmtKcal
import com.nutrirecorder.app.data.targetFor
import com.nutrirecorder.app.profile.ActivityLevel
import com.nutrirecorder.app.profile.CalculatedTargets
import com.nutrirecorder.app.profile.Goal
import com.nutrirecorder.app.profile.Profile
import com.nutrirecorder.app.profile.Sex
import com.nutrirecorder.app.profile.TargetCalculator
import com.nutrirecorder.app.profile.TrainingType
import com.nutrirecorder.app.ui.theme.CarbsColor
import com.nutrirecorder.app.ui.theme.FatColor
import com.nutrirecorder.app.ui.theme.FiberColor
import com.nutrirecorder.app.ui.theme.KcalColor
import com.nutrirecorder.app.ui.theme.ProteinColor
import java.time.LocalDate
import kotlin.math.roundToInt

@Composable
fun ProfileScreen(vm: ProfileViewModel) {
    val context = LocalContext.current
    val app = context.applicationContext as NutriApp
    // Registered at the top of the screen (not inside a lazy item) so results survive scrolling and process death.
    val hcPermissions = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { vm.refreshSources() }
    val profile by vm.profile.collectAsStateWithLifecycle()
    val calculated by vm.calculated.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val summary by vm.summary.collectAsStateWithLifecycle()
    val loadingSummary by vm.loadingSummary.collectAsStateWithLifecycle()
    val ai by vm.ai.collectAsStateWithLifecycle()
    val weekdayAi by vm.weekdayAi.collectAsStateWithLifecycle()
    val weekly by vm.weekly.collectAsStateWithLifecycle()
    var editWeekdays by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    var editTargets by remember { mutableStateOf(false) }
    var showCalc by remember { mutableStateOf(false) }
    var askAi by remember { mutableStateOf(false) }
    val current = targets.targetFor(LocalDate.now().toEpochDay())

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                TargetsCard(
                    target = current,
                    onEdit = { editTargets = true },
                    onCalculator = { showCalc = true },
                    onAskAi = { askAi = true },
                    weekdayPlan = current?.weekdayPlan ?: com.nutrirecorder.app.data.WeekdayPlan(),
                    onWeekdays = { editWeekdays = true },
                    weekly = weekly,
                    onWeekly = vm::setWeekly,
                )
            }
            item { ProfileCard(profile, vm::update, onImport = vm::importBody, samsungInstalled = sources.samsungInstalled) }
            item {
                SourcesCard(
                    vm, sources, summary, loadingSummary,
                    onAllowHealthConnect = { hcPermissions.launch(app.healthConnect.permissionsToRequest()) },
                )
            }
        }
    }

    if (editTargets) {
        ManualTargetsDialog(current, onDismiss = { editTargets = false }) { k, p, c, f, fib -> vm.setManual(k, p, c, f, fib); editTargets = false }
    }
    if (editWeekdays && current != null) {
        WeekdayPlanDialog(
            base = current,
            initial = current.weekdayPlan,
            ai = weekdayAi,
            onAskAi = vm::askWeekdayAi,
            onSave = { vm.saveWeekdayPlan(it); editWeekdays = false },
            onDismiss = { vm.dismissWeekdayAi(); editWeekdays = false },
        )
    }
    if (showCalc) {
        CalculatorDialog(calculated, onDismiss = { showCalc = false }) { vm.applyCalculated(); showCalc = false }
    }
    if (askAi || ai !is AiTargetsUi.Idle) {
        AiTargetsDialog(
            state = ai,
            onAsk = vm::askAi,
            onApply = { askAi = false; vm.applyAi(it) },
            onDismiss = { askAi = false; vm.dismissAi() },
        )
    }
}

/** Current targets with the ways to change them. Stateless for tests. */
@Composable
fun TargetsCard(
    target: TargetEntity?,
    onEdit: () -> Unit,
    onCalculator: () -> Unit,
    onAskAi: () -> Unit,
    weekdayPlan: com.nutrirecorder.app.data.WeekdayPlan = com.nutrirecorder.app.data.WeekdayPlan(),
    onWeekdays: (() -> Unit)? = null,
    weekly: com.nutrirecorder.app.data.WeeklySettings? = null,
    onWeekly: (com.nutrirecorder.app.data.WeeklySettings) -> Unit = {},
) {
    var showNote by remember { mutableStateOf(false) }
    SectionCard(
        title = "Daily targets",
        subtitle = target?.let { "${it.source.label} · from ${LocalDate.ofEpochDay(it.effectiveFromDay)}" } ?: "Not set yet",
        modifier = Modifier.testTag("targets_card"),
    ) {
        if (target != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TargetValue("kcal", target.kcal, KcalColor, "target_kcal")
                TargetValue("protein", target.protein, ProteinColor, "target_protein", "g")
                TargetValue("carbs", target.carbs, CarbsColor, "target_carbs", "g")
                TargetValue("fat", target.fat, FatColor, "target_fat", "g")
                target.fiber?.let { TargetValue("fibre", it, FiberColor, "target_fiber", "g") }
            }
            TargetCalculator.mismatch(target.kcal, target.protein, target.carbs, target.fat)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
            if (target.note.isNotBlank()) {
                TextButton(onClick = { showNote = !showNote }) { Text(if (showNote) "Hide explanation" else "Why these targets?") }
                if (showNote) MarkdownText(target.note)
            }
            if (onWeekdays != null) {
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Weekday plan", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (weekdayPlan.isEmpty) "Every day the same. Add more for a long-run day, less for rest days." else weekdayPlan.summary(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("weekday_summary"),
                        )
                    }
                    TextButton(onClick = onWeekdays, modifier = Modifier.testTag("weekday_edit")) { Text(if (weekdayPlan.isEmpty) "Set up" else "Edit") }
                }
            }
            if (weekly != null) {
                HorizontalDivider()
                WeeklyBudgetSettings(weekly, onWeekly)
            }
        } else {
            Text("Set targets yourself, use the calculator, or let your AI suggest them from your profile and training.", style = MaterialTheme.typography.bodyMedium)
        }
        FlowRowButtons(onEdit, onCalculator, onAskAi)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowButtons(onEdit: () -> Unit, onCalculator: () -> Unit, onAskAi: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onEdit, modifier = Modifier.testTag("targets_manual")) { Text("Set myself") }
        OutlinedButton(onClick = onCalculator, modifier = Modifier.testTag("targets_calc")) { Text("Calculator") }
        Button(onClick = onAskAi, modifier = Modifier.testTag("targets_ai")) { Text("Ask AI") }
    }
}

@Composable
private fun TargetValue(label: String, v: Double, color: androidx.compose.ui.graphics.Color, tag: String, unit: String = "") {
    Column {
        Text("${v.roundToInt()}$unit", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = color, modifier = Modifier.testTag(tag))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCard(p: Profile, onChange: (Profile) -> Unit, onImport: (fromSamsung: Boolean) -> Unit, samsungInstalled: Boolean) {
    var birthYear by rememberSaveable { mutableStateOf(p.birthYear?.toString().orEmpty()) }
    var height by rememberSaveable { mutableStateOf(p.heightCm.toField()) }
    var weight by rememberSaveable { mutableStateOf(p.weightKg.toField()) }
    var bodyFat by rememberSaveable { mutableStateOf(p.bodyFatPct.toField()) }
    var rate by rememberSaveable { mutableStateOf(p.rateKgPerWeek.toField()) }
    var notes by rememberSaveable { mutableStateOf(p.notes) }
    // Imported values replace what's in the fields.
    LaunchedEffect(p.heightCm, p.weightKg, p.bodyFatPct) {
        if (height.toAmount() != p.heightCm) height = p.heightCm.toField()
        if (weight.toAmount() != p.weightKg) weight = p.weightKg.toField()
        if (bodyFat.toAmount() != p.bodyFatPct) bodyFat = p.bodyFatPct.toField()
    }

    SectionCard("Profile", subtitle = "Used by the calculator and the AI") {
        Text("Sex", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Sex.entries.forEach { s -> FilterChip(selected = p.sex == s, onClick = { onChange(p.copy(sex = s)) }, label = { Text(s.label) }, modifier = Modifier.testTag("sex_${s.name}")) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Birth year", birthYear, { birthYear = it.filter(Char::isDigit).take(4); onChange(p.copy(birthYear = birthYear.toIntOrNull()?.takeIf { y -> y in 1900..2100 })) }, Modifier.weight(1f), testTag = "birth_year")
            NumberField("Height", height, { height = it; onChange(p.copy(heightCm = it.toAmount())) }, Modifier.weight(1f), "cm", testTag = "height")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Weight", weight, { weight = it; onChange(p.copy(weightKg = it.toAmount())) }, Modifier.weight(1f), "kg", testTag = "weight")
            NumberField("Body fat", bodyFat, { bodyFat = it; onChange(p.copy(bodyFatPct = it.toAmount())) }, Modifier.weight(1f), "%", testTag = "body_fat")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onImport(false) }) { Text("From Health Connect") }
            if (samsungInstalled) TextButton(onClick = { onImport(true) }) { Text("From Samsung Health") }
        }
        Picker(
            label = "Daily activity (outside training)",
            selected = p.activity,
            options = ActivityLevel.entries,
            display = { "${it.label} – ${it.description}" },
            onSelect = { onChange(p.copy(activity = it)) },
        )
        Text("Training", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TrainingType.entries.forEach { t ->
                FilterChip(
                    selected = t in p.training,
                    onClick = { onChange(p.copy(training = if (t in p.training) p.training - t else p.training + t)) },
                    label = { Text(t.label) },
                    modifier = Modifier.testTag("training_${t.name}"),
                )
            }
        }
        Text("Goal", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Goal.entries.forEach { g -> FilterChip(selected = p.goal == g, onClick = { onChange(p.copy(goal = g)) }, label = { Text(g.label) }, modifier = Modifier.testTag("goal_${g.name}")) }
        }
        if (p.goal != Goal.MAINTAIN) {
            NumberField("Rate", rate, { rate = it; it.toAmount()?.let { r -> onChange(p.copy(rateKgPerWeek = r.coerceIn(0.0, 1.5))) } }, Modifier.fillMaxWidth(), "kg / week", testTag = "rate")
        }
        VoiceTextField(notes, { notes = it; onChange(p.copy(notes = it)) }, voiceTag = "profile_notes_mic", label = { Text("Notes for the AI (diet, schedule, injuries…)") }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun SourcesCard(
    vm: ProfileViewModel,
    s: SourcesUi,
    summary: com.nutrirecorder.app.training.TrainingSummary?,
    loading: Boolean,
    onAllowHealthConnect: () -> Unit,
) {
    val context = LocalContext.current

    SectionCard("Training sources", subtitle = "Recent workouts help the AI set targets. The same workout from two sources is counted once.") {
        SourceRow(
            "Health Connect", s.useHealthConnect, { vm.setSource(Source.HEALTH_CONNECT, it) },
            status = when {
                !s.hcAvailable -> "Not available on this phone"
                !s.hcCanReadExercise -> "Access not granted"
                else -> "Connected"
            },
            action = if (s.hcAvailable && !s.hcCanReadExercise) "Allow" to onAllowHealthConnect else null,
        )
        SourceRow(
            "Samsung Health", s.useSamsung, { vm.setSource(Source.SAMSUNG, it) },
            status = if (s.samsungInstalled) "Needs Samsung Health developer mode (data read)" else "Not installed",
            action = if (s.samsungInstalled) "Connect" to { (context as? Activity)?.let(vm::requestSamsung) ?: Unit } else null,
        )
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Last 4 weeks", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::loadSummary, enabled = !loading, modifier = Modifier.testTag("load_training")) { Text(if (summary == null) "Load" else "Refresh") }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        summary?.let { sum ->
            sum.sources.forEach { r ->
                Text("${r.name}: ${r.sessions} workout(s)" + (r.message?.let { " – $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(sum.toText(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("training_summary"))
        }
    }
}

@Composable
private fun SourceRow(name: String, on: Boolean, onToggle: (Boolean) -> Unit, status: String, action: Pair<String, () -> Unit>?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (on && action != null) TextButton(onClick = action.second) { Text(action.first) }
        Switch(checked = on, onCheckedChange = onToggle, modifier = Modifier.testTag("source_$name"))
    }
}

@Composable
private fun ManualTargetsDialog(current: TargetEntity?, onDismiss: () -> Unit, onSave: (Double, Double, Double, Double, Double?) -> Unit) {
    var kcal by remember { mutableStateOf(current?.kcal.toField()) }
    var p by remember { mutableStateOf(current?.protein.toField()) }
    var c by remember { mutableStateOf(current?.carbs.toField()) }
    var f by remember { mutableStateOf(current?.fat.toField()) }
    var fiber by remember { mutableStateOf(current?.fiber.toField()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set targets") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Calories", kcal, { kcal = it }, Modifier.fillMaxWidth(), "kcal", testTag = "manual_kcal")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField("Protein", p, { p = it }, Modifier.weight(1f), "g", testTag = "manual_protein")
                    NumberField("Carbs", c, { c = it }, Modifier.weight(1f), "g", testTag = "manual_carbs")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField("Fat", f, { f = it }, Modifier.weight(1f), "g", testTag = "manual_fat")
                    NumberField("Fibre", fiber, { fiber = it }, Modifier.weight(1f), "g")
                }
                TargetCalculator.mismatch(kcal.toAmount() ?: 0.0, p.toAmount() ?: 0.0, c.toAmount() ?: 0.0, f.toAmount() ?: 0.0)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                }
                Text("New targets apply from today; past days keep the targets they had.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(
                enabled = (kcal.toAmount() ?: 0.0) > 0,
                onClick = { onSave(kcal.toAmount() ?: 0.0, p.toAmount() ?: 0.0, c.toAmount() ?: 0.0, f.toAmount() ?: 0.0, fiber.toAmount()) },
                modifier = Modifier.testTag("manual_save"),
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun CalculatorDialog(c: CalculatedTargets?, onDismiss: () -> Unit, onApply: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Calculator") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (c == null) {
                    Text("Fill in sex, birth year, height and weight in your profile first.")
                } else {
                    Text("BMR ${c.bmr.roundToInt()} kcal · maintenance ${c.tdee.roundToInt()} kcal")
                    Text("${fmtKcal(c.kcal)} kcal", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("calc_kcal"))
                    Text("Protein ${c.protein.roundToInt()} g · Carbs ${c.carbs.roundToInt()} g · Fat ${c.fat.roundToInt()} g · Fibre ${c.fiber.roundToInt()} g")
                    c.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        },
        confirmButton = { if (c != null) TextButton(onClick = onApply, modifier = Modifier.testTag("calc_apply")) { Text("Use these") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
fun AiTargetsDialog(state: AiTargetsUi, onAsk: (String) -> Unit, onApply: (com.nutrirecorder.app.ai.TargetSuggestion) -> Unit, onDismiss: () -> Unit) {
    var request by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AI targets") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state) {
                    AiTargetsUi.Idle, is AiTargetsUi.Error -> {
                        Text("Your profile, the last 4 weeks of training from your connected sources and the calculator estimate are sent to your AI provider.", style = MaterialTheme.typography.bodySmall)
                        VoiceTextField(request, { request = it }, voiceTag = "ai_request_mic", label = { Text("Anything specific? (optional)") }, placeholder = { Text("e.g. cut 4 kg before June, keep strength") }, modifier = Modifier.fillMaxWidth().testTag("ai_request"))
                        if (state is AiTargetsUi.Error) Text(state.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("ai_error"))
                    }
                    is AiTargetsUi.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(if (state.chars == 0) "Thinking…" else "Writing… (${state.chars} characters)", style = MaterialTheme.typography.bodySmall)
                    }
                    is AiTargetsUi.Result -> {
                        val s = state.suggestion
                        Text(state.provider, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${fmtKcal(s.kcal)} kcal", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("ai_kcal"))
                        Text("Protein ${s.protein.roundToInt()} g · Carbs ${s.carbs.roundToInt()} g · Fat ${s.fat.roundToInt()} g" + (s.fiber?.let { " · Fibre ${it.roundToInt()} g" } ?: ""))
                        HorizontalDivider()
                        MarkdownText(s.rationale)
                    }
                }
            }
        },
        confirmButton = {
            when (state) {
                is AiTargetsUi.Result -> TextButton(onClick = { onApply(state.suggestion) }, modifier = Modifier.testTag("ai_apply")) { Text("Use these") }
                is AiTargetsUi.Loading -> Unit
                else -> TextButton(onClick = { onAsk(request) }, modifier = Modifier.testTag("ai_ask")) { Text("Ask") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("ai_close")) { Text(if (state is AiTargetsUi.Loading) "Cancel" else "Close") } },
    )
}

/**
 * Per-weekday differences from the base targets, set by hand (tap a day) or suggested by the AI.
 * Nothing is saved until "Save".
 */
@Composable
fun WeekdayPlanDialog(
    base: TargetEntity,
    initial: com.nutrirecorder.app.data.WeekdayPlan,
    ai: AiWeekdayUi,
    onAskAi: (String) -> Unit,
    onSave: (com.nutrirecorder.app.data.WeekdayPlan) -> Unit,
    onDismiss: () -> Unit,
) {
    var plan by remember { mutableStateOf(initial) }
    var editing by remember { mutableStateOf<java.time.DayOfWeek?>(null) }
    var request by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Weekday plan") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Base: ${base.kcal.roundToInt()} kcal · P ${base.protein.roundToInt()} · C ${base.carbs.roundToInt()} · F ${base.fat.roundToInt()} g. Tap a day to change it.",
                    style = MaterialTheme.typography.bodySmall,
                )
                java.time.DayOfWeek.entries.forEach { d ->
                    val a = plan[d]
                    Row(
                        Modifier.fillMaxWidth().clickable { editing = d }.padding(vertical = 6.dp).testTag("weekday_${d.name}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(d.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()), modifier = Modifier.width(96.dp), fontWeight = if (a.isZero) FontWeight.Normal else FontWeight.SemiBold)
                        Text(if (a.isZero) "same" else a.summary(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${(base.kcal + a.kcal).roundToInt()} kcal", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                val weekly = java.time.DayOfWeek.entries.sumOf { plan[it].kcal }
                if (weekly != 0.0) Text("Week: ${com.nutrirecorder.app.data.DayAdjust.signed(weekly)} kcal compared with the same every day", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("weekday_week_total"))
                HorizontalDivider()
                Text("Ask AI", style = MaterialTheme.typography.titleSmall)
                when (ai) {
                    is AiWeekdayUi.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(if (ai.chars == 0) "Thinking…" else "Writing… (${ai.chars} characters)", style = MaterialTheme.typography.bodySmall)
                    }
                    is AiWeekdayUi.Result -> {
                        Text(ai.provider, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(ai.suggestion.plan.summary().ifBlank { "No changes suggested." }, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("weekday_ai_plan"))
                        MarkdownText(ai.suggestion.rationale)
                        OutlinedButton(onClick = { plan = ai.suggestion.plan }, modifier = Modifier.testTag("weekday_ai_use")) { Text("Use this plan") }
                    }
                    else -> {
                        VoiceTextField(
                            request, { request = it },
                            voiceTag = "weekday_ai_mic",
                            placeholder = { Text("e.g. Sunday is my long run day, Monday rest") },
                            modifier = Modifier.fillMaxWidth().testTag("weekday_ai_request"),
                        )
                        if (ai is AiWeekdayUi.Error) Text(ai.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { onAskAi(request) }, modifier = Modifier.testTag("weekday_ai_ask")) { Text("Suggest a plan") }
                        Text("Your profile, targets and last 4 weeks of training are sent to your AI provider.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(plan) }, modifier = Modifier.testTag("weekday_save")) { Text("Save") } },
        dismissButton = {
            Row {
                if (!plan.isEmpty) TextButton(onClick = { plan = com.nutrirecorder.app.data.WeekdayPlan() }) { Text("Clear") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
    editing?.let { d ->
        DayAdjustDialog(d, base, plan[d], onDismiss = { editing = null }) { plan = plan.with(d, it); editing = null }
    }
}

/** Differences for one weekday; shows the resulting values while typing. */
@Composable
private fun DayAdjustDialog(
    day: java.time.DayOfWeek,
    base: TargetEntity,
    initial: com.nutrirecorder.app.data.DayAdjust,
    onDismiss: () -> Unit,
    onSave: (com.nutrirecorder.app.data.DayAdjust) -> Unit,
) {
    fun f(v: Double) = if (v == 0.0) "" else v.roundToInt().toString()
    var kcal by remember { mutableStateOf(f(initial.kcal)) }
    var p by remember { mutableStateOf(f(initial.protein)) }
    var c by remember { mutableStateOf(f(initial.carbs)) }
    var fat by remember { mutableStateOf(f(initial.fat)) }
    // Signed numbers: "-200" takes 200 off.
    fun String.signed(): Double = trim().replace(',', '.').replace('−', '-').toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
    val adj = com.nutrirecorder.app.data.DayAdjust(kcal.signed(), p.signed(), c.signed(), fat.signed(), initial.fiber)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(day.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Amounts to add to the base (negative to take off).", style = MaterialTheme.typography.bodySmall)
                @Composable
                fun field(label: String, v: String, set: (String) -> Unit, unit: String, baseV: Double, d: Double, tag: String) =
                    OutlinedTextField(
                        v, { t -> set(t.filter { it.isDigit() || it == '-' || it == '.' || it == ',' || it == '−' }) },
                        label = { Text("$label ($unit)") },
                        supportingText = { Text("= ${(baseV + d).coerceAtLeast(0.0).roundToInt()} $unit") },
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Text),
                        modifier = Modifier.fillMaxWidth().testTag(tag),
                    )
                field("Calories", kcal, { kcal = it }, "kcal", base.kcal, adj.kcal, "adj_kcal")
                field("Protein", p, { p = it }, "g", base.protein, adj.protein, "adj_protein")
                field("Carbs", c, { c = it }, "g", base.carbs, adj.carbs, "adj_carbs")
                field("Fat", fat, { fat = it }, "g", base.fat, adj.fat, "adj_fat")
                val macroDelta = adj.protein * 4 + adj.carbs * 4 + adj.fat * 9
                if (kcal.isBlank() && macroDelta != 0.0) {
                    TextButton(onClick = { kcal = macroDelta.roundToInt().toString() }) { Text("Use ${com.nutrirecorder.app.data.DayAdjust.signed(macroDelta)} kcal from the macros") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(adj) }, enabled = base.kcal + adj.kcal >= 1000, modifier = Modifier.testTag("adj_save")) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
