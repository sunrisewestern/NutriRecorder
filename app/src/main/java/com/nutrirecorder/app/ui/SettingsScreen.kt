package com.nutrirecorder.app.ui

import android.content.Intent
import android.net.Uri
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
import com.nutrirecorder.app.ai.PROVIDER_PRESETS
import com.nutrirecorder.app.ai.Protocol
import com.nutrirecorder.app.ai.Thinking
import com.nutrirecorder.app.ui.theme.ThemeMode
import com.nutrirecorder.app.ui.theme.ThemePreset

@Composable
fun SettingsScreen(vm: SettingsViewModel) {
    val providers by vm.providers.collectAsStateWithLifecycle()
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    val theme by vm.theme.collectAsStateWithLifecycle()
    val hc by vm.hc.collectAsStateWithLifecycle()
    val unsynced by vm.unsynced.collectAsStateWithLifecycle()
    val usdaKey by vm.usdaKey.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext as NutriApp
    var editing by remember { mutableStateOf<ProviderForm?>(null) }
    val hcPermissions = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { vm.refreshHc() }

    LaunchedEffect(Unit) { vm.refreshHc() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
        item {
            SectionCard("Model per job", subtitle = "Photo estimates need a model that accepts images (e.g. Claude, GPT-4o/5, Gemini).") {
                listOf(AiTask.PHOTO, AiTask.TARGETS).forEach { task ->
                    val t = tasks[task]
                    Text(task.label, style = MaterialTheme.typography.titleSmall)
                    Text(task.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Picker(
                        label = "Provider",
                        selected = providers.firstOrNull { it.id == t.providerId },
                        options = providers,
                        display = { it.name },
                        onSelect = { vm.setTask(task, t.copy(providerId = it.id, model = "")) },
                        placeholder = "Default (first provider)",
                    )
                    if (t.providerId != null) {
                        OutlinedTextField(
                            value = t.model,
                            onValueChange = { vm.setTask(task, t.copy(model = it)) },
                            label = { Text("Model ID (blank = provider's model)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(onClick = { vm.setTask(task, com.nutrirecorder.app.ai.TaskModel()) }) { Text("Use default") }
                    }
                    HorizontalDivider()
                }
            }
        }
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
        item { AppearanceCard(theme, vm::setTheme) }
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
