package com.nutrirecorder.app.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.ui.WidgetStyleCard
import com.nutrirecorder.app.ui.theme.NutriRecorderTheme
import com.nutrirecorder.app.ui.theme.ThemeConfig

/**
 * The widget's own settings: opened from the launcher's long-press menu ("Settings" on Samsung),
 * and optionally when a widget is added. Edits the same style as Settings → Home-screen widgets.
 */
class WidgetConfigureActivity : ComponentActivity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        widgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Leaving any way (Back included) keeps the widget: every change is already applied.
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))

        val app = application as NutriApp
        setContent {
            var style by remember { mutableStateOf(WidgetStyle.load(this)) }
            var theme by remember { mutableStateOf(ThemeConfig.load(this)) }
            NutriRecorderTheme(themeConfig = theme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Widget style", style = MaterialTheme.typography.titleLarge)
                        WidgetStyleCard(
                            theme,
                            style,
                            onChange = { s, save ->
                                style = s
                                if (save) {
                                    WidgetStyle.save(this@WidgetConfigureActivity, s)
                                    WidgetRefresher.refreshAsync(app)
                                }
                            },
                            onTheme = { t ->
                                theme = t
                                ThemeConfig.save(this@WidgetConfigureActivity, t)
                                WidgetRefresher.refreshAsync(app)
                            },
                        )
                        Button(onClick = { finish() }, modifier = Modifier.fillMaxWidth().testTag("widget_config_done")) { Text("Done") }
                    }
                }
            }
        }
    }
}
