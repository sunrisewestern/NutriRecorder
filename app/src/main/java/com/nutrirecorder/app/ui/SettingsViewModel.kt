package com.nutrirecorder.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.ai.AiProviderEntity
import com.nutrirecorder.app.ai.AiTask
import com.nutrirecorder.app.ai.ChatTurn
import com.nutrirecorder.app.ai.CodexAuth
import com.nutrirecorder.app.ai.GeneralPrompt
import com.nutrirecorder.app.ai.KeyCipher
import com.nutrirecorder.app.ai.LlmClients
import com.nutrirecorder.app.ai.LlmConfig
import com.nutrirecorder.app.ai.Protocol
import com.nutrirecorder.app.ai.TaskModel
import com.nutrirecorder.app.ai.TaskModels
import com.nutrirecorder.app.ai.ThinkingLevel
import com.nutrirecorder.app.health.HealthConnectManager
import com.nutrirecorder.app.ui.theme.ThemeConfig
import com.nutrirecorder.app.voice.OfflineSpeech
import com.nutrirecorder.app.voice.VoiceDictionary
import com.nutrirecorder.app.voice.VoiceLanguage
import com.nutrirecorder.app.voice.VoiceSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Editable copy of a provider. [apiKey] blank = keep the stored key. */
data class ProviderForm(
    val id: Long = 0,
    val name: String = "",
    val protocol: Protocol = Protocol.OPENAI,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val maxTokens: String = "16000",
    val thinking: ThinkingLevel = ThinkingLevel.DEFAULT,
    val extraSystem: String = "",
    val storedKey: String = "",
) {
    companion object {
        fun from(p: AiProviderEntity) = ProviderForm(p.id, p.name, p.protocol, p.baseUrl, "", p.model, p.maxTokens.toString(), p.thinkingLevel, p.extraSystem, p.encryptedKey)
    }
}

/** Models a saved provider offers, fetched for the per-job model pickers. */
data class ProviderModels(val loading: Boolean = false, val models: List<String> = emptyList(), val error: String? = null)

sealed class CodexLoginState {
    data object Idle : CodexLoginState()
    data object Requesting : CodexLoginState()
    data class WaitingForUser(val code: String, val url: String) : CodexLoginState()
    data class SignedIn(val email: String?, val plan: String?) : CodexLoginState()
    data class Failed(val message: String) : CodexLoginState()
}

data class HcUi(
    val available: Boolean = false,
    val needsUpdate: Boolean = false,
    val canWrite: Boolean = false,
    val readGranted: Int = 0,
    val readTotal: Int = HealthConnectManager.READ_PERMISSIONS.size,
    val autoSync: Boolean = false,
    val lastSync: String = "",
)

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val nutri = app as NutriApp
    private val prefs = nutri.prefs
    private val http get() = LlmClients.http

    val providers: StateFlow<List<AiProviderEntity>> = nutri.database.providerDao().observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _tasks = MutableStateFlow(TaskModels.load(app))
    val tasks: StateFlow<TaskModels> = _tasks.asStateFlow()

    private val _theme = MutableStateFlow(ThemeConfig.load(app))
    val theme: StateFlow<ThemeConfig> = _theme.asStateFlow()
    private val _widgetStyle = MutableStateFlow(com.nutrirecorder.app.widget.WidgetStyle.load(app))
    val widgetStyle: StateFlow<com.nutrirecorder.app.widget.WidgetStyle> = _widgetStyle.asStateFlow()

    private val _hc = MutableStateFlow(HcUi())
    val hc: StateFlow<HcUi> = _hc.asStateFlow()
    val unsynced: StateFlow<Int> = nutri.repository.observeUnsynced().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _usdaKey = MutableStateFlow(prefs.usdaApiKey)
    val usdaKey: StateFlow<String> = _usdaKey.asStateFlow()

    private val _generalPrompt = MutableStateFlow(GeneralPrompt.load(app))
    /** The user's instructions for every AI job. */
    val generalPrompt: StateFlow<String> = _generalPrompt.asStateFlow()

    private val _voice = MutableStateFlow(VoiceSettings.load(app))
    val voice: StateFlow<VoiceSettings> = _voice.asStateFlow()
    private val _offlineSpeech = MutableStateFlow<OfflineSpeechUi>(OfflineSpeechUi.Checking)
    val offlineSpeech: StateFlow<OfflineSpeechUi> = _offlineSpeech.asStateFlow()
    private val _speechDownload = MutableStateFlow<String?>(null)
    /** Progress or outcome of the last offline speech download. */
    val speechDownload: StateFlow<String?> = _speechDownload.asStateFlow()
    /** The offline X-ASR model: missing, downloading or installed. */
    val speechModel: StateFlow<com.nutrirecorder.app.voice.SpeechModels.State> = nutri.speechModels.state
    val speechModelSize: String get() = nutri.speechModels.sizeText
    private val _dictionarySize = MutableStateFlow<Int?>(null)
    /** How many words voice input knows (own words, foods and meals). */
    val dictionarySize: StateFlow<Int?> = _dictionarySize.asStateFlow()

    private val _status = MutableStateFlow<String?>(null)
    /** Result of the last test / model fetch, shown in the provider editor. */
    val status: StateFlow<String?> = _status.asStateFlow()
    private val _models = MutableStateFlow<List<String>>(emptyList())
    val models: StateFlow<List<String>> = _models.asStateFlow()

    private val _codex = MutableStateFlow<CodexLoginState>(CodexLoginState.Idle)
    val codex: StateFlow<CodexLoginState> = _codex.asStateFlow()
    private var codexCredentials: String? = null
    private var codexJob: Job? = null

    /** After a settings restore: reads back everything this screen keeps in memory. */
    fun reloadFromStorage() {
        _tasks.value = TaskModels.load(getApplication())
        _theme.value = ThemeConfig.load(getApplication())
        _widgetStyle.value = com.nutrirecorder.app.widget.WidgetStyle.load(getApplication())
        com.nutrirecorder.app.widget.WidgetRefresher.refreshAsync(nutri)
        _usdaKey.value = prefs.usdaApiKey
        _generalPrompt.value = GeneralPrompt.load(getApplication())
        _voice.value = VoiceSettings.load(getApplication())
        refreshDictionary()
        _providerModels.value = emptyMap()
        refreshHc()
    }

    init {
        refreshHc()
        viewModelScope.launch { nutri.syncState.collect { refreshHc() } }
    }

    /** The widget's own Settings screen may have changed the theme (ring style) or widget style. */
    fun reloadLook() {
        _theme.value = ThemeConfig.load(getApplication())
        _widgetStyle.value = com.nutrirecorder.app.widget.WidgetStyle.load(getApplication())
    }

    // ---- Home-screen widgets ----
    /** [save] false while a slider is dragged: the preview follows, the widgets update on release. */
    fun setWidgetStyle(s: com.nutrirecorder.app.widget.WidgetStyle, save: Boolean = true) {
        _widgetStyle.value = s
        if (save) {
            com.nutrirecorder.app.widget.WidgetStyle.save(getApplication(), s)
            com.nutrirecorder.app.widget.WidgetRefresher.refreshAsync(nutri)
        }
    }

    // ---- Theme ----
    fun setTheme(t: ThemeConfig) {
        _theme.value = t
        ThemeConfig.save(getApplication(), t)
        com.nutrirecorder.app.widget.WidgetRefresher.refreshAsync(nutri)
    }

    // ---- Tasks ----
    fun setTask(task: AiTask, t: TaskModel) {
        val next = _tasks.value.with(task, t)
        _tasks.value = next
        TaskModels.save(getApplication(), next)
    }

    // ---- Providers ----
    fun resetEditor() { _status.value = null; _models.value = emptyList(); codexJob?.cancel(); _codex.value = CodexLoginState.Idle; codexCredentials = null }

    private fun keyFor(form: ProviderForm): String = when {
        form.protocol == Protocol.CHATGPT -> codexCredentials ?: form.storedKey.takeIf { it.isNotEmpty() }?.let { runCatching { KeyCipher.decrypt(it) }.getOrDefault("") }.orEmpty()
        form.apiKey.isNotBlank() -> form.apiKey.trim()
        form.storedKey.isNotEmpty() -> runCatching { KeyCipher.decrypt(form.storedKey) }.getOrDefault("")
        else -> ""
    }

    private fun configFor(form: ProviderForm) = LlmConfig(
        protocol = form.protocol,
        baseUrl = form.baseUrl.trim(),
        apiKey = keyFor(form),
        model = form.model.trim(),
        maxTokens = form.maxTokens.toIntOrNull() ?: 16000,
        thinkingLevel = form.thinking,
        onCredentialsRefreshed = { fresh -> codexCredentials = fresh },
    )

    fun saveProvider(form: ProviderForm, onDone: () -> Unit) = viewModelScope.launch {
        val newKey = when {
            form.protocol == Protocol.CHATGPT -> codexCredentials?.let { KeyCipher.encrypt(it) } ?: form.storedKey
            form.apiKey.isNotBlank() -> KeyCipher.encrypt(form.apiKey.trim())
            else -> form.storedKey
        }
        nutri.database.providerDao().upsert(
            AiProviderEntity(
                id = form.id,
                name = form.name.trim().ifBlank { form.protocol.label },
                protocol = form.protocol,
                baseUrl = form.baseUrl.trim(),
                encryptedKey = newKey,
                model = form.model.trim(),
                maxTokens = form.maxTokens.toIntOrNull()?.coerceIn(256, 200_000) ?: 16000,
                extraSystem = form.extraSystem,
                thinkingLevel = form.thinking,
            ),
        )
        resetEditor()
        onDone()
    }

    fun deleteProvider(p: AiProviderEntity) = viewModelScope.launch { nutri.database.providerDao().delete(p) }

    private val _providerModels = MutableStateFlow<Map<Long, ProviderModels>>(emptyMap())
    val providerModels: StateFlow<Map<Long, ProviderModels>> = _providerModels.asStateFlow()

    /** Lists the models of saved provider [providerId] (kept for this session; Refresh asks again). */
    fun fetchProviderModels(providerId: Long) {
        if (_providerModels.value[providerId]?.loading == true) return
        _providerModels.value = _providerModels.value + (providerId to ProviderModels(loading = true))
        viewModelScope.launch {
            val p = nutri.ai.all().firstOrNull { it.id == providerId }
            val result = if (p == null) Result.failure(IllegalStateException("Provider not found")) else runCatching { nutri.ai.listModels(p) }
            _providerModels.value = _providerModels.value + (
                providerId to result.fold(
                    { ProviderModels(models = it.distinct().sorted(), error = if (it.isEmpty()) "No models listed; type the model ID." else null) },
                    { ProviderModels(error = "Couldn't list models: ${it.message ?: it.javaClass.simpleName}") },
                )
            )
        }
    }

    /** Picks [providerId] for [task] and fetches its models once, so the picker is ready. */
    fun setTaskProvider(task: AiTask, providerId: Long) {
        setTask(task, _tasks.value[task].copy(providerId = providerId, model = ""))
        if (_providerModels.value[providerId]?.models.isNullOrEmpty()) fetchProviderModels(providerId)
    }

    fun fetchModels(form: ProviderForm) = viewModelScope.launch {
        _status.value = "Fetching models…"
        runCatching { withTimeout(30_000) { LlmClients.forProtocol(form.protocol).listModels(configFor(form)) } }
            .onSuccess { _models.value = it.sorted(); _status.value = if (it.isEmpty()) "No models listed; type the model ID." else "${it.size} models" }
            .onFailure { _status.value = "Couldn't list models: ${it.message}" }
    }

    fun test(form: ProviderForm) = viewModelScope.launch {
        _status.value = "Testing…"
        runCatching {
            withTimeout(120_000) {
                val out = StringBuilder()
                LlmClients.forProtocol(form.protocol).chat(configFor(form), "", listOf(ChatTurn(ChatTurn.USER, "Reply with the single word OK."))).collect { out.append(it) }
                out.toString().trim()
            }
        }.onSuccess { _status.value = "Works: \"${it.take(60)}\"" }
            .onFailure { _status.value = "Failed: ${it.message}" }
    }

    fun startCodexLogin() {
        codexJob?.cancel()
        codexJob = viewModelScope.launch {
            try {
                _codex.value = CodexLoginState.Requesting
                val code = CodexAuth.requestDeviceCode(http)
                _codex.value = CodexLoginState.WaitingForUser(code.userCode, CodexAuth.VERIFICATION_URL)
                val tokens = CodexAuth.awaitTokens(http, code)
                codexCredentials = tokens.toJson()
                _codex.value = CodexLoginState.SignedIn(tokens.email, tokens.plan)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _codex.value = CodexLoginState.Idle
                throw e
            } catch (e: Exception) {
                _codex.value = CodexLoginState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun cancelCodexLogin() { codexJob?.cancel(); _codex.value = CodexLoginState.Idle }

    // ---- Health Connect ----
    fun refreshHc() = viewModelScope.launch {
        val hc = nutri.healthConnect
        val granted = hc.grantedPermissions()
        _hc.value = HcUi(
            available = hc.isAvailable,
            needsUpdate = hc.needsUpdate,
            canWrite = HealthConnectManager.WRITE_NUTRITION in granted,
            readGranted = HealthConnectManager.READ_PERMISSIONS.count { it in granted },
            autoSync = prefs.hcAutoSync,
            lastSync = prefs.lastHcSync,
        )
    }

    fun setAutoSync(on: Boolean) {
        prefs.hcAutoSync = on
        if (on) nutri.syncHealthConnect()
        refreshHc()
    }

    fun syncNow() = nutri.syncHealthConnect()

    // ---- Food databases ----
    fun setUsdaKey(k: String) { prefs.usdaApiKey = k; _usdaKey.value = k }

    // ---- AI: general instructions ----
    fun setGeneralPrompt(text: String) {
        GeneralPrompt.save(getApplication(), text)
        _generalPrompt.value = GeneralPrompt.load(getApplication())
    }

    // ---- AI: voice input ----
    fun setVoice(s: VoiceSettings) {
        VoiceSettings.save(getApplication(), s)
        _voice.value = s
        refreshDictionary()
    }

    fun downloadSpeechModel() = nutri.speechModels.download()
    fun cancelSpeechModel() = nutri.speechModels.cancel()
    fun deleteSpeechModel() = nutri.speechModels.delete()

    private var dictionaryJob: Job? = null

    fun refreshDictionary() {
        dictionaryJob?.cancel()
        dictionaryJob = viewModelScope.launch {
            _dictionarySize.value = VoiceDictionary.load(nutri, _voice.value).terms.size
        }
    }

    fun refreshOfflineSpeech() = viewModelScope.launch {
        val status = OfflineSpeech.status(getApplication(), VoiceLanguage.offlineTags())
        _offlineSpeech.value = if (status == null) OfflineSpeechUi.NotReported else OfflineSpeechUi.Known(status)
    }

    private val _downloadingSpeech = MutableStateFlow(false)
    /** An offline speech download is being asked for or waited on. */
    val downloadingSpeech: StateFlow<Boolean> = _downloadingSpeech.asStateFlow()

    fun downloadOfflineSpeech(tag: String) {
        if (_downloadingSpeech.value) return
        _downloadingSpeech.value = true
        viewModelScope.launch {
            try { download(tag) } finally { _downloadingSpeech.value = false }
        }
    }

    private suspend fun download(tag: String) {
        val name = OfflineSpeech.languageName(tag)
        _speechDownload.value = "Asking the recognizer to download $name…"
        val result = OfflineSpeech.download(getApplication(), tag) { percent -> _speechDownload.value = "Downloading $name… $percent %" }
        _speechDownload.value = when (result) {
            OfflineSpeech.Download.DONE -> "$name is ready offline."
            OfflineSpeech.Download.SCHEDULED -> "$name will download later (e.g. on Wi-Fi)."
            OfflineSpeech.Download.STARTED -> "$name download started; check back in a minute."
            OfflineSpeech.Download.FAILED -> "The recognizer couldn't download $name. Try Settings → Google → Speech on the phone."
        }
        refreshOfflineSpeech()
    }
}

/** What the on-device recognizer says about its languages. */
sealed class OfflineSpeechUi {
    data object Checking : OfflineSpeechUi()
    /** No on-device recognizer that reports languages (or Android 12 and older). */
    data object NotReported : OfflineSpeechUi()
    data class Known(val states: Map<String, OfflineSpeech.State>) : OfflineSpeechUi()
}
