package com.nutrirecorder.app.profile

import android.content.Context
import android.content.SharedPreferences
import com.nutrirecorder.app.data.WeeklySettings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.DayOfWeek

enum class Sex(val label: String) { MALE("Male"), FEMALE("Female") }

enum class ActivityLevel(val label: String, val factor: Double, val description: String) {
    SEDENTARY("Sedentary", 1.2, "Desk job, little exercise"),
    LIGHT("Lightly active", 1.375, "Exercise 1–3 days a week"),
    MODERATE("Moderately active", 1.55, "Exercise 3–5 days a week"),
    VERY("Very active", 1.725, "Hard training 6–7 days a week"),
    ATHLETE("Athlete", 1.9, "Twice-a-day training or a physical job"),
}

enum class Goal(val label: String) { LOSE("Lose fat"), MAINTAIN("Maintain"), GAIN("Build muscle") }

enum class TrainingType(val label: String, val strength: Boolean = false, val endurance: Boolean = false) {
    WEIGHTS("Weight training", strength = true),
    RUNNING("Running", endurance = true),
    CYCLING("Cycling", endurance = true),
    SWIMMING("Swimming", endurance = true),
    TEAM_SPORTS("Team sports", endurance = true),
    OTHER("Other"),
}

data class Profile(
    val name: String = "",
    val sex: Sex? = null,
    val birthYear: Int? = null,
    val heightCm: Double? = null,
    val weightKg: Double? = null,
    val bodyFatPct: Double? = null,
    val activity: ActivityLevel = ActivityLevel.MODERATE,
    val training: Set<TrainingType> = emptySet(),
    val goal: Goal = Goal.MAINTAIN,
    /** Weekly change aimed for when losing or gaining. */
    val rateKgPerWeek: Double = 0.25,
    val notes: String = "",
) {
    val isCompleteForCalculator: Boolean get() = sex != null && birthYear != null && (heightCm ?: 0.0) > 0 && (weightKg ?: 0.0) > 0
}

/** Profile and app preferences, kept in SharedPreferences. */
class ProfileStore(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("profile", Context.MODE_PRIVATE)

    fun load(): Profile = Profile(
        name = p.getString("name", "").orEmpty(),
        sex = p.getString("sex", null)?.let { n -> Sex.entries.firstOrNull { it.name == n } },
        birthYear = p.getInt("birthYear", 0).takeIf { it > 0 },
        heightCm = p.getFloat("heightCm", 0f).toDouble().takeIf { it > 0 },
        weightKg = p.getFloat("weightKg", 0f).toDouble().takeIf { it > 0 },
        bodyFatPct = p.getFloat("bodyFatPct", 0f).toDouble().takeIf { it > 0 },
        activity = p.getString("activity", null)?.let { n -> ActivityLevel.entries.firstOrNull { it.name == n } } ?: ActivityLevel.MODERATE,
        training = p.getStringSet("training", emptySet()).orEmpty().mapNotNull { n -> TrainingType.entries.firstOrNull { it.name == n } }.toSet(),
        goal = p.getString("goal", null)?.let { n -> Goal.entries.firstOrNull { it.name == n } } ?: Goal.MAINTAIN,
        rateKgPerWeek = p.getFloat("rate", 0.25f).toDouble(),
        notes = p.getString("notes", "").orEmpty(),
    )

    fun save(profile: Profile) {
        p.edit()
            .putString("name", profile.name)
            .putString("sex", profile.sex?.name)
            .putInt("birthYear", profile.birthYear ?: 0)
            .putFloat("heightCm", (profile.heightCm ?: 0.0).toFloat())
            .putFloat("weightKg", (profile.weightKg ?: 0.0).toFloat())
            .putFloat("bodyFatPct", (profile.bodyFatPct ?: 0.0).toFloat())
            .putString("activity", profile.activity.name)
            .putStringSet("training", profile.training.map { it.name }.toSet())
            .putString("goal", profile.goal.name)
            .putFloat("rate", profile.rateKgPerWeek.toFloat())
            .putString("notes", profile.notes)
            .apply()
    }
}

/** Switches and keys outside the profile. */
class AppPrefs(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    var hcAutoSync: Boolean
        get() = p.getBoolean("hc_auto_sync", false)
        set(v) = p.edit().putBoolean("hc_auto_sync", v).apply()

    var lastHcSync: String
        get() = p.getString("hc_last_sync", "").orEmpty()
        set(v) = p.edit().putString("hc_last_sync", v).apply()

    /** Free key from api.data.gov; blank = DEMO_KEY (30 searches an hour). */
    var usdaApiKey: String
        get() = p.getString("usda_key", "").orEmpty()
        set(v) = p.edit().putString("usda_key", v.trim()).apply()

    var useHealthConnect: Boolean
        get() = p.getBoolean("src_hc", true)
        set(v) = p.edit().putBoolean("src_hc", v).apply()

    var useSamsung: Boolean
        get() = p.getBoolean("src_samsung", false)
        set(v) = p.edit().putBoolean("src_samsung", v).apply()

    /** The weekly budget: off by default, weeks from Monday. */
    var weekly: WeeklySettings
        get() = WeeklySettings(
            enabled = p.getBoolean(WEEKLY_ON, false),
            weekStart = p.getString(WEEK_START, null)?.let { n -> DayOfWeek.entries.firstOrNull { it.name == n } } ?: DayOfWeek.MONDAY,
        )
        set(v) = p.edit().putBoolean(WEEKLY_ON, v.enabled).putString(WEEK_START, v.weekStart.name).apply()

    /** [weekly] now and after every change (including a backup restore). */
    fun observeWeekly(): Flow<WeeklySettings> = callbackFlow {
        // Any key: Android 10 reports no key for clear() (a backup restore), only the keys written after it.
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(weekly) }
        p.registerOnSharedPreferenceChangeListener(listener)
        trySend(weekly)
        awaitClose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    private companion object {
        const val WEEKLY_ON = "weekly_budget"
        const val WEEK_START = "week_start"
    }

}
