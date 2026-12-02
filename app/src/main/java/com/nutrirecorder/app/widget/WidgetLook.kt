package com.nutrirecorder.app.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.glance.unit.ColorProvider
import com.nutrirecorder.app.ui.theme.CarbsColor
import com.nutrirecorder.app.ui.theme.DarkOnSurface
import com.nutrirecorder.app.ui.theme.DarkOnSurfaceVariant
import com.nutrirecorder.app.ui.theme.DarkOutline
import com.nutrirecorder.app.ui.theme.DarkSurface
import com.nutrirecorder.app.ui.theme.DarkSurfaceVariant
import com.nutrirecorder.app.ui.theme.FatColor
import com.nutrirecorder.app.ui.theme.FiberColor
import com.nutrirecorder.app.ui.theme.LightOnSurface
import com.nutrirecorder.app.ui.theme.LightOnSurfaceVariant
import com.nutrirecorder.app.ui.theme.LightOutlineVariant
import com.nutrirecorder.app.ui.theme.LightSurface
import com.nutrirecorder.app.ui.theme.LightSurfaceVariant
import com.nutrirecorder.app.ui.theme.ProteinColor
import com.nutrirecorder.app.ui.theme.ThemeConfig
import com.nutrirecorder.app.ui.theme.ThemeMode
import com.nutrirecorder.app.ui.theme.RingStyle
import androidx.glance.color.ColorProvider as dayNight

/**
 * Widget colours: the widget style setting (background, opacity, palette, corners) on top of the
 * app's theme. Dark, light, or following the launcher's day/night mode.
 */
class WidgetColors(private val theme: ThemeConfig, val style: WidgetStyle = WidgetStyle()) {
    private enum class Mode { LIGHT, DARK, DAY_NIGHT }

    private val mode = when (style.background) {
        WidgetBackground.APP -> when (theme.mode) {
            ThemeMode.SYSTEM -> Mode.DAY_NIGHT
            ThemeMode.DARK -> Mode.DARK
            ThemeMode.LIGHT -> Mode.LIGHT
        }
        WidgetBackground.SYSTEM -> Mode.DAY_NIGHT
        WidgetBackground.DARK, WidgetBackground.BLACK -> Mode.DARK
        WidgetBackground.LIGHT -> Mode.LIGHT
    }

    private fun pick(light: Color, dark: Color): ColorProvider = when (mode) {
        Mode.DAY_NIGHT -> dayNight(day = light, night = dark)
        Mode.DARK -> ColorProvider(dark)
        Mode.LIGHT -> ColorProvider(light)
    }

    private val darkSurface = when {
        style.background == WidgetBackground.BLACK -> Color.Black
        style.background == WidgetBackground.APP && theme.amoledBlack -> Color(0xFF070A10)
        else -> DarkSurface
    }
    private val alpha = style.opacity.coerceIn(0, 100) / 100f
    // Buttons stay visible on a see-through widget.
    private val buttonAlpha = alpha.coerceAtLeast(0.55f)

    val primary: Color = style.palette?.primary ?: theme.activePrimary
    val secondary: Color = style.palette?.secondary ?: theme.activeSecondary
    val tertiary: Color = style.palette?.tertiary ?: theme.activeTertiary

    val background = pick(LightSurface.copy(alpha = alpha), darkSurface.copy(alpha = alpha))
    val text = pick(LightOnSurface, DarkOnSurface)
    val muted = pick(LightOnSurfaceVariant, DarkOnSurfaceVariant)
    val track = pick(LightOutlineVariant, DarkOutline)
    val button = pick(LightSurfaceVariant.copy(alpha = buttonAlpha), DarkSurfaceVariant.copy(alpha = buttonAlpha))
    val error = pick(Color(0xFFDC2626), Color(0xFFFF6B6B))
    /** The palette's main colour, darkened on light backgrounds the same way the app's light theme does. */
    private val lightAccent = primary.let { if (it.luminance() > 0.45f) blend(it, Color.Black, 0.22f) else it }
    val accent = pick(lightAccent, primary)

    val protein = ColorProvider(ProteinColor)
    val carbs = ColorProvider(CarbsColor)
    val fat = ColorProvider(FatColor)
    val fiber = ColorProvider(FiberColor)

    /** The "Macro split" ring setting (shared with the app's ring). */
    val ringByMacros: Boolean = theme.ringStyle == RingStyle.MACROS

    val cornerRadius: Dp = style.corners.radiusDp.dp
    val buttonRadius: Dp = (style.corners.radiusDp * 0.55f).coerceIn(4f, 12f).dp

    /** Plain colours for the in-app preview in Settings; [systemNight] settles "Follow phone". */
    fun preview(systemNight: Boolean): WidgetPreviewColors {
        val night = when (mode) {
            Mode.DARK -> true
            Mode.LIGHT -> false
            Mode.DAY_NIGHT -> systemNight
        }
        return if (night) {
            WidgetPreviewColors(darkSurface.copy(alpha = alpha), DarkOnSurface, DarkOnSurfaceVariant, DarkSurfaceVariant.copy(alpha = buttonAlpha), primary, DarkOutline)
        } else {
            WidgetPreviewColors(LightSurface.copy(alpha = alpha), LightOnSurface, LightOnSurfaceVariant, LightSurfaceVariant.copy(alpha = buttonAlpha), lightAccent, LightOutlineVariant)
        }
    }

    /** Ring track baked into the bitmap: a neutral see-through grey when it must suit both modes. */
    val ringTrackArgb: Int = when (mode) {
        Mode.DARK -> DarkOutline.toArgb()
        Mode.LIGHT -> LightOutlineVariant.toArgb()
        Mode.DAY_NIGHT -> Color(0x5594A3B8).toArgb()
    }

    private fun blend(a: Color, b: Color, t: Float) = Color(
        red = a.red * (1 - t) + b.red * t,
        green = a.green * (1 - t) + b.green * t,
        blue = a.blue * (1 - t) + b.blue * t,
    )
}

data class WidgetPreviewColors(
    val background: Color,
    val text: Color,
    val muted: Color,
    val button: Color,
    val accent: Color,
    val track: Color,
)

/** The calorie ring as a bitmap (widgets can't draw arcs), with the same gradient as the app's ring. */
object RingBitmap {
    /** The protein/carbs/fat split when the ring is set to "Macro split" and the day has macros. */
    fun splitShares(day: WidgetDay, colors: WidgetColors): Triple<Double, Double, Double>? =
        if (colors.ringByMacros) day.eaten.macroShares else null

    private val Over = Color(0xFFFF5252).toArgb()

    fun draw(sizePx: Int, strokePx: Float, day: WidgetDay, colors: WidgetColors): Bitmap {
        val size = sizePx.coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val inset = strokePx / 2
        val rect = RectF(inset, inset, size - inset, size - inset)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokePx
            strokeCap = Paint.Cap.ROUND
            color = colors.ringTrackArgb
        }
        canvas.drawArc(rect, 0f, 360f, false, paint)
        val fraction = day.fraction
        val shares = splitShares(day, colors)
        if (shares != null) {
            // Without a target the split still shows, as a full ring.
            val total = 360f * (if (day.target == null && day.eaten.kcal > 0) 1f else fraction)
            paint.strokeCap = Paint.Cap.BUTT
            var start = -90f
            listOf(shares.first to ProteinColor, shares.second to CarbsColor, shares.third to FatColor).forEach { (share, color) ->
                val sweep = total * share.toFloat()
                if (sweep > 0f) {
                    paint.color = color.toArgb()
                    canvas.drawArc(rect, start, sweep, false, paint)
                }
                start += sweep
            }
        } else if (fraction > 0f) {
            val c = size / 2f
            val p = colors.primary.toArgb()
            val s = colors.secondary.toArgb()
            val t = colors.tertiary.toArgb()
            val stops = if (day.over) intArrayOf(t, Over, t) else intArrayOf(p, s, t, p)
            paint.shader = SweepGradient(c, c, stops, null).apply { setLocalMatrix(Matrix().apply { setRotate(-90f, c, c) }) }
            paint.color = p
            canvas.drawArc(rect, -90f, 360f * fraction, false, paint)
        }
        return bmp
    }
}
