package com.nutrirecorder.app.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.nutrirecorder.app.R
import kotlinx.coroutines.flow.mapNotNull
import java.time.format.DateTimeFormatter

// ---- The three widgets ------------------------------------------------------------------------

/** 4×1: small ring, kcal left, protein/carbs/fat, and a + button for the Add sheet. */
class BarWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) = render(context) { BarContent(it) }
}

/** 4×2: date header, ring, four macro bars, and Photo / Scan / Search / Quick shortcuts. */
class DashboardWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) = render(context) { DashboardContent(it) }
}

/** 2×2: large ring with kcal left and three small macro bars. */
class RingWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) = render(context) { RingContent(it) }
}

class BarWidgetReceiver : TodayWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = BarWidget() }
class DashboardWidgetReceiver : TodayWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = DashboardWidget() }
class RingWidgetReceiver : TodayWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = RingWidget() }

abstract class TodayWidgetReceiver : GlanceAppWidgetReceiver() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // A new day starts at zero even when the app isn't running.
        WidgetRefresher.scheduleMidnight(context)
    }
}

/**
 * Loads today's numbers, then keeps the widget showing the latest ones: every
 * [WidgetRefresher.refresh] (a diary or target change, the theme, midnight) reloads them.
 */
private suspend fun GlanceAppWidget.render(context: Context, content: @Composable (WidgetState) -> Unit): Nothing {
    val initial = WidgetState.load(context)
    // A failed read keeps the last numbers instead of ending the widget's updates.
    val updates = WidgetRefresher.tick.mapNotNull { runCatching { WidgetState.load(context) }.getOrNull() }
    provideContent {
        val state by remember { updates }.collectAsState(initial)
        content(state)
    }
}

// ---- Layouts ------------------------------------------------------------------------------------

@Composable
fun BarContent(s: WidgetState) {
    val c = WidgetColors(s.theme, s.style)
    val d = s.day
    val ringDp = (LocalSize.current.height - 24.dp).coerceIn(32.dp, 56.dp)
    Row(
        WidgetFrame(c, WidgetAction.TODAY, "widget_bar").padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ring(s, c, ringDp)
        Spacer(GlanceModifier.width(12.dp))
        Column(GlanceModifier.defaultWeight()) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(d.headline, style = TextStyle(c.text, fontSize = 18.sp, fontWeight = FontWeight.Medium), modifier = GlanceModifier.semantics { testTag = "widget_headline" })
                Spacer(GlanceModifier.width(4.dp))
                Text(d.headlineLabel, style = TextStyle(if (d.isOverTarget) c.error else c.muted, fontSize = 12.sp), modifier = GlanceModifier.semantics { testTag = "widget_headline_label" })
            }
            Spacer(GlanceModifier.height(2.dp))
            Row {
                MacroLetter("P", d.eaten.protein, d.target?.protein, c.protein, c, "protein")
                Spacer(GlanceModifier.width(9.dp))
                MacroLetter("C", d.eaten.carbs, d.target?.carbs, c.carbs, c, "carbs")
                Spacer(GlanceModifier.width(9.dp))
                MacroLetter("F", d.eaten.fat, d.target?.fat, c.fat, c, "fat")
            }
        }
        IconTile(R.drawable.ic_widget_add, "Add food", WidgetAction.ADD, c, GlanceModifier.size(40.dp), iconDp = 22.dp)
    }
}

@Composable
fun DashboardContent(s: WidgetState) {
    val c = WidgetColors(s.theme, s.style)
    val d = s.day
    val ringDp = (LocalSize.current.height - 100.dp).coerceIn(52.dp, 96.dp)
    Column(WidgetFrame(c, WidgetAction.TODAY, "widget_dashboard").padding(start = 14.dp, top = 12.dp, end = 14.dp, bottom = 12.dp)) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Today", style = TextStyle(c.text, fontSize = 13.sp, fontWeight = FontWeight.Medium))
            Spacer(GlanceModifier.defaultWeight())
            val date = d.day.format(DateTimeFormatter.ofPattern("EEE d MMM"))
            val kcal = d.target?.let { "${WidgetDay.kcal(d.eaten.kcal)} / ${WidgetDay.kcal(it.kcal)} kcal" } ?: "${WidgetDay.kcal(d.eaten.kcal)} kcal"
            Text("$date · $kcal", style = TextStyle(c.muted, fontSize = 11.sp), maxLines = 1, modifier = GlanceModifier.semantics { testTag = "widget_summary" })
        }
        Spacer(GlanceModifier.defaultWeight())
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Ring(s, c, ringDp, centerText = true, shortLabel = true)
            Spacer(GlanceModifier.width(14.dp))
            Column(GlanceModifier.defaultWeight()) {
                MacroBar("Protein", d.eaten.protein, d.target?.protein, c.protein, c, "protein")
                MacroBar("Carbs", d.eaten.carbs, d.target?.carbs, c.carbs, c, "carbs")
                MacroBar("Fat", d.eaten.fat, d.target?.fat, c.fat, c, "fat")
                MacroBar("Fibre", d.eaten.fiber ?: 0.0, d.target?.fiber, c.fiber, c, "fiber", last = true)
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        Row(GlanceModifier.fillMaxWidth()) {
            Shortcut(R.drawable.ic_widget_camera, "Photo", WidgetAction.PHOTO, c)
            Spacer(GlanceModifier.width(8.dp))
            Shortcut(R.drawable.ic_widget_barcode, "Scan", WidgetAction.BARCODE, c)
            Spacer(GlanceModifier.width(8.dp))
            Shortcut(R.drawable.ic_widget_search, "Search", WidgetAction.SEARCH, c)
            Spacer(GlanceModifier.width(8.dp))
            Shortcut(R.drawable.ic_widget_bolt, "Quick", WidgetAction.QUICK, c)
        }
    }
}

@Composable
fun RingContent(s: WidgetState) {
    val c = WidgetColors(s.theme, s.style)
    val d = s.day
    val size = LocalSize.current
    val ringDp = minOf(size.width - 24.dp, size.height - 58.dp).coerceIn(56.dp, 124.dp)
    Column(
        WidgetFrame(c, WidgetAction.TODAY, "widget_ring").padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ring(s, c, ringDp, centerText = true)
        Spacer(GlanceModifier.height(8.dp))
        Row(GlanceModifier.fillMaxWidth()) {
            MiniMacro(d.eaten.protein, d.target?.protein, c.protein, c, "protein")
            Spacer(GlanceModifier.width(6.dp))
            MiniMacro(d.eaten.carbs, d.target?.carbs, c.carbs, c, "carbs")
            Spacer(GlanceModifier.width(6.dp))
            MiniMacro(d.eaten.fat, d.target?.fat, c.fat, c, "fat")
        }
    }
}

// ---- Parts ----------------------------------------------------------------------------------------

/** The rounded background; tapping anywhere that isn't a button opens Today. */
@Composable
private fun WidgetFrame(c: WidgetColors, action: WidgetAction, tag: String): GlanceModifier =
    GlanceModifier.fillMaxSize()
        .background(c.background)
        .cornerRadius(c.cornerRadius)
        .clickable(actionStartActivity(action.intent(LocalContext.current)))
        .semantics { testTag = tag }

@Composable
private fun Ring(s: WidgetState, c: WidgetColors, sizeDp: Dp, centerText: Boolean = false, shortLabel: Boolean = false) {
    val context = LocalContext.current
    val d = s.day
    val bitmap = remember(s, sizeDp) {
        val density = context.resources.displayMetrics.density
        // Capped so a large ring at high density stays well inside the widget update size limit.
        val px = (sizeDp.value * density).toInt().coerceAtMost(320)
        val scale = px / sizeDp.value
        RingBitmap.draw(px, (sizeDp.value * 0.11f).coerceAtLeast(5f) * scale, d, c)
    }
    val split = if (RingBitmap.splitShares(d, c) != null) ", coloured by protein, carbs and fat" else ""
    val description = "Calories ${WidgetDay.kcal(d.eaten.kcal)} of ${d.target?.let { WidgetDay.kcal(it.kcal) } ?: "no target"}$split"
    Box(GlanceModifier.size(sizeDp), contentAlignment = Alignment.Center) {
        Image(ImageProvider(bitmap), contentDescription = description, modifier = GlanceModifier.size(sizeDp).semantics { testTag = "widget_ring_image" })
        if (centerText) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    d.headline,
                    style = TextStyle(c.text, fontSize = (sizeDp.value * 0.2f).coerceIn(13f, 24f).sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    modifier = GlanceModifier.semantics { testTag = "widget_headline" },
                )
                Text(
                    if (shortLabel) d.headlineLabel.removePrefix("kcal ") else d.headlineLabel,
                    style = TextStyle(if (d.isOverTarget) c.error else c.muted, fontSize = 11.sp),
                    maxLines = 1,
                    modifier = GlanceModifier.semantics { testTag = "widget_headline_label" },
                )
            }
        }
    }
}

/** "P 82/140" (or "P 82g" without targets). */
@Composable
private fun MacroLetter(letter: String, eaten: Double, target: Double?, color: ColorProvider, c: WidgetColors, tag: String) {
    Row(GlanceModifier.semantics { testTag = "widget_macro_$tag" }) {
        Text(letter, style = TextStyle(color, fontSize = 11.sp, fontWeight = FontWeight.Medium))
        Text(" " + amount(eaten, target, unit = false), style = TextStyle(c.text, fontSize = 11.sp), maxLines = 1)
    }
}

@Composable
private fun MacroBar(label: String, eaten: Double, target: Double?, color: ColorProvider, c: WidgetColors, tag: String, last: Boolean = false) {
    Row(GlanceModifier.fillMaxWidth().padding(bottom = if (last) 0.dp else 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = TextStyle(c.text, fontSize = 11.sp), modifier = GlanceModifier.width(44.dp))
        LinearProgressIndicator(progress(eaten, target), GlanceModifier.defaultWeight().height(6.dp), color = color, backgroundColor = c.track)
        Spacer(GlanceModifier.width(8.dp))
        Text(
            amount(eaten, target, unit = true),
            style = TextStyle(c.muted, fontSize = 11.sp),
            maxLines = 1,
            modifier = GlanceModifier.width(60.dp).semantics { testTag = "widget_macro_$tag" },
        )
    }
}

@Composable
private fun RowScope.MiniMacro(eaten: Double, target: Double?, color: ColorProvider, c: WidgetColors, tag: String) {
    Column(GlanceModifier.defaultWeight(), horizontalAlignment = Alignment.CenterHorizontally) {
        LinearProgressIndicator(progress(eaten, target), GlanceModifier.fillMaxWidth().height(5.dp), color = color, backgroundColor = c.track)
        Spacer(GlanceModifier.height(3.dp))
        Text("${WidgetDay.grams(eaten)}g", style = TextStyle(c.text, fontSize = 11.sp), maxLines = 1, modifier = GlanceModifier.semantics { testTag = "widget_macro_$tag" })
    }
}

@Composable
private fun RowScope.Shortcut(@DrawableRes icon: Int, label: String, action: WidgetAction, c: WidgetColors) {
    Row(
        GlanceModifier.defaultWeight().height(32.dp).background(c.button).cornerRadius(c.buttonRadius)
            .clickable(actionStartActivity(action.intent(LocalContext.current)))
            .semantics { testTag = "widget_action_${action.name}"; contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(ImageProvider(icon), contentDescription = null, colorFilter = ColorFilter.tint(c.accent), modifier = GlanceModifier.size(16.dp))
        Spacer(GlanceModifier.width(4.dp))
        Text(label, style = TextStyle(c.text, fontSize = 11.sp), maxLines = 1)
    }
}

@Composable
private fun IconTile(@DrawableRes icon: Int, label: String, action: WidgetAction, c: WidgetColors, modifier: GlanceModifier, iconDp: Dp) {
    Box(
        modifier.background(c.button).cornerRadius(c.buttonRadius)
            .clickable(actionStartActivity(action.intent(LocalContext.current)))
            .semantics { testTag = "widget_action_${action.name}"; contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Image(ImageProvider(icon), contentDescription = null, colorFilter = ColorFilter.tint(c.accent), modifier = GlanceModifier.size(iconDp))
    }
}

private fun progress(eaten: Double, target: Double?): Float =
    target?.takeIf { it > 0 }?.let { (eaten / it).toFloat().coerceIn(0f, 1f) } ?: 0f

/** "82/140g", or "82g" when there's no target for it. */
private fun amount(eaten: Double, target: Double?, unit: Boolean): String {
    val g = if (unit) "g" else ""
    return target?.let { "${WidgetDay.grams(eaten)}/${WidgetDay.grams(it)}$g" } ?: "${WidgetDay.grams(eaten)}g"
}
