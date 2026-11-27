package com.nutrirecorder.app.ui

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.ai.AiTask
import com.nutrirecorder.app.ai.NutritionAi
import com.nutrirecorder.app.ai.TargetSuggestion
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.data.TargetSource
import com.nutrirecorder.app.data.targetFor
import com.nutrirecorder.app.health.BodyReading
import com.nutrirecorder.app.health.HealthConnectManager
import com.nutrirecorder.app.profile.CalculatedTargets
import com.nutrirecorder.app.profile.Profile
import com.nutrirecorder.app.profile.TargetCalculator
import com.nutrirecorder.app.training.CompanionApp
import com.nutrirecorder.app.training.CompanionStatus
import com.nutrirecorder.app.training.TrainingSummary
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.Year
import kotlin.math.roundToInt

sealed class AiTargetsUi {
    data object Idle : AiTargetsUi()
    data class Loading(val chars: Int = 0) : AiTargetsUi()
    data class Result(val suggestion: TargetSuggestion, val provider: String) : AiTargetsUi()
    data class Error(val message: String) : AiTargetsUi()
}

data class SourcesUi(
    val useHealthConnect: Boolean = true,
    val hcAvailable: Boolean = false,
    val hcCanReadExercise: Boolean = false,
    val useSamsung: Boolean = false,
    val samsungInstalled: Boolean = false,
    val useLiftTracker: Boolean = false,
    val liftTracker: CompanionStatus = CompanionStatus.NotInstalled,
    val useRunAnalyzer: Boolean = false,
    val runAnalyzer: CompanionStatus = CompanionStatus.NotInstalled,
)

enum class Source { HEALTH_CONNECT, SAMSUNG, LIFT_TRACKER, RUN_ANALYZER }

class ProfileViewModel(app: Application) : AndroidViewModel(app) {
    private val nutri = app as NutriApp
    private val store = nutri.profileStore
    private val prefs = nutri.prefs

    private val _profile = MutableStateFlow(store.load())
    val profile: StateFlow<Profile> = _profile.asStateFlow()

    val calculated: StateFlow<CalculatedTargets?> = _profile.map { TargetCalculator.calculate(it, Year.now().value) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TargetCalculator.calculate(_profile.value, Year.now().value))

    val targets: StateFlow<List<TargetEntity>> = nutri.repository.observeTargets()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _summary = MutableStateFlow<TrainingSummary?>(null)
    val summary: StateFlow<TrainingSummary?> = _summary.asStateFlow()
    private val _loadingSummary = MutableStateFlow(false)
    val loadingSummary: StateFlow<Boolean> = _loadingSummary.asStateFlow()

    private val _sources = MutableStateFlow(SourcesUi())
    val sources: StateFlow<SourcesUi> = _sources.asStateFlow()

    private val _ai = MutableStateFlow<AiTargetsUi>(AiTargetsUi.Idle)
    val ai: StateFlow<AiTargetsUi> = _ai.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    init { refreshSources() }

    fun currentTarget(): TargetEntity? = targets.value.targetFor(LocalDate.now().toEpochDay())

    fun update(p: Profile) {
        _profile.value = p
        store.save(p)
    }

    fun applyCalculated() {
        val c = calculated.value ?: return
        setTargets(TargetEntity(0, c.kcal, c.protein, c.carbs, c.fat, c.fiber, TargetSource.CALCULATED, c.notes.joinToString("\n") { "- $it" }))
    }

    fun setManual(kcal: Double, protein: Double, carbs: Double, fat: Double, fiber: Double?) =
        setTargets(TargetEntity(0, kcal, protein, carbs, fat, fiber, TargetSource.MANUAL, ""))

    fun applyAi(s: TargetSuggestion) {
        setTargets(TargetEntity(0, s.kcal.roundToInt().toDouble(), s.protein.roundToInt().toDouble(), s.carbs.roundToInt().toDouble(), s.fat.roundToInt().toDouble(), s.fiber?.roundToInt()?.toDouble(), TargetSource.AI, s.rationale))
        _ai.value = AiTargetsUi.Idle
    }

    private fun setTargets(t: TargetEntity) = viewModelScope.launch {
        nutri.repository.setTargets(t)
        _messages.tryEmit("Targets updated from today on")
    }

    // ---- Training sources ----

    fun refreshSources() {
        viewModelScope.launch {
            val hc = nutri.healthConnect
            val granted = if (hc.isAvailable) hc.grantedPermissions() else emptySet()
            _sources.value = SourcesUi(
                useHealthConnect = prefs.useHealthConnect,
                hcAvailable = hc.isAvailable,
                hcCanReadExercise = HealthConnectManager.READ_EXERCISE in granted,
                useSamsung = prefs.useSamsung,
                samsungInstalled = nutri.samsung.isInstalled,
                useLiftTracker = prefs.useLiftTracker,
                liftTracker = CompanionApp.LIFT_TRACKER.status(getApplication()),
                useRunAnalyzer = prefs.useRunAnalyzer,
                runAnalyzer = CompanionApp.RUN_ANALYZER.status(getApplication()),
            )
        }
    }

    fun setSource(s: Source, on: Boolean) {
        when (s) {
            Source.HEALTH_CONNECT -> prefs.useHealthConnect = on
            Source.SAMSUNG -> prefs.useSamsung = on
            Source.LIFT_TRACKER -> prefs.useLiftTracker = on
            Source.RUN_ANALYZER -> prefs.useRunAnalyzer = on
        }
        refreshSources()
    }

    fun requestSamsung(activity: Activity) {
        viewModelScope.launch {
            runCatching { nutri.samsung.requestPermissions(activity) }
                .onSuccess { _messages.tryEmit(if (it.containsAll(nutri.samsung.permissions)) "Samsung Health connected" else "Some Samsung Health access was not granted") }
                .onFailure { _messages.tryEmit("Samsung Health: ${it.message ?: it.javaClass.simpleName}. Is developer mode for data read on?") }
            refreshSources()
        }
    }

    fun loadSummary() {
        if (_loadingSummary.value) return
        viewModelScope.launch {
            _loadingSummary.value = true
            runCatching { nutri.training.summary(28) }
                .onSuccess { _summary.value = it }
                .onFailure { _messages.tryEmit("Couldn't read training: ${it.message}") }
            _loadingSummary.value = false
        }
    }

    /** Fills weight, height and body fat from Health Connect or Samsung Health. */
    fun importBody(fromSamsung: Boolean) {
        viewModelScope.launch {
            val r: BodyReading = runCatching {
                if (fromSamsung) nutri.samsung.latestBody()
                else nutri.healthConnect.latestBody(nutri.healthConnect.grantedPermissions())
            }.getOrElse { _messages.tryEmit("Couldn't read: ${it.message}"); return@launch }
            if (r.weightKg == null && r.heightCm == null && r.bodyFatPct == null) {
                _messages.tryEmit("No body measurements found in ${r.source} (check access)")
                return@launch
            }
            val p = _profile.value
            update(p.copy(weightKg = r.weightKg?.round1() ?: p.weightKg, heightCm = r.heightCm?.round1() ?: p.heightCm, bodyFatPct = r.bodyFatPct?.round1() ?: p.bodyFatPct))
            _messages.tryEmit(
                "From ${r.source}: " + listOfNotNull(
                    r.weightKg?.let { "weight ${"%.1f".format(it)} kg" },
                    r.heightCm?.let { "height ${it.roundToInt()} cm" },
                    r.bodyFatPct?.let { "body fat ${"%.1f".format(it)} %" },
                ).joinToString(", "),
            )
        }
    }

    // ---- AI targets ----

    private var aiJob: kotlinx.coroutines.Job? = null

    fun askAi(request: String) {
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _ai.value = AiTargetsUi.Loading()
            val summary = _summary.value ?: runCatching { nutri.training.summary(28) }.getOrNull()?.also { _summary.value = it }
            runCatching {
                val reply = nutri.ai.complete(
                    AiTask.TARGETS,
                    NutritionAi.TARGET_SYSTEM,
                    NutritionAi.targetPrompt(profileText(_profile.value), summary?.toText().orEmpty(), calculatorText(calculated.value), request),
                ) { chars -> _ai.value = AiTargetsUi.Loading(chars) }
                AiTargetsUi.Result(NutritionAi.parseTargets(reply.text), reply.providerLabel)
            }.onSuccess { _ai.value = it }
                .onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _ai.value = AiTargetsUi.Error(e.message ?: e.javaClass.simpleName)
                }
        }
    }

    /** Stops a running request (or clears a result) and closes the dialog state. */
    fun dismissAi() {
        aiJob?.cancel()
        _ai.value = AiTargetsUi.Idle
    }

    companion object {
        private fun Double.round1() = (this * 10).roundToInt() / 10.0

        fun profileText(p: Profile): String = buildString {
            p.sex?.let { appendLine("- Sex: ${it.label.lowercase()}") }
            p.birthYear?.let { appendLine("- Age: ${Year.now().value - it}") }
            p.heightCm?.let { appendLine("- Height: ${it.roundToInt()} cm") }
            p.weightKg?.let { appendLine("- Weight: ${"%.1f".format(it)} kg") }
            p.bodyFatPct?.let { appendLine("- Body fat: ${"%.1f".format(it)} %") }
            appendLine("- Daily activity outside training: ${p.activity.label} (${p.activity.description})")
            if (p.training.isNotEmpty()) appendLine("- Trains: ${p.training.joinToString { it.label.lowercase() }}")
            appendLine("- Goal: ${p.goal.label.lowercase()}" + if (p.goal != com.nutrirecorder.app.profile.Goal.MAINTAIN) " at ${p.rateKgPerWeek} kg per week" else "")
            if (p.notes.isNotBlank()) appendLine("- Notes: ${p.notes.trim()}")
        }.trim()

        fun calculatorText(c: CalculatedTargets?): String = c?.let {
            "BMR ${it.bmr.roundToInt()} kcal, maintenance ${it.tdee.roundToInt()} kcal. Suggested ${it.kcal.roundToInt()} kcal, " +
                "protein ${it.protein.roundToInt()} g, carbs ${it.carbs.roundToInt()} g, fat ${it.fat.roundToInt()} g, fibre ${it.fiber.roundToInt()} g."
        }.orEmpty()
    }
}
