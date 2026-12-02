package com.nutrirecorder.app.widget

import android.content.Context
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.ui.theme.ThemeConfig
import java.text.NumberFormat
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/** Today's numbers for the home-screen widgets. [target] is null when no targets are set. */
data class WidgetDay(
    val day: LocalDate,
    val eaten: Nutrients,
    val target: Nutrients?,
) {
    /** Rounded like the numbers shown, so 0.3 kcal past the target never reads "0 kcal over". */
    val remaining: Int? get() = target?.let { (it.kcal - eaten.kcal).roundToInt() }

    /** Same rule as the calorie ring on Today: red once more than 5 % over. */
    val over: Boolean get() = target != null && eaten.kcal > target.kcal * 1.05

    /** Ring fill, 0..1 (0 without a target). */
    val fraction: Float get() = target?.kcal?.takeIf { it > 0 }?.let { (eaten.kcal / it).toFloat().coerceIn(0f, 1f) } ?: 0f

    /** The big number: kcal left (or over), or kcal eaten when there is no target. */
    val headline: String get() = kcal(remaining?.let { abs(it).toDouble() } ?: eaten.kcal)

    /** The words under [headline]. */
    val headlineLabel: String get() {
        val r = remaining
        return when {
            r == null -> "kcal eaten"
            r >= 0 -> "kcal left"
            else -> "kcal over"
        }
    }

    /** Eaten more than the target at all (the label turns red; the ring only past 5 %). */
    val isOverTarget: Boolean get() = (remaining ?: 0) < 0

    companion object {
        /** Reads today's entries and target. Runs on the caller's dispatcher (Room suspends). */
        suspend fun load(context: Context, day: LocalDate = LocalDate.now()): WidgetDay {
            val repo = (context.applicationContext as NutriApp).repository
            val eaten = Nutrients.sum(repo.entriesBetween(day, day).map { it.nutrients })
            val t = repo.resolvedTarget(day)
            return WidgetDay(day, eaten, t?.let { Nutrients(it.kcal, it.protein, it.carbs, it.fat, it.fiber) })
        }

        /** "1,240" in the user's locale. */
        fun kcal(v: Double): String = NumberFormat.getIntegerInstance().format(v.roundToInt())

        fun grams(v: Double): String = v.roundToInt().toString()
    }
}

/** Everything one widget render needs: the numbers, the app's colour theme and the widget style. */
data class WidgetState(val day: WidgetDay, val theme: ThemeConfig, val style: WidgetStyle = WidgetStyle()) {
    companion object {
        suspend fun load(context: Context): WidgetState =
            WidgetState(WidgetDay.load(context), ThemeConfig.load(context), WidgetStyle.load(context))
    }
}
