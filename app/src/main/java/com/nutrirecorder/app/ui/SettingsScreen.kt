package com.nutrirecorder.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nutrirecorder.app.BuildConfig
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.ai.AiProviderEntity
import com.nutrirecorder.app.ai.AiTask
import com.nutrirecorder.app.ai.GeneralPrompt
import com.nutrirecorder.app.ai.PROVIDER_PRESETS
import com.nutrirecorder.app.ai.Protocol
import com.nutrirecorder.app.ai.Thinking
import com.nutrirecorder.app.ui.theme.ThemeMode
import com.nutrirecorder.app.ui.theme.ThemePreset
import com.nutrirecorder.app.voice.OfflineSpeech
import com.nutrirecorder.app.voice.SpeechModels
import com.nutrirecorder.app.voice.VoiceEngineChoice
import com.nutrirecorder.app.voice.VoiceLanguage
import com.nutrirecorder.app.voice.VoiceSettings

@Composable
fun SettingsScreen(vm: SettingsViewModel, onSettingsRestored: () -> Unit = {}) {
    val providers by vm.providers.collectAsStateWithLifecycle()
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    val theme by vm.theme.collectAsStateWithLifecycle()
    val widgetStyle by vm.widgetStyle.collectAsStateWithLifecycle()
    val hc by vm.hc.collectAsStateWithLifecycle()
    val unsynced by vm.unsynced.collectAsStateWithLifecycle()
    val usdaKey by vm.usdaKey.collectAsStateWithLifecycle()
    val providerModels by vm.providerModels.collectAsStateWithLifecycle()
    val generalPrompt by vm.generalPrompt.collectAsStateWithLifecycle()
    val voice by vm.voice.collectAsStateWithLifecycle()
    val speechModel by vm.speechModel.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext as NutriApp
    var editing by remember { mutableStateOf<ProviderForm?>(null) }
    val hcPermissions = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { vm.refreshHc() }

    LaunchedEffect(Unit) { vm.refreshHc() }

    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    BackHandler(enabled = page != null) { page = null }
    val shown = page
    if (shown == null) {
        SettingsHub(
            summaries = mapOf(
                SettingsPage.PROVIDERS to if (providers.isEmpty()) "None yet" else providers.joinToString { it.name },
                SettingsPage.MODELS to AiTask.entries.count { tasks[it].providerId != null }.let { n -> if (n == 0) "All jobs use the default provider" else "$n of ${AiTask.entries.size} jobs set" },
                SettingsPage.GENERAL_AI to (generalPrompt.lineSequence().firstOrNull { it.isNotBlank() } ?: "None yet"),
                SettingsPage.VOICE to "${if (voice.engine == VoiceEngineChoice.XASR && speechModel is SpeechModels.State.Installed) "X-ASR offline" else "Phone's recognizer, ${voice.language.label}"} · ${if (voice.autoCorrect) "fixes mis-heard food names" else "no fixes"}",
                SettingsPage.HEALTH to when {
                    !hc.available -> "Not available"
                    !hc.canWrite -> "Access not granted"
                    hc.autoSync -> if (unsynced == 0) "Syncing automatically · up to date" else "Syncing automatically · $unsynced waiting"
                    else -> "Manual sync · $unsynced waiting"
                },
                SettingsPage.FOOD_DB to if (usdaKey.isBlank()) "USDA demo key" else "Own USDA key",
                SettingsPage.APPEARANCE to "${theme.mode.label} · ${theme.preset.title}",
                SettingsPage.WIDGETS to widgetStyle.let { "${it.background.label} · ${it.opacity} % opaque · ${it.palette?.title ?: "app colours"}" },
                SettingsPage.ABOUT to "NutriRecorder ${BuildConfig.VERSION_NAME}",
            ),
            onOpen = { page = it },
        )
    } else {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { page = null }, modifier = Modifier.testTag("settings_back")) { Icon(Icons.Filled.ArrowBack, "Back to settings") }
                Text(shown.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("settings_page_title"))
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (shown) {
                    SettingsPage.PROVIDERS -> {
                        item {
                            SectionCard("AI providers", subtitle = "Bring your own model, same providers as Run Analyzer. Keys are encrypted with the Android Keystore.") {
                                if (providers.isEmpty()) EmptyHint("No provider yet. Photo estimates and AI targets need one.")
                                providers.forEach { p ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(p.name, style = MaterialTheme.typography.bodyLarge)
                                            Text("${p.protocol.label} · ${p.model.ifBlank { "default model" }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        TextButton(onClick = { vm.resetEditor(); editing = ProviderForm.from(p) }) { Text("Edit") }
                                    }
                                }
                                Button(onClick = { vm.resetEditor(); editing = ProviderForm() }, modifier = Modifier.testTag("add_provider")) { Text("Add provider") }
                    }
                }
                }
                SettingsPage.MODELS -> {
            item {
                SectionCard("Model per job", subtitle = "Pick a provider and model for each job. Photo estimates need a model that accepts images (e.g. Claude, GPT-4o/5, Gemini).") {
                    AiTask.entries.forEach { task ->
                        val t = tasks[task]
                        Text(task.label, style = MaterialTheme.typography.titleSmall)
                        Text(task.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Picker(
                            label = "Provider",
                            selected = providers.firstOrNull { it.id == t.providerId },
                            options = providers,
                            display = { it.name },
                            onSelect = { vm.setTaskProvider(task, it.id) },
                            placeholder = "Default (first provider)",
                        )
                        val pid = t.providerId
                        if (pid != null) {
                            val listed = providerModels[pid] ?: ProviderModels()
                            val taskProvider = providers.firstOrNull { it.id == pid }
                            // Pictures need an image model: blank means the provider's model only if it is one.
                            val providerModel = if (task == AiTask.PICTURE) {
                                taskProvider?.let { if (com.nutrirecorder.app.ai.ImageGen.looksLikeImageModel(it.model)) it.model else com.nutrirecorder.app.ai.ImageGen.defaultModel(it) }.orEmpty()
                            } else {
                                taskProvider?.model.orEmpty()
                            }
                            OutlinedTextField(
                                value = t.model,
                                onValueChange = { vm.setTask(task, t.copy(model = it)) },
                                label = { Text(if (task == AiTask.PICTURE) "Image model ID (blank = $providerModel)" else "Model ID (blank = provider's model)") },
                                placeholder = { if (providerModel.isNotBlank()) Text(providerModel) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("task_model_${task.name}"),
                            )
                            if (listed.models.isNotEmpty()) {
                                Picker(
                                    label = "",
                                    selected = listed.models.firstOrNull { it == t.model.trim() },
                                    options = listed.models,
                                    display = { it },
                                    onSelect = { vm.setTask(task, t.copy(model = it)) },
                                    placeholder = "Pick from ${listed.models.size} models…",
                                    modifier = Modifier.testTag("task_models_${task.name}"),
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { vm.fetchProviderModels(pid) }, enabled = !listed.loading, modifier = Modifier.testTag("task_fetch_${task.name}")) {
                                    Text(if (listed.models.isEmpty()) "Fetch models" else "Refresh")
                                }
                                if (listed.loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { vm.setTask(task, com.nutrirecorder.app.ai.TaskModel()) }) { Text("Use default") }
                            }
                            listed.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        }
                        HorizontalDivider()
                    }
                }
            }
                }
                SettingsPage.GENERAL_AI -> {
            item { GeneralPromptCard(generalPrompt, vm::setGeneralPrompt) }
                }
                SettingsPage.VOICE -> {
            item { VoiceSettingsCard(vm, voice) }
                }
                SettingsPage.HEALTH -> {
            item {
                SectionCard("Health Connect", subtitle = "Writes each diary entry as a nutrition record; reads workouts, activity and body measurements.") {
                    when {
                        !hc.available && hc.needsUpdate -> Button(onClick = { context.startActivity(app.healthConnect.installIntent()) }) { Text("Update Health Connect") }
                        !hc.available -> Text("Health Connect isn't available on this phone.")
                        else -> {
                            Text(
                                "Write nutrition: ${if (hc.canWrite) "allowed" else "not allowed"} · Read: ${hc.readGranted}/${hc.readTotal}",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("hc_status"),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!hc.canWrite || hc.readGranted < hc.readTotal) {
                                    Button(onClick = { hcPermissions.launch(app.healthConnect.permissionsToRequest()) }, modifier = Modifier.testTag("hc_allow")) { Text("Allow access") }
                                }
                                OutlinedButton(onClick = { runCatching { context.startActivity(app.healthConnect.manageIntent()) } }) { Text("Open Health Connect") }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Sync diary automatically", style = MaterialTheme.typography.bodyLarge)
                                    Text("Adds, edits and deletes are sent right away", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = hc.autoSync, onCheckedChange = vm::setAutoSync, enabled = hc.canWrite, modifier = Modifier.testTag("hc_autosync"))
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (unsynced == 0) "Everything is synced" else "$unsynced change(s) waiting", modifier = Modifier.weight(1f).testTag("hc_unsynced"))
                                TextButton(onClick = vm::syncNow, enabled = hc.canWrite && unsynced > 0) { Text("Sync now") }
                            }
                            if (hc.lastSync.isNotBlank()) Text("Last sync: ${hc.lastSync}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
                }
                SettingsPage.FOOD_DB -> {
            item {
                var key by remember(usdaKey) { mutableStateOf(usdaKey) }
                SectionCard("Food databases", subtitle = "Open Food Facts (packaged foods, barcodes) needs no key. USDA FoodData Central works with a shared demo key (30 searches an hour); a free personal key from api.data.gov allows 1000.") {
                    OutlinedTextField(
                        key, { key = it }, label = { Text("USDA API key (optional)") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { vm.setUsdaKey(key) }, enabled = key != usdaKey) { Text("Save key") }
                        TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://fdc.nal.usda.gov/api-key-signup")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Get a free key") }
                    }
                }
            }
                }
                SettingsPage.BACKUP -> {
            item {
                SectionCard("Backup", subtitle = "Back up to a file on this phone or a WebDAV folder (e.g. Nextcloud), by hand or on a schedule.") {
                    val backupVm: BackupViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
                    BackupSection(backupVm) { kind ->
                        if (kind == com.nutrirecorder.app.backup.BackupKind.CONFIG) { vm.reloadFromStorage(); onSettingsRestored() }
                    }
                    HorizontalDivider()
                    AutoBackupSection()
                }
            }
                }
                SettingsPage.APPEARANCE -> {
            item { AppearanceCard(theme, vm::setTheme) }
                }
                SettingsPage.WIDGETS -> {
            item { WidgetStyleCard(theme, widgetStyle, vm::setWidgetStyle, onTheme = vm::setTheme) }
                }
                SettingsPage.ABOUT -> {
            item {
                val updateVm: com.nutrirecorder.app.update.UpdateViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
                com.nutrirecorder.app.update.UpdateSettingsCard(updateVm)
            }
            item {
                SectionCard("About") {
                    Text("NutriRecorder ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Your diary stays on this phone. Data leaves it only for what you ask: food searches go to Open Food Facts / USDA, photos and AI questions go to your AI provider, and synced entries go to Health Connect.\n\n" +
                            "Other apps (LiftTracker, Run Analyzer) can read your nutrition log at content://${context.packageName}.export/nutrition.json once you allow them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
                }
            }
            }
        }
    }

    editing?.let { form ->
        ProviderEditorDialog(
            vm = vm,
            initial = form,
            existing = providers.firstOrNull { it.id == form.id },
            onDismiss = { vm.resetEditor(); editing = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceCard(theme: com.nutrirecorder.app.ui.theme.ThemeConfig, onChange: (com.nutrirecorder.app.ui.theme.ThemeConfig) -> Unit) {
    SectionCard("Appearance") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemeMode.entries.forEach { m -> FilterChip(selected = theme.mode == m, onClick = { onChange(theme.copy(mode = m)) }, label = { Text(m.label) }) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemePreset.selectablePresets.forEach { p -> FilterChip(selected = theme.preset == p, onClick = { onChange(theme.copy(preset = p)) }, label = { Text(p.title) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Pure black (AMOLED)", modifier = Modifier.weight(1f))
            Switch(checked = theme.amoledBlack, onCheckedChange = { onChange(theme.copy(amoledBlack = it)) })
        }
        Text("Calorie ring", style = MaterialTheme.typography.titleSmall)
        Text(
            "Macro split colours the ring by where the calories came from: protein, carbs and fat. Also used by the widgets.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RingStyleChips(theme, onChange)
    }
}

@Composable
fun RingStyleChips(theme: com.nutrirecorder.app.ui.theme.ThemeConfig, onChange: (com.nutrirecorder.app.ui.theme.ThemeConfig) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        com.nutrirecorder.app.ui.theme.RingStyle.entries.forEach { r ->
            FilterChip(
                selected = theme.ringStyle == r,
                onClick = { onChange(theme.copy(ringStyle = r)) },
                label = { Text(r.label) },
                modifier = Modifier.testTag("ring_style_${r.name}"),
            )
        }
    }
}

@Composable
private fun ProviderEditorDialog(vm: SettingsViewModel, initial: ProviderForm, existing: AiProviderEntity?, onDismiss: () -> Unit) {
    var form by remember { mutableStateOf(initial) }
    val status by vm.status.collectAsStateWithLifecycle()
    val models by vm.models.collectAsStateWithLifecycle()
    val codex by vm.codex.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var confirmDelete by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id == 0L) "Add provider" else "Edit provider") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (initial.id == 0L) {
                    Picker(
                        label = "Preset",
                        selected = null,
                        options = PROVIDER_PRESETS,
                        display = { it.name },
                        onSelect = { p -> form = form.copy(name = p.name, protocol = p.protocol, baseUrl = p.baseUrl, model = p.defaultModel, thinking = p.defaultThinkingLevel) },
                        placeholder = "Pick a provider…",
                    )
                }
                OutlinedTextField(form.name, { form = form.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Picker("Protocol", form.protocol, Protocol.entries, { it.label }, { form = form.copy(protocol = it) })
                OutlinedTextField(form.baseUrl, { form = form.copy(baseUrl = it) }, label = { Text("Base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (form.protocol == Protocol.CHATGPT) {
                    when (val c = codex) {
                        CodexLoginState.Idle -> {
                            if (form.storedKey.isNotEmpty()) Text("Signed in. Sign in again to switch accounts.", style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = vm::startCodexLogin) { Text("Sign in with ChatGPT") }
                        }
                        CodexLoginState.Requesting -> Text("Starting sign-in…")
                        is CodexLoginState.WaitingForUser -> {
                            Text("Open ${c.url} and enter this code:", style = MaterialTheme.typography.bodySmall)
                            Text(c.code, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Row {
                                TextButton(onClick = { clipboard.setText(AnnotatedString(c.code)); context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(c.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Copy code & open") }
                                TextButton(onClick = vm::cancelCodexLogin) { Text("Cancel") }
                            }
                        }
                        is CodexLoginState.SignedIn -> Text("Signed in" + (c.email?.let { " as $it" } ?: "") + (c.plan?.let { " ($it)" } ?: ""))
                        is CodexLoginState.Failed -> {
                            Text(c.message, color = MaterialTheme.colorScheme.error)
                            OutlinedButton(onClick = vm::startCodexLogin) { Text("Try again") }
                        }
                    }
                } else {
                    OutlinedTextField(
                        form.apiKey, { form = form.copy(apiKey = it) },
                        label = { Text(if (form.storedKey.isNotEmpty()) "API key (saved; type to replace)" else "API key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(form.model, { form = form.copy(model = it) }, label = { Text("Model ID") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("provider_model"))
                if (models.isNotEmpty()) {
                    Picker("Models from the provider", models.firstOrNull { it == form.model }, models, { it }, { form = form.copy(model = it) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { vm.fetchModels(form) }) { Text("Fetch models") }
                    TextButton(onClick = { vm.test(form) }) { Text("Test") }
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                NumberField("Max output tokens", form.maxTokens, { form = form.copy(maxTokens = it.filter(Char::isDigit)) }, Modifier.fillMaxWidth())
                Picker("Thinking", form.thinking, Thinking.levelsFor(form.protocol, form.model), { "${it.label} – ${it.description}" }, { form = form.copy(thinking = it) })
                OutlinedTextField(form.extraSystem, { form = form.copy(extraSystem = it) }, label = { Text("Extra instructions (optional)") }, modifier = Modifier.fillMaxWidth())
                if (existing != null) {
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete provider", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.saveProvider(form, onDismiss) }, enabled = form.baseUrl.isNotBlank(), modifier = Modifier.testTag("provider_save")) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${existing.name}?") },
            confirmButton = { TextButton(onClick = { vm.deleteProvider(existing); confirmDelete = false; onDismiss() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** Quick lines for the general instructions: chip label to the line it adds. */
private val GENERAL_PROMPT_LINES = listOf(
    "Answer in 中文" to "Answer in Simplified Chinese (简体中文), including food names, notes and explanations.",
    "Answer in English" to "Answer in English.",
    "Keep it short" to "Keep explanations short: two or three sentences.",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GeneralPromptCard(saved: String, onSave: (String) -> Unit) {
    var text by rememberSaveable(saved) { mutableStateOf(saved) }
    SectionCard(
        "General instructions",
        subtitle = "Sent with every AI job, whichever provider it uses: food and meal help, photo estimates, targets and daily adjustments. " +
            "Use it for how you want answers, such as their language. A provider's own extra instructions come after it.",
    ) {
        VoiceTextField(
            text, { text = it.take(GeneralPrompt.MAX_LENGTH) },
            voiceTag = "general_prompt_mic",
            label = { Text("Instructions for the AI") },
            placeholder = { Text("e.g. Answer in Simplified Chinese. Keep explanations short. I don't eat pork.") },
            minLines = 4,
            modifier = Modifier.fillMaxWidth().testTag("general_prompt"),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GENERAL_PROMPT_LINES.forEachIndexed { i, (label, line) ->
                androidx.compose.material3.SuggestionChip(
                    onClick = { text = (if (text.isBlank()) line else text.trimEnd() + "\n" + line).take(GeneralPrompt.MAX_LENGTH) },
                    label = { Text(label) },
                    modifier = Modifier.testTag("general_prompt_line_$i"),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${text.length} / ${GeneralPrompt.MAX_LENGTH}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextButton(onClick = { text = "" }, enabled = text.isNotEmpty()) { Text("Clear") }
            Button(onClick = { onSave(text) }, enabled = text.trim() != saved, modifier = Modifier.testTag("general_prompt_save")) { Text("Save") }
        }
        Text(
            "They change how answers are worded; amounts stay in grams and kcal, which the app needs to read them.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun VoiceSettingsCard(vm: SettingsViewModel, voice: VoiceSettings) {
    val model by vm.speechModel.collectAsStateWithLifecycle()
    val installed = model is SpeechModels.State.Installed
    LaunchedEffect(Unit) { vm.refreshOfflineSpeech(); vm.refreshDictionary() }
    SectionCard(
        "Voice input",
        subtitle = "Tap the microphone in any AI box to dictate in English or Chinese. The speech is turned into text on the phone; " +
            "only the text goes to your AI, when you send it.",
    ) {
        Text("Speech recognizer", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VoiceEngineChoice.entries.forEach { e ->
                FilterChip(
                    selected = voice.engine == e,
                    onClick = { vm.setVoice(voice.copy(engine = e)) },
                    label = { Text(e.label) },
                    modifier = Modifier.testTag("voice_engine_${e.name}"),
                )
            }
        }
        SpeechModelCard(vm, model, usedNow = voice.engine == VoiceEngineChoice.XASR)

        if (voice.engine == VoiceEngineChoice.PHONE || !installed) PhoneRecognizerSettings(vm, voice)

        VoiceDictionarySettings(vm, voice)
    }
}

/** The X-ASR model: what it is, and downloading, cancelling or deleting it. */
@Composable
private fun SpeechModelCard(vm: SettingsViewModel, model: SpeechModels.State, usedNow: Boolean) {
    var confirmDelete by remember { mutableStateOf<Long?>(null) }
    fun mb(bytes: Long) = if (bytes < 1_000_000) "under 1 MB" else "${bytes / 1_000_000} MB"
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("X-ASR offline model", style = MaterialTheme.typography.bodyLarge)
        Text(
            "One model for English, 中文 and the two mixed in a sentence, with punctuation: no language to pick. " +
                "Your foods and words are passed to it as hotwords. Runs on the phone, also without a connection.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (model) {
            is SpeechModels.State.Missing -> {
                val resumeAt = model.partBytes
                Text(
                    "Not downloaded · ${vm.speechModelSize}" + if (resumeAt > 0) " · ${mb(resumeAt)} already here" else "",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("xasr_status"),
                )
                model.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("xasr_error"))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::downloadSpeechModel, modifier = Modifier.testTag("xasr_download")) {
                        Text(if (resumeAt > 0) "Resume download" else "Download")
                    }
                    if (resumeAt > 0) TextButton(onClick = vm::deleteSpeechModel, modifier = Modifier.testTag("xasr_discard")) { Text("Discard") }
                }
            }
            is SpeechModels.State.Downloading -> {
                LinearProgressIndicator(progress = { if (model.total > 0) model.bytes.toFloat() / model.total else 0f }, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Downloading… ${model.bytes / 1_000_000} of ${model.total / 1_000_000} MB",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f).testTag("xasr_status"),
                    )
                    TextButton(onClick = vm::cancelSpeechModel, modifier = Modifier.testTag("xasr_cancel")) { Text("Cancel") }
                }
            }
            SpeechModels.State.Checking, SpeechModels.State.Unpacking -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (model == SpeechModels.State.Checking) "Checking the download…" else "Unpacking…",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f).testTag("xasr_status"),
                    )
                    TextButton(onClick = vm::cancelSpeechModel, modifier = Modifier.testTag("xasr_cancel")) { Text("Cancel") }
                }
            }
            is SpeechModels.State.Installed -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Installed · ${mb(model.bytes)}" + if (usedNow) " · in use" else " · not in use",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f).testTag("xasr_status"),
                )
                TextButton(onClick = { confirmDelete = model.bytes }, modifier = Modifier.testTag("xasr_delete")) { Text("Delete") }
            }
            SpeechModels.State.Deleting -> Text("Deleting…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("xasr_status"))
        }
        if (usedNow && model !is SpeechModels.State.Installed) {
            Text(
                "Until it's downloaded, voice input uses the phone's recognizer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            "X-ASR (Apache 2.0) as converted by the k2-fsa/sherpa-onnx project, and Silero VAD (MIT), downloaded from github.com/k2-fsa/sherpa-onnx.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    confirmDelete?.let { bytes ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete the speech model?") },
            text = { Text("This frees ${mb(bytes)}. Voice input goes back to the phone's recognizer until you download it again (${vm.speechModelSize}).") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = null; vm.deleteSpeechModel() }, modifier = Modifier.testTag("xasr_delete_confirm")) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Keep") } },
        )
    }
}

/** Language and offline languages of the phone's own recognizer. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhoneRecognizerSettings(vm: SettingsViewModel, voice: VoiceSettings) {
    val offline by vm.offlineSpeech.collectAsStateWithLifecycle()
    val download by vm.speechDownload.collectAsStateWithLifecycle()
    val downloading by vm.downloadingSpeech.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Phone's recognizer: language", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VoiceLanguage.entries.forEach { l ->
                FilterChip(
                    selected = voice.language == l,
                    onClick = { vm.setVoice(voice.copy(language = l)) },
                    label = { Text(l.label) },
                    modifier = Modifier.testTag("voice_lang_${l.name}"),
                )
            }
        }
        Text(
            when (voice.language) {
                VoiceLanguage.AUTO -> "Starts in your phone's language and switches between English and 中文 as you speak when both are offline (Android 14+)."
                VoiceLanguage.ENGLISH -> "Always English. English words in Chinese sentences are heard best with Auto or 中文."
                VoiceLanguage.CHINESE -> "Always Mandarin, in your phone's script (简体 or 繁體). It still hears common English words."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text("Offline speech", style = MaterialTheme.typography.titleSmall)
        when (val o = offline) {
            OfflineSpeechUi.Checking -> Text("Checking…", style = MaterialTheme.typography.bodySmall)
            OfflineSpeechUi.NotReported -> Text(
                "This phone's recognizer doesn't say which languages it has offline (or Android is older than 13); voice input uses it as it is.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("voice_offline_unknown"),
            )
            is OfflineSpeechUi.Known -> o.states.forEach { (tag, state) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${OfflineSpeech.languageName(tag)}: ${state.label}", modifier = Modifier.weight(1f).testTag("voice_offline_$tag"))
                    if (state == OfflineSpeech.State.AVAILABLE || state == OfflineSpeech.State.UNKNOWN) {
                        TextButton(onClick = { vm.downloadOfflineSpeech(tag) }, enabled = !downloading, modifier = Modifier.testTag("voice_download_$tag")) { Text("Download") }
                    }
                }
            }
        }
        download?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** The words voice input should know, fixing mis-heard ones, and a box to try it. */
@Composable
private fun VoiceDictionarySettings(vm: SettingsViewModel, voice: VoiceSettings) {
    val dictionarySize by vm.dictionarySize.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Dictionary", style = MaterialTheme.typography.titleSmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use my foods and meals", style = MaterialTheme.typography.bodyLarge)
                Text(
                    dictionarySize?.let { "$it words known, your own below included" } ?: "Counting…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("voice_dictionary_size"),
                )
            }
            Switch(checked = voice.useLibrary, onCheckedChange = { vm.setVoice(voice.copy(useLibrary = it)) }, modifier = Modifier.testTag("voice_use_library"))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Fix mis-heard words", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Replaces what sounds or spells like one of your words: 艳麦粥 → 燕麦粥, \"oat meal\" → oatmeal. Short words are left to the recognizer.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = voice.autoCorrect, onCheckedChange = { vm.setVoice(voice.copy(autoCorrect = it)) }, modifier = Modifier.testTag("voice_autocorrect"))
        }
        var words by remember(voice.extraWords) { mutableStateOf(voice.extraWords) }
        OutlinedTextField(
            words, { words = it },
            label = { Text("My words (one per line)") },
            placeholder = { Text("e.g. 螺蛳粉\nSkyr\nOvernight oats") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth().testTag("voice_words"),
        )
        TextButton(
            onClick = { vm.setVoice(voice.copy(extraWords = words.trim())) },
            enabled = words.trim() != voice.extraWords.trim(),
            modifier = Modifier.testTag("voice_words_save"),
        ) { Text("Save words") }

        Text("Try it", style = MaterialTheme.typography.titleSmall)
        var trial by remember { mutableStateOf("") }
        VoiceTextField(
            trial, { trial = it },
            voiceTag = "voice_try_mic",
            placeholder = { Text("Tap the microphone and say what you ate") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth().testTag("voice_try"),
        )
    }
}

/** The sections of Settings: a short main list, each section on its own page. */
enum class SettingsPage(val group: String, val title: String) {
    PROVIDERS("AI", "AI providers"),
    MODELS("AI", "Model per job"),
    GENERAL_AI("AI", "General instructions"),
    VOICE("AI", "Voice input"),
    HEALTH("Data", "Health Connect"),
    FOOD_DB("Data", "Food databases"),
    BACKUP("Data", "Backup & restore"),
    APPEARANCE("App", "Appearance"),
    WIDGETS("App", "Home-screen widgets"),
    ABOUT("App", "Updates, about & privacy"),
}

@Composable
fun SettingsHub(summaries: Map<SettingsPage, String>, onOpen: (SettingsPage) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().testTag("settings_hub"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPage.entries.groupBy { it.group }.forEach { (group, pages) ->
            item(key = group) {
                Text(group, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp))
                Spacer(Modifier.size(4.dp))
                androidx.compose.material3.Card(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                    colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    pages.forEachIndexed { i, page ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        androidx.compose.material3.ListItem(
                            headlineContent = { Text(page.title) },
                            supportingContent = summaries[page]?.let { { Text(it, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) } },
                            trailingContent = { Icon(Icons.Filled.KeyboardArrowRight, null) },
                            colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                            modifier = Modifier.clickable { onOpen(page) }.testTag("settings_${page.name}"),
                        )
                    }
                }
            }
        }
    }
}
