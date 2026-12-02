package com.nutrirecorder.app

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasTestTag as glanceTag
import androidx.glance.testing.unit.assertHasClickAction
import androidx.glance.testing.unit.hasText
import androidx.glance.testing.unit.hasTextEqualTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.NewEntry
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.TargetEntity
import com.nutrirecorder.app.ui.theme.ThemeConfig
import com.nutrirecorder.app.widget.BarContent
import com.nutrirecorder.app.widget.DashboardContent
import com.nutrirecorder.app.widget.RingContent
import com.nutrirecorder.app.widget.WidgetAction
import com.nutrirecorder.app.widget.WidgetDay
import com.nutrirecorder.app.widget.WidgetState
import com.nutrirecorder.app.widget.WidgetStyle
import com.nutrirecorder.app.widget.WidgetBackground
import com.nutrirecorder.app.widget.WidgetColors
import com.nutrirecorder.app.widget.WidgetCorners
import com.nutrirecorder.app.ui.theme.ThemePreset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * Home-screen widgets: numbers loaded from a seeded in-memory database, what each layout shows,
 * and what a tap opens in the app. Never touches real diary data.
 */
@RunWith(AndroidJUnit4::class)
class WidgetTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var app: NutriApp
    private lateinit var db: NutriDatabase
    private var scenario: ActivityScenario<MainActivity>? = null
    private val today = LocalDate.now()

    private val target = Nutrients(2100.0, 140.0, 220.0, 70.0, 30.0)
    private fun state(eaten: Nutrients, target: Nutrients? = this.target) = WidgetState(WidgetDay(today, eaten, target), ThemeConfig())
    private val onTrack = state(Nutrients(1240.0, 82.0, 130.0, 41.0, 18.0))
    private val over = state(Nutrients(2310.0, 151.0, 240.0, 66.0, 25.0))

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        savedStyle = WidgetStyle.load(app)
        savedTheme = ThemeConfig.load(app)
    }

    private lateinit var savedStyle: WidgetStyle
    private lateinit var savedTheme: ThemeConfig

    @After fun tearDown() {
        scenario?.close()
        db.close()
        WidgetStyle.save(app, savedStyle)
        ThemeConfig.save(app, savedTheme)
    }

    // ---- Data -----------------------------------------------------------------------------------

    @Test fun loadsTodaysTotalsAndTarget() = runBlocking {
        val repo = app.repository
        repo.setTargets(TargetEntity(0, 2100.0, 140.0, 220.0, 70.0, 30.0), from = today.minusDays(3))
        repo.log(today, MealSlot.BREAKFAST, listOf(NewEntry("Oats", Nutrients(540.0, 22.0, 80.0, 12.0, 9.0))))
        repo.log(today, MealSlot.LUNCH, listOf(NewEntry("Rice bowl", Nutrients(700.0, 60.0, 50.0, 29.0, 9.0))))
        repo.log(today.minusDays(1), MealSlot.DINNER, listOf(NewEntry("Yesterday", Nutrients(900.0))))

        val d = WidgetDay.load(app, today)
        assertEquals(1240.0, d.eaten.kcal, 0.01)
        assertEquals(82.0, d.eaten.protein, 0.01)
        assertEquals(2100.0, d.target!!.kcal, 0.01)
        assertEquals(WidgetDay.kcal(860.0), d.headline)
        assertEquals("kcal left", d.headlineLabel)
        assertTrue(!d.over)
    }

    @Test fun withoutTargetsShowsKcalEaten() = runBlocking {
        app.repository.log(today, MealSlot.SNACK, listOf(NewEntry("Apple", Nutrients(95.0, 0.5, 25.0, 0.3))))
        val d = WidgetDay.load(app, today)
        assertNull(d.target)
        assertEquals("95", d.headline)
        assertEquals("kcal eaten", d.headlineLabel)
        assertEquals(0f, d.fraction)
    }

    @Test fun overTargetRule() {
        assertEquals(WidgetDay.kcal(210.0), over.day.headline)
        assertEquals("kcal over", over.day.headlineLabel)
        assertTrue(over.day.over)
        // 2 % over: the label says over, but the ring keeps its normal colours (same as the app).
        val slightly = state(Nutrients(2140.0))
        assertTrue(slightly.day.isOverTarget)
        assertTrue(!slightly.day.over)
    }

    @Test fun threeWidgetsAreInstalled() {
        val providers = AppWidgetManager.getInstance(app).getInstalledProvidersForPackage(app.packageName, null)
            .map { it.provider.className.substringAfterLast('.') }
        assertTrue(providers.toString(), providers.containsAll(listOf("BarWidgetReceiver", "DashboardWidgetReceiver", "RingWidgetReceiver")))
    }

    // ---- Layouts ----------------------------------------------------------------------------------

    private val context: Context get() = app

    @Test fun barShowsKcalLeftMacrosAndAddButton() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(356.dp, 78.dp))
        provideComposable { BarContent(onTrack) }
        onNode(glanceTag("widget_headline")).assert(hasTextEqualTo(WidgetDay.kcal(860.0)))
        onNode(glanceTag("widget_headline_label")).assert(hasTextEqualTo("kcal left"))
        onNode(hasText("82/140")).assertExists()
        onNode(hasText("130/220")).assertExists()
        onNode(hasText("41/70")).assertExists()
        onNode(glanceTag("widget_action_ADD")).assertHasClickAction()
        onNode(hasContentDescription("Calories ${WidgetDay.kcal(1240.0)} of ${WidgetDay.kcal(2100.0)}")).assertExists()
    }

    @Test fun dashboardShowsDateMacroBarsAndShortcuts() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(356.dp, 168.dp))
        provideComposable { DashboardContent(onTrack) }
        onNode(glanceTag("widget_summary")).assert(hasText("${WidgetDay.kcal(1240.0)} / ${WidgetDay.kcal(2100.0)} kcal"))
        onNode(glanceTag("widget_headline")).assert(hasTextEqualTo(WidgetDay.kcal(860.0)))
        onNode(glanceTag("widget_headline_label")).assert(hasTextEqualTo("left"))
        onNode(glanceTag("widget_macro_protein")).assert(hasTextEqualTo("82/140g"))
        onNode(glanceTag("widget_macro_fiber")).assert(hasTextEqualTo("18/30g"))
        for (a in listOf(WidgetAction.PHOTO, WidgetAction.BARCODE, WidgetAction.SEARCH, WidgetAction.QUICK)) {
            onNode(glanceTag("widget_action_${a.name}")).assertHasClickAction()
        }
    }

    @Test fun ringShowsKcalLeftAndGrams() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(168.dp, 168.dp))
        provideComposable { RingContent(onTrack) }
        onNode(glanceTag("widget_headline")).assert(hasTextEqualTo(WidgetDay.kcal(860.0)))
        onNode(glanceTag("widget_headline_label")).assert(hasTextEqualTo("kcal left"))
        onNode(glanceTag("widget_macro_protein")).assert(hasTextEqualTo("82g"))
        onNode(glanceTag("widget_macro_carbs")).assert(hasTextEqualTo("130g"))
        onNode(glanceTag("widget_macro_fat")).assert(hasTextEqualTo("41g"))
        onNode(glanceTag("widget_ring")).assertHasClickAction()
    }

    @Test fun ringOverTarget() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(168.dp, 168.dp))
        provideComposable { RingContent(over) }
        onNode(glanceTag("widget_headline")).assert(hasTextEqualTo(WidgetDay.kcal(210.0)))
        onNode(glanceTag("widget_headline_label")).assert(hasTextEqualTo("kcal over"))
    }

    @Test fun barWithoutTargetShowsGramsOnly() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(356.dp, 78.dp))
        provideComposable { BarContent(state(Nutrients(450.0, 30.0, 40.0, 12.0), target = null)) }
        onNode(glanceTag("widget_headline")).assert(hasTextEqualTo("450"))
        onNode(glanceTag("widget_headline_label")).assert(hasTextEqualTo("kcal eaten"))
        onNode(hasText("30g")).assertExists()
    }

    // ---- Taps open the app ---------------------------------------------------------------------

    @Test fun quickShortcutOpensQuickAddOnToday() {
        scenario = ActivityScenario.launch(WidgetAction.QUICK.intent(app))
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("quick_name")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("quick_kcal").assertExists()
    }

    @Test fun searchShortcutOpensFoodSearch() {
        scenario = ActivityScenario.launch(WidgetAction.SEARCH.intent(app))
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("search_field")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun addButtonReachesAnOpenApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.onNodeWithTag("fab_add").assertExists()
        // The app is already open: with singleTop the tap arrives through onNewIntent.
        scenario!!.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, WidgetAction.ADD.intent(app)) }
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("add_mode_QUICK")).fetchSemanticsNodes().isNotEmpty() }
    }

    // ---- Style settings ------------------------------------------------------------------------

    @Test fun styleIsSavedAndLoaded() {
        val s = WidgetStyle(WidgetBackground.BLACK, opacity = 35, palette = ThemePreset.FRESH_HARVEST, corners = WidgetCorners.SQUARE)
        WidgetStyle.save(app, s)
        assertEquals(s, WidgetStyle.load(app))
    }

    @Test fun styleColours() {
        val theme = ThemeConfig()
        val seeThrough = WidgetColors(theme, WidgetStyle(WidgetBackground.BLACK, opacity = 40)).preview(systemNight = false)
        assertEquals(0.4f, seeThrough.background.alpha, 0.01f)
        assertEquals(Color.Black.copy(alpha = seeThrough.background.alpha), seeThrough.background)
        // Buttons stay visible on a see-through widget.
        assertTrue(seeThrough.button.alpha >= 0.54f) // 0.55 stored in 8 bits

        val light = WidgetColors(theme, WidgetStyle(WidgetBackground.LIGHT)).preview(systemNight = true)
        assertEquals(1f, light.background.alpha, 0.001f)
        assertTrue("light background", light.background.red > 0.9f)

        val palette = WidgetColors(theme, WidgetStyle(palette = ThemePreset.FRESH_HARVEST))
        assertEquals(ThemePreset.FRESH_HARVEST.primary, palette.primary)
        assertEquals(theme.activePrimary, WidgetColors(theme, WidgetStyle()).primary)
        assertEquals(0f, WidgetColors(theme, WidgetStyle(corners = WidgetCorners.SQUARE)).cornerRadius.value)
    }

    @Test fun styledWidgetStillShowsItsNumbers() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(168.dp, 168.dp))
        val styled = onTrack.copy(style = WidgetStyle(WidgetBackground.LIGHT, opacity = 0, palette = ThemePreset.FRESH_HARVEST, corners = WidgetCorners.SQUARE))
        provideComposable { RingContent(styled) }
        onNode(glanceTag("widget_headline")).assert(hasTextEqualTo(WidgetDay.kcal(860.0)))
    }

    @Test fun widgetSettingsPageSavesChoices() {
        WidgetStyle.save(app, WidgetStyle())
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.onNodeWithTag("tab_SETTINGS").performClick()
        rule.onNodeWithTag("settings_WIDGETS").performScrollTo().performClick()
        rule.onNodeWithTag("widget_style_preview").assertExists()
        rule.onNodeWithTag("widget_bg_LIGHT").performScrollTo().performClick()
        rule.onNodeWithTag("widget_palette_FRESH_HARVEST").performScrollTo().performClick()
        rule.onNodeWithTag("widget_corners_SQUARE").performScrollTo().performClick()
        rule.waitForIdle()
        val saved = WidgetStyle.load(app)
        assertEquals(WidgetBackground.LIGHT, saved.background)
        assertEquals(ThemePreset.FRESH_HARVEST, saved.palette)
        assertEquals(WidgetCorners.SQUARE, saved.corners)
    }

    @Test fun widgetLongPressSettingsSavesAndKeepsTheWidget() {
        WidgetStyle.save(app, WidgetStyle())
        val intent = android.content.Intent(app, com.nutrirecorder.app.widget.WidgetConfigureActivity::class.java)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 42)
        val config = ActivityScenario.launchActivityForResult<com.nutrirecorder.app.widget.WidgetConfigureActivity>(intent)
        try {
            rule.onNodeWithTag("widget_style_preview").assertExists()
            rule.onNodeWithTag("widget_bg_BLACK").performScrollTo().performClick()
            rule.onNodeWithTag("widget_corners_SMALL").performScrollTo().performClick()
            rule.waitForIdle()
            assertEquals(WidgetBackground.BLACK, WidgetStyle.load(app).background)
            assertEquals(WidgetCorners.SMALL, WidgetStyle.load(app).corners)
            rule.onNodeWithTag("widget_config_done").performScrollTo().performClick()
            val result = config.result
            assertEquals(android.app.Activity.RESULT_OK, result.resultCode)
            assertEquals(42, result.resultData.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
        } finally {
            config.close()
        }
    }

    // ---- Calorie ring: macro split ---------------------------------------------------------------

    @Test fun widgetRingSaysWhenSplitByMacros() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(168.dp, 168.dp))
        val split = onTrack.copy(theme = ThemeConfig(ringStyle = com.nutrirecorder.app.ui.theme.RingStyle.MACROS))
        provideComposable { RingContent(split) }
        onNode(hasContentDescription("coloured by protein, carbs and fat")).assertExists()
        onNode(glanceTag("widget_headline")).assert(hasTextEqualTo(WidgetDay.kcal(860.0)))
    }

    @Test fun widgetRingWithThemeColoursHasNoSplit() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(168.dp, 168.dp))
        provideComposable { RingContent(onTrack) }
        onNode(hasContentDescription("coloured by protein, carbs and fat")).assertDoesNotExist()
    }

    @Test fun appearanceMacroSplitColoursTodaysRing() {
        ThemeConfig.save(app, ThemeConfig.load(app).copy(ringStyle = com.nutrirecorder.app.ui.theme.RingStyle.GRADIENT))
        runBlocking { app.repository.log(today, MealSlot.LUNCH, listOf(NewEntry("Chicken salad", Nutrients(450.0, 40.0, 20.0, 22.0)))) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("kcal_eaten")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(rule.onAllNodes(hasTestTag("ring_macro_split")).fetchSemanticsNodes().isEmpty())

        rule.onNodeWithTag("tab_SETTINGS").performClick()
        rule.onNodeWithTag("settings_APPEARANCE").performScrollTo().performClick()
        rule.onNodeWithTag("ring_style_MACROS").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(com.nutrirecorder.app.ui.theme.RingStyle.MACROS, ThemeConfig.load(app).ringStyle)

        rule.onNodeWithTag("tab_TODAY").performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("ring_macro_split")).fetchSemanticsNodes().isNotEmpty() }
    }
}
