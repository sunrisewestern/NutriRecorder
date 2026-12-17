package com.nutrirecorder.app

import android.app.Application
import com.nutrirecorder.app.ai.AiService
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.NutriRepository
import com.nutrirecorder.app.food.OpenFoodFactsClient
import com.nutrirecorder.app.food.UsdaClient
import com.nutrirecorder.app.health.HealthConnectManager
import com.nutrirecorder.app.health.HealthConnectSink
import com.nutrirecorder.app.health.HealthConnectSync
import com.nutrirecorder.app.health.SamsungHealthSource
import com.nutrirecorder.app.health.SyncOutcome
import com.nutrirecorder.app.profile.AppPrefs
import com.nutrirecorder.app.profile.ProfileStore
import com.nutrirecorder.app.training.TrainingRepository
import com.nutrirecorder.app.widget.WidgetRefresher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Application object and simple service locator (same pattern as Run Analyzer). */
class NutriApp : Application() {
    private var db: NutriDatabase? = null
    private var repo: NutriRepository? = null
    private var sync: HealthConnectSync? = null

    /** One instance, so its mutex keeps two syncs from running at the same time. */
    private val hcSync: HealthConnectSync
        @Synchronized get() = sync ?: HealthConnectSync(database.entryDao(), database.outboxDao(), HealthConnectSink(healthConnect)).also { sync = it }

    val database: NutriDatabase
        @Synchronized get() = db ?: NutriDatabase.create(this).also { db = it }

    val repository: NutriRepository
        @Synchronized get() = repo ?: NutriRepository(database, onDiaryChanged = { if (prefs.hcAutoSync) syncHealthConnect() }, weekly = prefs.observeWeekly()).also { repo = it }

    val prefs by lazy { AppPrefs(this) }
    val profileStore by lazy { ProfileStore(this) }
    val healthConnect by lazy { HealthConnectManager(this) }
    val samsung by lazy { SamsungHealthSource(this) }
    val training by lazy { TrainingRepository(healthConnect, samsung, prefs) }
    /** Weight and body composition from the health apps; reads go to whichever database is current. */
    val bodySync by lazy { com.nutrirecorder.app.health.BodySync({ repository }, healthConnect, samsung, prefs) }
    val ai: AiService get() = AiService(this, database.providerDao())
    private val defaultOpenFoodFacts by lazy { OpenFoodFactsClient() }
    @Volatile private var testOpenFoodFacts: OpenFoodFactsClient? = null
    val openFoodFacts: OpenFoodFactsClient get() = testOpenFoodFacts ?: defaultOpenFoodFacts

    /** Instrumented tests answer Open Food Facts lookups themselves (null goes back to the real one). */
    fun useOpenFoodFactsForTests(client: OpenFoodFactsClient?) { testOpenFoodFacts = client }

    @Volatile private var testVoiceEngine: (() -> com.nutrirecorder.app.voice.VoiceEngine)? = null
    /**
     * A new speech-to-text engine for one text field: the X-ASR model once it is downloaded (unless
     * the phone's recognizer is chosen in Settings → Voice input), else the phone's recognizer.
     */
    fun newVoiceEngine(): com.nutrirecorder.app.voice.VoiceEngine = testVoiceEngine?.invoke() ?: com.nutrirecorder.app.voice.ChoosingVoiceEngine {
        if (chosenSpeechEngine() == com.nutrirecorder.app.voice.VoiceEngineChoice.XASR) {
            com.nutrirecorder.app.voice.XAsrVoiceEngine(speechModels.dir)
        } else {
            com.nutrirecorder.app.voice.SystemVoiceEngine(this)
        }
    }

    /** The recognizer dictation uses now: X-ASR when it is chosen and downloaded. */
    fun chosenSpeechEngine(): com.nutrirecorder.app.voice.VoiceEngineChoice =
        if (com.nutrirecorder.app.voice.VoiceSettings.load(this).engine == com.nutrirecorder.app.voice.VoiceEngineChoice.XASR && speechModels.isInstalled()) {
            com.nutrirecorder.app.voice.VoiceEngineChoice.XASR
        } else {
            com.nutrirecorder.app.voice.VoiceEngineChoice.PHONE
        }

    private val defaultSpeechModels by lazy {
        com.nutrirecorder.app.voice.SpeechModels(
            root = java.io.File(filesDir, "speech"),
            downloads = java.io.File(noBackupFilesDir, "speech-download"),
            scope = appScope,
            onRemoved = { com.nutrirecorder.app.voice.XAsrRuntime.releaseForRemoval() },
        )
    }
    @Volatile private var testSpeechModels: com.nutrirecorder.app.voice.SpeechModels? = null
    /** Downloads and holds the offline speech model. */
    val speechModels: com.nutrirecorder.app.voice.SpeechModels get() = testSpeechModels ?: defaultSpeechModels
    /** Instrumented tests download their own model into their own folder (null goes back to the real one). */
    fun useSpeechModelsForTests(models: com.nutrirecorder.app.voice.SpeechModels?) { testSpeechModels = models }
    /** Instrumented tests speak through their own engine (null goes back to the phone's). */
    fun useVoiceEngineForTests(factory: (() -> com.nutrirecorder.app.voice.VoiceEngine)?) { testVoiceEngine = factory }
    val usda by lazy { UsdaClient({ prefs.usdaApiKey }) }
    val usdaOffline by lazy { com.nutrirecorder.app.food.UsdaOffline.create(this) }

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The speech model takes about 0.6 GB: not kept for a later dictation once the app is out of sight.
        @Suppress("DEPRECATION")
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) com.nutrirecorder.app.voice.XAsrRuntime.trim()
    }

    override fun onCreate() {
        super.onCreate()
        // Unpacks the bundled USDA foods in the background so the first search is instant.
        appScope.launch { runCatching { usdaOffline.ensureLoaded() } }
        // Keeps the automatic backup schedule registered (WorkManager keeps an existing one).
        com.nutrirecorder.app.backup.AutoBackupScheduler.sync(this, replace = false)
        // Photos of deleted entries are kept while an undo is offered; clear the ones left behind.
        // The repository is taken now so a test database swapped in later is never consulted.
        val realRepo = repository
        appScope.launch { runCatching { realRepo.purgeOrphanPhotos(com.nutrirecorder.app.ui.Photos.dir(this@NutriApp)) } }
        appScope.launch { runCatching { realRepo.purgeOrphanThumbs(com.nutrirecorder.app.ui.Photos.thumbDir(this@NutriApp)) } }
        widgetWatch = WidgetRefresher.watch(this, realRepo)
    }

    /** Refreshes the home-screen widgets when the diary or targets change. */
    @Volatile private var widgetWatch: kotlinx.coroutines.Job? = null

    private val _syncState = MutableStateFlow<SyncOutcome?>(null)
    val syncState: StateFlow<SyncOutcome?> = _syncState

    /** Pushes pending diary changes to Health Connect in the background. */
    fun syncHealthConnect() {
        appScope.launch {
            val outcome = hcSync.run()
            _syncState.value = outcome
            val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM HH:mm"))
            prefs.lastHcSync = if (outcome.error == null) "$time · ${outcome.written} written, ${outcome.deleted} deleted" else "$time · ${outcome.error}"
        }
    }

    /** Instrumented tests swap in an in-memory database so they never touch real data. */
    @Synchronized
    fun useDatabaseForTests(testDb: NutriDatabase) {
        db = testDb
        repo = null
        sync = null
        // Tests don't follow the throwaway database (it is closed after each test).
        widgetWatch?.cancel()
        widgetWatch = null
    }
}
