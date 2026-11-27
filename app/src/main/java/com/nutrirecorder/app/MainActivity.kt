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

class MainActivity : ComponentActivity() {
    private val settingsViewModel: SettingsViewModel by viewModels()
    private val diaryViewModel: DiaryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val theme by settingsViewModel.theme.collectAsStateWithLifecycle()
            NutriRecorderTheme(themeConfig = theme) {
                // The window itself uses the platform's dark theme; painting the app background here
                // means a screen that hasn't drawn yet (an editor loading its food) never flashes it.
                androidx.compose.material3.Surface(
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                    color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                ) {
                    AppRoot(diaryVm = diaryViewModel, settingsVm = settingsViewModel)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Health Connect access is granted and revoked outside the app; a new day may have started.
        settingsViewModel.refreshHc()
        diaryViewModel.refreshBurned()
        val app = application as NutriApp
        if (app.prefs.hcAutoSync) app.syncHealthConnect()
    }
}
