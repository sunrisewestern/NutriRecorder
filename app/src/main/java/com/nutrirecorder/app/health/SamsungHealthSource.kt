package com.nutrirecorder.app.health

import android.app.Activity
import android.content.Context
import com.nutrirecorder.app.data.BodyMeasurementEntity
import com.nutrirecorder.app.data.BodySource
import com.nutrirecorder.app.training.TrainingKind
import com.nutrirecorder.app.training.TrainingSession
import com.samsung.android.sdk.health.data.HealthDataService
import com.samsung.android.sdk.health.data.HealthDataStore
import com.samsung.android.sdk.health.data.data.entries.ExerciseSession
import com.samsung.android.sdk.health.data.permission.AccessType
import com.samsung.android.sdk.health.data.permission.Permission
import com.samsung.android.sdk.health.data.request.DataType
import com.samsung.android.sdk.health.data.request.DataTypes
import com.samsung.android.sdk.health.data.request.InstantTimeFilter
import com.samsung.android.sdk.health.data.request.Ordering
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Reads workouts and body measurements from Samsung Health through the Samsung Health Data SDK
 * (same approach as Run Analyzer). Without a Samsung partnership this needs Samsung Health's
 * "Developer Mode for Data Read" (Settings › About Samsung Health › tap the version 10× › Developer mode).
 */
class SamsungHealthSource(context: Context) {
    private val appContext = context.applicationContext
    private val store: HealthDataStore by lazy { HealthDataService.getStore(appContext) }

    val isInstalled: Boolean
        get() = runCatching { appContext.packageManager.getPackageInfo(PACKAGE, 0); true }.getOrDefault(false)

    val permissions: Set<Permission> = setOf(
        Permission.of(DataTypes.EXERCISE, AccessType.READ),
        Permission.of(DataTypes.BODY_COMPOSITION, AccessType.READ),
        Permission.of(DataTypes.USER_PROFILE, AccessType.READ),
    )

    suspend fun granted(): Set<Permission> = store.getGrantedPermissions(permissions)

    /** Shows Samsung Health's permission screen for what's missing. Returns what is granted now. */
    suspend fun requestPermissions(activity: Activity): Set<Permission> {
        val have = granted()
        return if (have.containsAll(permissions)) have else store.requestPermissions(permissions, activity)
    }

    suspend fun readSessions(since: Instant, until: Instant): List<TrainingSession> {
        if (Permission.of(DataTypes.EXERCISE, AccessType.READ) !in granted()) return emptyList()
        val out = mutableListOf<TrainingSession>()
        var token: String? = null
        do {
            val builder = DataTypes.EXERCISE.readDataRequestBuilder
                .setInstantTimeFilter(InstantTimeFilter.of(since, until))
                .setOrdering(Ordering.ASC)
                .setPageSize(PAGE_SIZE) // sessions carry per-second logs; keep pages small
            token?.let { builder.setPageToken(it) }
            val response = store.readData(builder.build())
            response.dataList.forEach { point ->
                val sessions: List<ExerciseSession> = point.getValue(DataType.ExerciseType.SESSIONS) ?: return@forEach
                sessions.forEach { s ->
                    out += TrainingSession(
                        source = "Samsung Health",
                        start = s.startTime,
                        end = s.endTime,
                        kind = kindOf(s.exerciseType.name),
                        title = s.customTitle ?: point.getValue(DataType.ExerciseType.CUSTOM_TITLE) ?: prettyName(s.exerciseType.name),
                        kcal = s.calories?.toDouble()?.takeIf { it > 0 },
                        distanceM = s.distance?.toDouble()?.takeIf { it > 0 },
                        originPackage = point.dataSource?.appId,
                    )
                }
            }
            token = response.pageToken
        } while (!token.isNullOrEmpty() && out.size < 500)
        return out
    }

    /** Body-composition readings in [since, until), newest first (ids "sh:…"); null without permission (the stored copy is kept). */
    suspend fun readBody(since: Instant, until: Instant): List<BodyMeasurementEntity>? {
        if (Permission.of(DataTypes.BODY_COMPOSITION, AccessType.READ) !in granted()) return null
        val out = mutableListOf<BodyMeasurementEntity>()
        var token: String? = null
        do {
            val builder = DataTypes.BODY_COMPOSITION.readDataRequestBuilder
                .setInstantTimeFilter(InstantTimeFilter.of(since, until))
                .setOrdering(Ordering.DESC)
                .setPageSize(BODY_PAGE_SIZE)
            token?.let { builder.setPageToken(it) }
            val response = store.readData(builder.build())
            response.dataList.forEach { p ->
                fun v(f: com.samsung.android.sdk.health.data.data.Field<Float>) = p.getValue(f)?.toDouble()?.takeIf { it > 0 && it.isFinite() }
                val reading = BodyMeasurementEntity(
                    id = "sh:${p.uid}",
                    source = BodySource.SAMSUNG,
                    measuredAt = p.startTime.toEpochMilli(),
                    epochDay = p.startTime.atZone(p.zoneOffset ?: ZoneId.systemDefault()).toLocalDate().toEpochDay(),
                    weightKg = v(DataType.BodyCompositionType.WEIGHT),
                    bodyFatPct = v(DataType.BodyCompositionType.BODY_FAT),
                    muscleKg = v(DataType.BodyCompositionType.SKELETAL_MUSCLE_MASS),
                    leanKg = v(DataType.BodyCompositionType.FAT_FREE_MASS),
                )
                if (reading.weightKg != null || reading.bodyFatPct != null || reading.muscleKg != null || reading.leanKg != null) out += reading
            }
            token = response.pageToken
        } while (!token.isNullOrEmpty() && out.size < 5000)
        return out
    }

    suspend fun latestBody(): BodyReading {
        val g = granted()
        var weight: Double? = null
        var height: Double? = null
        var bodyFat: Double? = null
        if (Permission.of(DataTypes.BODY_COMPOSITION, AccessType.READ) in g) {
            store.readData(
                DataTypes.BODY_COMPOSITION.readDataRequestBuilder
                    .setInstantTimeFilter(InstantTimeFilter.since(Instant.now().minus(Duration.ofDays(730))))
                    .setOrdering(Ordering.DESC)
                    .setLimit(1)
                    .build(),
            ).dataList.firstOrNull()?.let { p ->
                weight = p.getValue(DataType.BodyCompositionType.WEIGHT)?.toDouble()?.takeIf { it > 0 }
                height = p.getValue(DataType.BodyCompositionType.HEIGHT)?.toDouble()?.takeIf { it > 0 }
                bodyFat = p.getValue(DataType.BodyCompositionType.BODY_FAT)?.toDouble()?.takeIf { it > 0 }
            }
        }
        if (Permission.of(DataTypes.USER_PROFILE, AccessType.READ) in g && (weight == null || height == null)) {
            store.readData(DataTypes.USER_PROFILE.readDataRequestBuilder.build()).dataList.firstOrNull()?.let { u ->
                height = height ?: u.getValue(DataType.UserProfileDataType.HEIGHT)?.toDouble()?.takeIf { it > 0 }
                weight = weight ?: u.getValue(DataType.UserProfileDataType.WEIGHT)?.toDouble()?.takeIf { it > 0 }
            }
        }
        return BodyReading(weight, height, bodyFat, "Samsung Health")
    }

    companion object {
        const val PACKAGE = "com.sec.android.app.shealth"
        private const val PAGE_SIZE = 5
        private const val BODY_PAGE_SIZE = 100

        /** Samsung's PredefinedExerciseType names, e.g. RUNNING, TREADMILL, WEIGHT_MACHINE, CYCLING. */
        fun kindOf(name: String): TrainingKind {
            val n = name.uppercase()
            return when {
                "RUN" in n || "TREADMILL" in n -> TrainingKind.RUN
                "CYCL" in n || "BIK" in n || "SPINNING" in n -> TrainingKind.CYCLE
                "SWIM" in n -> TrainingKind.SWIM
                "WALK" in n || "HIK" in n -> TrainingKind.WALK
                listOf("WEIGHT", "STRENGTH", "DUMBBELL", "BARBELL", "BENCH", "SQUAT", "DEADLIFT", "CIRCUIT", "PULL_UP", "PUSH_UP", "CRUNCH", "PLANK", "LUNGE", "KETTLEBELL").any { it in n } -> TrainingKind.STRENGTH
                else -> TrainingKind.OTHER
            }
        }

        fun prettyName(name: String): String = name.lowercase().replace('_', ' ').replaceFirstChar { it.titlecase() }
    }
}
