package com.nutrirecorder.app.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.nutrirecorder.app.MainActivity
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.data.NutriRepository
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime

/** What a tap on a widget opens. Delivered to [MainActivity] as an intent extra. */
enum class WidgetAction {
    TODAY, ADD, PHOTO, BARCODE, SEARCH, QUICK;

    fun intent(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
        action = ACTION
        // A distinct data URI per action, so each button gets its own PendingIntent.
        data = Uri.parse("nutrirecorder-widget://action/$name")
        putExtra(EXTRA, name)
        // With MainActivity's singleTop launch mode the open app receives it in onNewIntent.
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

    companion object {
        const val ACTION = "com.nutrirecorder.app.WIDGET"
        const val EXTRA = "widget_action"

        fun from(intent: Intent?): WidgetAction? =
            intent?.getStringExtra(EXTRA)?.let { runCatching { valueOf(it) }.getOrNull() }
    }
}

/** Keeps the home-screen widgets in step with the diary, the targets, the theme and the date. */
object WidgetRefresher {
    private val _tick = MutableStateFlow(0L)
    /** Bumped on every refresh; a running widget reloads its numbers when it changes. */
    val tick: StateFlow<Long> = _tick.asStateFlow()

    /**
     * The day the watcher follows. Re-checked on the midnight alarm, clock changes, every refresh
     * and when the app comes to the front, because a coroutine delay stops while the phone sleeps.
     */
    private val today = MutableStateFlow(LocalDate.now())

    fun checkDay() { today.value = LocalDate.now() }

    suspend fun refresh(context: Context) {
        checkDay()
        _tick.update { it + 1 }
        val app = context.applicationContext
        if (!hasWidgets(app)) return
        BarWidget().updateAll(app)
        DashboardWidget().updateAll(app)
        RingWidget().updateAll(app)
    }

    fun refreshAsync(app: NutriApp) {
        app.appScope.launch { runCatching { refresh(app) } }
    }

    /**
     * While the app's process runs, refreshes the widgets after any change to today's entries or
     * the targets (logging, edits, undo, a backup restore, a day's target from AI).
     */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun watch(app: NutriApp, repo: NutriRepository): Job = app.appScope.launch {
        launch {
            // Catches midnight while the app stays open and the phone awake.
            while (true) { delay(millisUntilMidnight() + 1_000); checkDay() }
        }
        today
            // The weekly budget follows the week's diary and your marks, so it covers changes to earlier days too.
            .flatMapLatest { d -> combine(repo.observeDay(d), repo.observeTargets(), repo.observeDayTargets(), repo.observeWeeklyBudget(d)) { _, _, _, _ -> d } }
            .debounce(300)
            .catch { }
            .collect { runCatching { refresh(app) } }
    }

    /** Wakes the widgets just after midnight (not the device: it runs when the phone is next used). */
    fun scheduleMidnight(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val at = System.currentTimeMillis() + millisUntilMidnight() + 5_000
        alarms.setWindow(AlarmManager.RTC, at, 10 * 60_000L, midnightIntent(context))
    }

    fun hasWidgets(context: Context): Boolean {
        val manager = AppWidgetManager.getInstance(context) ?: return false
        return listOf(BarWidgetReceiver::class.java, DashboardWidgetReceiver::class.java, RingWidgetReceiver::class.java)
            .any { manager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }
    }

    private fun midnightIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, WidgetDayReceiver::class.java).setAction(WidgetDayReceiver.ACTION_MIDNIGHT),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** In the current time zone, so days of 23 or 25 hours (clock changes) end at the right moment. */
    private fun millisUntilMidnight(): Long {
        val now = ZonedDateTime.now()
        return Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(now.zone)).toMillis().coerceAtLeast(0)
    }
}

/** Midnight, clock or time-zone changes, and app updates (which cancel the alarm): a new day may have started. */
class WidgetDayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                WidgetRefresher.checkDay()
                if (WidgetRefresher.hasWidgets(context)) {
                    WidgetRefresher.refresh(context)
                    WidgetRefresher.scheduleMidnight(context)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                // A failed refresh must not crash the app; the next change or midnight tries again.
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_MIDNIGHT = "com.nutrirecorder.app.WIDGET_MIDNIGHT"
    }
}
