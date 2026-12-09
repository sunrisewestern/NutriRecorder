package com.nutrirecorder.app.health

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import com.nutrirecorder.app.data.BodyMeasurementEntity
import com.nutrirecorder.app.data.BodySource
import com.nutrirecorder.app.data.LogEntryEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.training.TrainingKind
import com.nutrirecorder.app.training.TrainingSession
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.reflect.KClass

/** Latest body measurements found in a health store. */
data class BodyReading(val weightKg: Double? = null, val heightCm: Double? = null, val bodyFatPct: Double? = null, val source: String = "")

/**
 * Health Connect: writes the food diary as NutritionRecords, and reads training, activity and
 * body measurements for targets. Every call is safe to make without permission (it just returns
 * nothing); callers check [grantedPermissions] to explain what's missing.
 */
class HealthConnectManager(context: Context) {
    private val appContext = context.applicationContext

    val sdkStatus: Int get() = HealthConnectClient.getSdkStatus(appContext, PROVIDER_PACKAGE)
    val isAvailable: Boolean get() = sdkStatus == HealthConnectClient.SDK_AVAILABLE
    val needsUpdate: Boolean get() = sdkStatus == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED

    private val client: HealthConnectClient by lazy { HealthConnectClient.getOrCreate(appContext, PROVIDER_PACKAGE) }

    suspend fun grantedPermissions(): Set<String> =
        if (isAvailable) runCatching { client.permissionController.getGrantedPermissions() }.getOrDefault(emptySet()) else emptySet()

    fun permissionsToRequest(): Set<String> = buildSet {
        add(WRITE_NUTRITION)
        addAll(READ_PERMISSIONS)
        if (hasFeature(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY)) add(HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY)
    }

    private fun hasFeature(feature: Int): Boolean = isAvailable && runCatching {
        client.features.getFeatureStatus(feature) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
    }.getOrDefault(false)

    fun installIntent(): Intent = Intent(Intent.ACTION_VIEW).apply {
        setPackage("com.android.vending")
        data = Uri.parse("market://details?id=$PROVIDER_PACKAGE&url=healthconnect%3A%2F%2Fonboarding")
        putExtra("overlay", true)
        putExtra("callerId", appContext.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun manageIntent(): Intent {
        val action = if (Build.VERSION.SDK_INT >= 34) "android.health.connect.action.HEALTH_HOME_SETTINGS" else HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS
        return Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    // ---- Writing the diary ----------------------------------------------------------------------

    /** Inserts or updates (same clientRecordId, higher version) one NutritionRecord per entry, in batches. */
    suspend fun upsertNutrition(entries: List<LogEntryEntity>) {
        entries.map(::toRecord).chunked(BATCH).forEach { client.insertRecords(it) }
    }

    suspend fun deleteNutrition(clientRecordIds: List<String>) {
        clientRecordIds.chunked(BATCH).forEach {
            client.deleteRecords(NutritionRecord::class, recordIdsList = emptyList(), clientRecordIdsList = it)
        }
    }

    // ---- Reading training and body data -----------------------------------------------------------

    suspend fun readSessions(since: Instant, until: Instant, granted: Set<String>): List<TrainingSession> {
        if (READ_EXERCISE !in granted) return emptyList()
        val sessions = readAll(ExerciseSessionRecord::class, TimeRangeFilter.between(since, until))
        val canCalories = HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class) in granted
        val canDistance = HealthPermission.getReadPermission(DistanceRecord::class) in granted
        return sessions.takeLast(MAX_SESSION_DETAILS).map { s ->
            val range = TimeRangeFilter.between(s.startTime, s.endTime)
            val metrics = buildSet {
                if (canCalories) add(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)
                if (canDistance) add(DistanceRecord.DISTANCE_TOTAL)
            }
            val agg = if (metrics.isEmpty()) null else runCatching { client.aggregate(AggregateRequest(metrics, range)) }.getOrNull()
            TrainingSession(
                source = "Health Connect",
                start = s.startTime,
                end = s.endTime,
                kind = kindOf(s.exerciseType),
                title = s.title?.takeIf { it.isNotBlank() } ?: exerciseName(s.exerciseType),
                kcal = agg?.get(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)?.inKilocalories?.takeIf { it > 0 },
                distanceM = agg?.get(DistanceRecord.DISTANCE_TOTAL)?.inMeters?.takeIf { it > 0 },
                originPackage = s.metadata.dataOrigin.packageName,
            )
        }
    }

    /** Active energy in [from, to), or null without permission or data. */
    suspend fun activeKcal(from: Instant, to: Instant, granted: Set<String>): Double? {
        if (HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class) !in granted) return null
        return runCatching {
            client.aggregate(AggregateRequest(setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL), TimeRangeFilter.between(from, to)))[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]
                ?.inKilocalories
        }.getOrNull()
    }

    suspend fun steps(from: Instant, to: Instant, granted: Set<String>): Long? {
        if (HealthPermission.getReadPermission(StepsRecord::class) !in granted) return null
        return runCatching {
            client.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), TimeRangeFilter.between(from, to)))[StepsRecord.COUNT_TOTAL]
        }.getOrNull()
    }

    suspend fun latestBody(granted: Set<String>): BodyReading {
        val since = TimeRangeFilter.after(Instant.now().minus(Duration.ofDays(730)))
        suspend fun <T : Record> latest(type: KClass<T>): T? =
            if (HealthPermission.getReadPermission(type) !in granted) null
            else runCatching { client.readRecords(ReadRecordsRequest(type, since, ascendingOrder = false, pageSize = 1)).records.firstOrNull() }.getOrNull()
        return BodyReading(
            weightKg = latest(WeightRecord::class)?.weight?.inKilograms,
            heightCm = latest(HeightRecord::class)?.height?.inMeters?.times(100),
            bodyFatPct = latest(BodyFatRecord::class)?.percentage?.value,
            source = "Health Connect",
        )
    }

    /**
     * Weight, body fat and lean mass in [since, until), newest first, by id prefix ("hc:w:", "hc:f:",
     * "hc:l:"). Only the types that may be read are in the map, so the stored copy of the others is kept.
     */
    suspend fun readBody(since: Instant, until: Instant, granted: Set<String>): Map<String, List<BodyMeasurementEntity>> {
        val range = TimeRangeFilter.between(since, until)
        suspend fun <T : Record> read(prefix: String, type: KClass<T>, time: (T) -> Instant, offset: (T) -> ZoneOffset?, fill: (BodyMeasurementEntity, T) -> BodyMeasurementEntity?): Pair<String, List<BodyMeasurementEntity>>? {
            if (HealthPermission.getReadPermission(type) !in granted) return null
            return prefix to readAll(type, range, limit = 5000, ascending = false).mapNotNull { r ->
                val t = time(r)
                fill(
                    BodyMeasurementEntity(
                        id = prefix + r.metadata.id,
                        source = BodySource.HEALTH_CONNECT,
                        measuredAt = t.toEpochMilli(),
                        epochDay = t.atZone(offset(r) ?: ZoneId.systemDefault()).toLocalDate().toEpochDay(),
                    ),
                    r,
                )
            }
        }
        fun ok(v: Double) = v.takeIf { it > 0 && it.isFinite() }
        return listOfNotNull(
            read("hc:w:", WeightRecord::class, { it.time }, { it.zoneOffset }) { e, r -> ok(r.weight.inKilograms)?.let { e.copy(weightKg = it) } },
            read("hc:f:", BodyFatRecord::class, { it.time }, { it.zoneOffset }) { e, r -> ok(r.percentage.value)?.let { e.copy(bodyFatPct = it) } },
            read("hc:l:", LeanBodyMassRecord::class, { it.time }, { it.zoneOffset }) { e, r -> ok(r.mass.inKilograms)?.let { e.copy(leanKg = it) } },
        ).toMap()
    }

    private suspend fun <T : Record> readAll(type: KClass<T>, range: TimeRangeFilter, limit: Int = 2000, ascending: Boolean = true): List<T> {
        val out = mutableListOf<T>()
        var token: String? = null
        do {
            val resp = client.readRecords(ReadRecordsRequest(type, range, ascendingOrder = ascending, pageToken = token))
            out += resp.records
            token = resp.pageToken
        } while (!token.isNullOrEmpty() && out.size < limit)
        return out
    }

    companion object {
        const val PROVIDER_PACKAGE = "com.google.android.apps.healthdata"
        private const val BATCH = 100
        private const val MAX_SESSION_DETAILS = 60

        val WRITE_NUTRITION = HealthPermission.getWritePermission(NutritionRecord::class)
        val READ_EXERCISE = HealthPermission.getReadPermission(ExerciseSessionRecord::class)
        val READ_PERMISSIONS = setOf(
            READ_EXERCISE,
            HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
            HealthPermission.getReadPermission(DistanceRecord::class),
            HealthPermission.getReadPermission(StepsRecord::class),
            HealthPermission.getReadPermission(WeightRecord::class),
            HealthPermission.getReadPermission(HeightRecord::class),
            HealthPermission.getReadPermission(BodyFatRecord::class),
            HealthPermission.getReadPermission(LeanBodyMassRecord::class),
        )

        // Health Connect rejects records outside its limits; keep values inside them.
        private const val MAX_GRAMS = 100_000.0
        private const val MAX_KCAL = 100_000.0

        fun mealType(slot: MealSlot): Int = when (slot) {
            MealSlot.BREAKFAST -> MealType.MEAL_TYPE_BREAKFAST
            MealSlot.LUNCH -> MealType.MEAL_TYPE_LUNCH
            MealSlot.DINNER -> MealType.MEAL_TYPE_DINNER
            MealSlot.SNACK -> MealType.MEAL_TYPE_SNACK
        }

        private fun grams(v: Double?): Mass? = v?.takeIf { it.isFinite() && it >= 0 }?.let { Mass.grams(it.coerceAtMost(MAX_GRAMS)) }

        fun toRecord(e: LogEntryEntity): NutritionRecord {
            val start = Instant.ofEpochMilli(e.loggedAt)
            val offset = ZoneOffset.ofTotalSeconds(e.zoneOffsetSec)
            val n = e.nutrients.sanitized()
            return NutritionRecord(
                startTime = start,
                startZoneOffset = offset,
                endTime = start.plusSeconds(60),
                endZoneOffset = offset,
                metadata = Metadata.manualEntry(e.hcClientId, e.version),
                name = e.name.take(1000),
                mealType = mealType(e.slot),
                energy = Energy.kilocalories(n.kcal.coerceAtMost(MAX_KCAL)),
                protein = grams(n.protein),
                totalCarbohydrate = grams(n.carbs),
                totalFat = grams(n.fat),
                dietaryFiber = grams(n.fiber),
                sugar = grams(n.sugar),
                sodium = grams(n.sodiumMg?.div(1000)),
            )
        }

        fun kindOf(type: Int): TrainingKind = when (type) {
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> TrainingKind.RUN
            ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING, ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING,
            ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS, ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> TrainingKind.STRENGTH
            ExerciseSessionRecord.EXERCISE_TYPE_BIKING, ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> TrainingKind.CYCLE
            ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL, ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> TrainingKind.SWIM
            ExerciseSessionRecord.EXERCISE_TYPE_WALKING, ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> TrainingKind.WALK
            else -> TrainingKind.OTHER
        }

        private fun exerciseName(type: Int): String = when (kindOf(type)) {
            TrainingKind.RUN -> "Run"
            TrainingKind.STRENGTH -> "Strength training"
            TrainingKind.CYCLE -> "Ride"
            TrainingKind.SWIM -> "Swim"
            TrainingKind.WALK -> "Walk"
            TrainingKind.OTHER -> "Workout"
        }
    }
}
