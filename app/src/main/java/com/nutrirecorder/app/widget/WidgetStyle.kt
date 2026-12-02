package com.nutrirecorder.app.widget

import android.content.Context
import com.nutrirecorder.app.ui.theme.ThemePreset

/** The widgets' background colour. */
enum class WidgetBackground(val label: String) {
    APP("Same as app"),
    SYSTEM("Follow phone"),
    DARK("Dark"),
    LIGHT("Light"),
    BLACK("Black"),
}

enum class WidgetCorners(val label: String, val radiusDp: Int) {
    SQUARE("Square", 0),
    SMALL("Small", 12),
    ROUNDED("Rounded", 22),
    ROUND("Extra round", 32),
}

/**
 * How the home-screen widgets look (one setting for all three). Kept in the "ui_settings"
 * preferences next to the app theme, so it is part of backups.
 */
data class WidgetStyle(
    val background: WidgetBackground = WidgetBackground.APP,
    /** Background opacity in percent: 0 = fully see-through, 100 = solid. */
    val opacity: Int = 100,
    /** Ring and button colours; null = the app's palette. */
    val palette: ThemePreset? = null,
    val corners: WidgetCorners = WidgetCorners.ROUNDED,
) {
    companion object {
        private const val PREFS = "ui_settings"
        private const val KEY_BACKGROUND = "widget_background"
        private const val KEY_OPACITY = "widget_opacity"
        private const val KEY_PALETTE = "widget_palette"
        private const val KEY_CORNERS = "widget_corners"

        fun load(context: Context): WidgetStyle {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return WidgetStyle(
                background = p.getString(KEY_BACKGROUND, null)?.let { runCatching { WidgetBackground.valueOf(it) }.getOrNull() } ?: WidgetBackground.APP,
                opacity = p.getInt(KEY_OPACITY, 100).coerceIn(0, 100),
                palette = p.getString(KEY_PALETTE, null)?.let { runCatching { ThemePreset.valueOf(it) }.getOrNull() }?.takeIf { it != ThemePreset.CUSTOM },
                corners = p.getString(KEY_CORNERS, null)?.let { runCatching { WidgetCorners.valueOf(it) }.getOrNull() } ?: WidgetCorners.ROUNDED,
            )
        }

        fun save(context: Context, s: WidgetStyle) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_BACKGROUND, s.background.name)
                .putInt(KEY_OPACITY, s.opacity.coerceIn(0, 100))
                .putString(KEY_PALETTE, s.palette?.name)
                .putString(KEY_CORNERS, s.corners.name)
                .apply()
        }
    }
}
