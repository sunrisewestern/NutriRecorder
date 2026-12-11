package com.nutrirecorder.app.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

enum class FoodSource(val label: String) {
    CUSTOM("My food"),
    OFF("Open Food Facts"),
    USDA("USDA"),
    AI("AI estimate"),
}

enum class MealSlot(val label: String, val defaultTime: LocalTime) {
    BREAKFAST("Breakfast", LocalTime.of(8, 0)),
    LUNCH("Lunch", LocalTime.of(12, 30)),
    DINNER("Dinner", LocalTime.of(19, 0)),
    SNACK("Snacks", LocalTime.of(15, 30));

    companion object {
        /** A sensible slot for something logged right now. */
        fun forTime(t: LocalTime): MealSlot = when (t.hour) {
            in 4..10 -> BREAKFAST
            in 11..14 -> LUNCH
            in 17..21 -> DINNER
            else -> SNACK
        }
    }
}

enum class EntrySource { FOOD, MEAL, PHOTO, QUICK }

enum class PortionUnit { GRAM, SERVING }

/**
 * A food in the user's library: their own foods, and foods from the online databases that
 * they logged or saved. Nutrients are per 100 g when [per100g], otherwise per one serving
 * ([servingGrams] may then be unknown).
 */
@Entity(
    tableName = "foods",
    // Online foods are stored once; custom foods have no sourceId (NULLs never collide).
    indices = [Index(value = ["source", "sourceId"], unique = true), Index("name"), Index("barcode")],
)
data class FoodEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val brand: String = "",
    val source: FoodSource = FoodSource.CUSTOM,
    val sourceId: String? = null,
    val per100g: Boolean = true,
    @Embedded val nutrients: Nutrients,
    val servingGrams: Double? = null,
    val servingLabel: String = "",
    val favorite: Boolean = false,
    val useCount: Int = 0,
    val lastUsedAt: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    /** Its thumbnail, a small JPEG in [com.nutrirecorder.app.ui.Photos.thumbDir]. */
    val photoPath: String? = null,
    /** Last edit of the food itself (not favouriting or logging). 0 for foods from before database version 4. */
    @androidx.room.ColumnInfo(defaultValue = "0") val updatedAt: Long = System.currentTimeMillis(),
    /**
     * The product barcode that finds this food when scanned (at most one food holds a code; see
     * [NutriRepository.saveFood]). Custom foods from before database version 8 kept theirs in [sourceId].
     */
    val barcode: String? = null,
) {
    /** Units this food can be measured in. */
    val units: List<PortionUnit>
        get() = when {
            per100g && (servingGrams ?: 0.0) > 0 -> listOf(PortionUnit.GRAM, PortionUnit.SERVING)
            per100g -> listOf(PortionUnit.GRAM)
            (servingGrams ?: 0.0) > 0 -> listOf(PortionUnit.SERVING, PortionUnit.GRAM)
            else -> listOf(PortionUnit.SERVING)
        }

    val defaultUnit: PortionUnit get() = units.first()

    /** Grams for [amount] of [unit], or null when the weight of a serving is unknown. */
    fun gramsFor(amount: Double, unit: PortionUnit): Double? = when (unit) {
        PortionUnit.GRAM -> amount
        PortionUnit.SERVING -> servingGrams?.takeIf { it > 0 }?.let { it * amount }
    }

    fun nutrientsFor(amount: Double, unit: PortionUnit): Nutrients {
        val factor = if (per100g) {
            (gramsFor(amount, unit) ?: return Nutrients.ZERO) / 100.0
        } else when (unit) {
            PortionUnit.SERVING -> amount
            PortionUnit.GRAM -> servingGrams?.takeIf { it > 0 }?.let { amount / it } ?: return Nutrients.ZERO
        }
        return nutrients.scale(factor)
    }

    fun portionLabel(amount: Double, unit: PortionUnit): String = when (unit) {
        PortionUnit.GRAM -> "${fmt(amount)} g"
        PortionUnit.SERVING -> {
            val what = servingLabel.ifBlank { "serving" }
            val grams = gramsFor(amount, unit)?.let { " (${fmt(it)} g)" }.orEmpty()
            if (amount == 1.0) "1 × $what$grams" else "${fmt(amount)} × $what$grams"
        }
    }
}

/** A reusable meal or recipe. [servings] is how many portions the whole recipe makes. */
@Entity(tableName = "meals")
data class MealEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val notes: String = "",
    val servings: Double = 1.0,
    val favorite: Boolean = false,
    val useCount: Int = 0,
    val lastUsedAt: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** Its thumbnail, a small JPEG in [com.nutrirecorder.app.ui.Photos.thumbDir]. */
    val photoPath: String? = null,
)

/** One ingredient of a meal, stored as a snapshot so later edits to the food don't change the meal. */
@Entity(
    tableName = "meal_items",
    foreignKeys = [ForeignKey(entity = MealEntity::class, parentColumns = ["id"], childColumns = ["mealId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("mealId")],
)
data class MealItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mealId: Long,
    val position: Int,
    val name: String,
    val amountLabel: String = "",
    val grams: Double? = null,
    @Embedded val nutrients: Nutrients,
    /** The library food it came from, if any (not a foreign key: deleting the food keeps the meal). */
    val foodId: Long? = null,
)

data class MealWithItems(val meal: MealEntity, val items: List<MealItemEntity>) {
    val total: Nutrients get() = Nutrients.sum(items.map { it.nutrients })
    val perServing: Nutrients get() = total.scale(1.0 / meal.servings.coerceAtLeast(0.01))
}

/**
 * One line in the food diary.
 *
 * Health Connect: each entry is one NutritionRecord with clientRecordId [hcClientId] (a UUID,
 * so ids never collide after a reinstall). [version] goes up on every change and is used as the
 * record's clientRecordVersion; the entry needs writing while [version] > [hcSyncedVersion].
 */
@Entity(
    tableName = "entries",
    indices = [Index("epochDay"), Index(value = ["hcClientId"], unique = true)],
)
data class LogEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val epochDay: Long,
    val slot: MealSlot,
    /** When it was eaten; always inside [epochDay] in the zone it was logged in. */
    val loggedAt: Long,
    val zoneOffsetSec: Int,
    val name: String,
    val amountLabel: String = "",
    val grams: Double? = null,
    @Embedded val nutrients: Nutrients,
    val source: EntrySource = EntrySource.QUICK,
    /** Food or meal id this came from (not a foreign key). */
    val refId: Long? = null,
    val photoPath: String? = null,
    val hcClientId: String = UUID.randomUUID().toString(),
    val version: Long = System.currentTimeMillis(),
    val hcSyncedVersion: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val date: LocalDate get() = LocalDate.ofEpochDay(epochDay)
    val needsHcWrite: Boolean get() = version > hcSyncedVersion

    companion object {
        /** Next clientRecordVersion: strictly increasing even if the clock goes backwards. */
        fun nextVersion(previous: Long, now: Long = System.currentTimeMillis()): Long = maxOf(previous + 1, now)

        /**
         * The moment to record for food eaten on [day] in [slot]: now when logging for today,
         * otherwise the slot's usual time on that day.
         */
        fun timeFor(day: LocalDate, slot: MealSlot, zone: ZoneId = ZoneId.systemDefault(), now: Instant = Instant.now()): Instant {
            val today = now.atZone(zone).toLocalDate()
            return if (day == today) now else day.atTime(slot.defaultTime).atZone(zone).toInstant()
        }
    }
}

/** A Health Connect record to delete (its diary entry is already gone). Cleared once the delete succeeds. */
@Entity(tableName = "hc_pending_deletes")
data class HcPendingDelete(
    @PrimaryKey val clientRecordId: String,
    val queuedAt: Long = System.currentTimeMillis(),
)

enum class TargetSource(val label: String) { MANUAL("Set by you"), CALCULATED("Calculator"), AI("AI suggestion") }

/**
 * Daily targets from [effectiveFromDay] on, until the next row. Keeping the history means past
 * days are compared with the targets that applied then.
 */
@Entity(tableName = "targets")
data class TargetEntity(
    @PrimaryKey val effectiveFromDay: Long,
    val kcal: Double,
    val protein: Double,
    val carbs: Double,
    val fat: Double,
    val fiber: Double? = null,
    val source: TargetSource = TargetSource.MANUAL,
    /** Why: the calculator's notes or the AI's explanation (markdown). */
    val note: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    /** Weekday changes on top of these values ([WeekdayPlan] as JSON); empty = every day the same. */
    @androidx.room.ColumnInfo(defaultValue = "")
    val weekdays: String = "",
) {
    val weekdayPlan: WeekdayPlan get() = WeekdayPlan.decode(weekdays)
}

/**
 * The target for one single day (an AI adjustment or your own change), replacing that day's plan.
 * Deleting it puts the day back on the plan.
 */
@Entity(tableName = "day_targets")
data class DayTargetEntity(
    @PrimaryKey val epochDay: Long,
    val kcal: Double,
    val protein: Double,
    val carbs: Double,
    val fat: Double,
    val fiber: Double? = null,
    val source: TargetSource = TargetSource.MANUAL,
    /** Why (the AI's reason or your note). */
    val note: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    /**
     * The weekly budget's share already in these numbers when they were set (kcal; 0 without it).
     * With the budget on, the day takes the week's current share in its place, so it follows the week.
     */
    @androidx.room.ColumnInfo(defaultValue = "0")
    val weeklyKcal: Double = 0.0,
)

/** A library food's or meal's thumbnail. */
data class Thumb(val id: Long, val photoPath: String)

/** Totals for one day, as returned by the trends query. */
data class DayTotal(
    val epochDay: Long,
    val kcal: Double,
    val protein: Double,
    val carbs: Double,
    val fat: Double,
    val fiber: Double?,
    val entries: Int,
)
