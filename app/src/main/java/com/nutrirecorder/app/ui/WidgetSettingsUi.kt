package com.nutrirecorder.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nutrirecorder.app.ui.theme.CarbsColor
import com.nutrirecorder.app.ui.theme.FatColor
import com.nutrirecorder.app.ui.theme.ProteinColor
import com.nutrirecorder.app.ui.theme.ThemeConfig
import com.nutrirecorder.app.ui.theme.ThemePreset
import com.nutrirecorder.app.widget.WidgetBackground
import com.nutrirecorder.app.widget.WidgetColors
import com.nutrirecorder.app.widget.WidgetCorners
import com.nutrirecorder.app.widget.WidgetStyle
import kotlin.math.roundToInt

/** Settings → Home-screen widgets: background, opacity, colours and corners, with a live preview. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WidgetStyleCard(theme: ThemeConfig, style: WidgetStyle, onChange: (WidgetStyle, Boolean) -> Unit, onTheme: (ThemeConfig) -> Unit) {
    SectionCard("Home-screen widgets", subtitle = "Applies to every NutriRecorder widget on your home screen.") {
        WidgetPreview(theme, style)

        Label("Background")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WidgetBackground.entries.forEach { b ->
                FilterChip(
                    selected = style.background == b,
                    onClick = { onChange(style.copy(background = b), true) },
                    label = { Text(b.label) },
                    modifier = Modifier.testTag("widget_bg_${b.name}"),
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Background opacity", Modifier.weight(1f))
            Text("${style.opacity} %", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("widget_opacity_value"))
        }
        Slider(
            value = style.opacity.toFloat(),
            onValueChange = { onChange(style.copy(opacity = (it / 5).roundToInt() * 5), false) },
            onValueChangeFinished = { onChange(style, true) },
            valueRange = 0f..100f,
            steps = 19,
            modifier = Modifier.testTag("widget_opacity_slider"),
        )

        Label("Ring and button colours")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = style.palette == null,
                onClick = { onChange(style.copy(palette = null), true) },
                label = { Text("Same as app") },
                leadingIcon = { Swatch(theme.activePrimary, theme.activeSecondary, theme.activeTertiary) },
                modifier = Modifier.testTag("widget_palette_APP"),
            )
            ThemePreset.selectablePresets.forEach { p ->
                FilterChip(
                    selected = style.palette == p,
                    onClick = { onChange(style.copy(palette = p), true) },
                    label = { Text(p.title) },
                    leadingIcon = { Swatch(p.primary, p.secondary, p.tertiary) },
                    modifier = Modifier.testTag("widget_palette_${p.name}"),
                )
            }
        }

        Label("Calorie ring")
        // Shared with the app's ring (Settings → Appearance).
        RingStyleChips(theme, onTheme)

        Label("Corners")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WidgetCorners.entries.forEach { c ->
                FilterChip(
                    selected = style.corners == c,
                    onClick = { onChange(style.copy(corners = c), true) },
                    label = { Text(c.label) },
                    modifier = Modifier.testTag("widget_corners_${c.name}"),
                )
            }
        }
    }
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = modifier.padding(top = 4.dp))

@Composable
private fun Swatch(a: Color, b: Color, c: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        listOf(a, b, c).forEach { Box(Modifier.size(8.dp).clip(CircleShape).background(it)) }
    }
}

/** The preview's sample day (the same numbers as the widget picker previews). */
private val SampleDay = com.nutrirecorder.app.data.Nutrients(1240.0, 82.0, 130.0, 41.0)

/** The 4×1 widget with sample numbers, on a stand-in wallpaper so the opacity shows. */
@Composable
private fun WidgetPreview(theme: ThemeConfig, style: WidgetStyle) {
    val widget = WidgetColors(theme, style)
    val c = widget.preview(isSystemInDarkTheme())
    val wallpaper = Brush.linearGradient(listOf(Color(0xFF3B5BDB), Color(0xFF7C3AED), Color(0xFFF59E0B)))
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(wallpaper).padding(horizontal = 16.dp, vertical = 20.dp)
            .semantics { contentDescription = "Widget preview" }
            .testTag("widget_style_preview"),
    ) {
        Row(
            Modifier.fillMaxWidth().height(76.dp)
                .clip(RoundedCornerShape(widget.cornerRadius))
                .background(c.background)
                .padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(Modifier.size(48.dp)) {
                val stroke = 5.5.dp.toPx()
                val inset = stroke / 2
                val arc = Size(size.width - stroke, size.height - stroke)
                drawArc(c.track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(stroke))
                val shares = if (widget.ringByMacros) SampleDay.macroShares else null
                if (shares != null) {
                    var start = -90f
                    listOf(shares.first to ProteinColor, shares.second to CarbsColor, shares.third to FatColor).forEach { (share, col) ->
                        val sweep = 212f * share.toFloat()
                        drawArc(col, start, sweep, false, Offset(inset, inset), arc, style = Stroke(stroke))
                        start += sweep
                    }
                } else {
                    rotate(-90f) {
                        drawArc(
                            Brush.sweepGradient(listOf(widget.primary, widget.secondary, widget.tertiary, widget.primary)),
                            0f, 212f, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("860", color = c.text, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(4.dp))
                    Text("kcal left", color = c.muted, fontSize = 12.sp)
                }
                Row {
                    listOf(Triple("P", " 82/140", ProteinColor), Triple("C", " 130/220", CarbsColor), Triple("F", " 41/70", FatColor)).forEach { (l, v, col) ->
                        Text(l, color = col, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Text(v, color = c.text, fontSize = 11.sp)
                        Spacer(Modifier.width(9.dp))
                    }
                }
            }
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(widget.buttonRadius)).background(c.button), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Add, null, tint = c.accent)
            }
        }
    }
}
