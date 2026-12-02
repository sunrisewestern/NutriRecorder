package com.nutrirecorder.app

import android.os.Bundle
import androidx.compose.foundation.layout.fillMaxSize
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nutrirecorder.app.ui.AppRoot
import com.nutrirecorder.app.ui.DiaryViewModel
import com.nutrirecorder.app.ui.SettingsViewModel
import com.nutrirecorder.app.ui.theme.NutriRecorderTheme
import com.nutrirecorder.app.widget.WidgetAction
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val settingsViewModel: SettingsViewModel by viewModels()
    private val diaryViewModel: DiaryViewModel by viewModels()
    /** A home-screen widget tap waiting to be handled by [AppRoot]. */
    private val widgetAction = MutableStateFlow<WidgetAction?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only a fresh start: after a rotation or process restore the tap was already handled.
        // Reopening from Recents replays the launching intent: not a new tap.
        val fromHistory = (intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (savedInstanceState == null && !fromHistory) widgetAction.value = WidgetAction.from(intent)
        setContent {
            val theme by settingsViewModel.theme.collectAsStateWithLifecycle()
            NutriRecorderTheme(themeConfig = theme) {
                // The window itself uses the platform's dark theme; painting the app background here
                // means a screen that hasn't drawn yet (an editor loading its food) never flashes it.
                androidx.compose.material3.Surface(
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                    color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                ) {
                    val action by widgetAction.collectAsStateWithLifecycle()
                    AppRoot(
                        diaryVm = diaryViewModel,
                        settingsVm = settingsViewModel,
                        widgetAction = action,
                        onWidgetActionHandled = { widgetAction.value = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        WidgetAction.from(intent)?.let { widgetAction.value = it }
    }

    override fun onResume() {
        super.onResume()
        // Health Connect access is granted and revoked outside the app; a new day may have started.
        settingsViewModel.refreshHc()
        settingsViewModel.reloadLook()
        diaryViewModel.refreshBurned()
        com.nutrirecorder.app.widget.WidgetRefresher.checkDay()
        val app = application as NutriApp
        if (app.prefs.hcAutoSync) app.syncHealthConnect()
    }
}
