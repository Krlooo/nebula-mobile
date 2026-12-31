package io.github.krlooo.nebula.session

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import io.github.krlooo.nebula.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Why the background switch is off although the user wanted it on. */
enum class BackgroundRefusal { NOTIFICATIONS_DENIED, SERVICE_REFUSED }

internal const val CHANNEL = "transfers"
private const val BACKGROUND = "background"
private const val SYSTEM_SCREEN_MILLIS = 120_000L

/**
 * Whether a transfer may run: the activity is visible, a system screen the app opened covers it, or the
 * opted-in service is in the foreground. Main thread only.
 */
class Session(
    private val context: Context,
    private val environment: AndroidEnvironment,
    private val prefs: SharedPreferences,
    private val startService: () -> Unit = {
        val intent = Intent(context, TransferService::class.java).setAction(TransferService.ACTION_RUN)
        ContextCompat.startForegroundService(context, intent)
    },
) {
    private val scope = MainScope()
    /** Activities between start and stop: a new one can start before the old one stops. */
    private var started = 0
    private var visible = false
    private var serviceUp = false

    /** Non-null while a system screen is expected. */
    private var expected: Job? = null

    private val _canRun = MutableStateFlow(false)
    val canRun: StateFlow<Boolean> = _canRun.asStateFlow()
    private val _background = MutableStateFlow(prefs.getBoolean(BACKGROUND, false))
    val background: StateFlow<Boolean> = _background.asStateFlow()
    private val _refusal = MutableStateFlow<BackgroundRefusal?>(null)
    val refusal: StateFlow<BackgroundRefusal?> = _refusal.asStateFlow()

    fun onStart() {
        started++
        visible = true
        endExpectation()
        update()
    }

    /** Also ends the allowance for a dialog, which never stops the activity. */
    fun onResume() {
        endExpectation()
        update()
    }

    fun onStop(changingConfigurations: Boolean) {
        started--
        // A rotation is not a leave: its replacement starts right after.
        if (changingConfigurations) return
        visible = started > 0
        update()
    }

    /** Call just before opening the notification permission dialog or the Wi-Fi panel. */
    fun expectSystemScreen() {
        endExpectation()
        expected = scope.launch {
            delay(SYSTEM_SCREEN_MILLIS)
            expected = null
            update()
        }
        update()
    }

    fun setBackground(on: Boolean) {
        val allowed = on && notificationsAllowed()
        store(allowed, BackgroundRefusal.NOTIFICATIONS_DENIED.takeIf { on && !allowed })
    }

    /** The user can block notifications during a session; without them it may not go on unseen. */
    fun checkNotifications() {
        if (_background.value && !notificationsAllowed()) store(false, BackgroundRefusal.NOTIFICATIONS_DENIED)
    }

    /** A transfer the user started just now: with the switch on, the service takes it over. */
    fun userStarted() {
        if (!_background.value || !visible) return
        if (!notificationsAllowed()) return store(false, BackgroundRefusal.NOTIFICATIONS_DENIED)
        try {
            startService()
        } catch (_: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException is one.
            serviceRefused()
        } catch (_: SecurityException) {
            serviceRefused()
        }
    }

    fun serviceStarted() {
        serviceUp = true
        update()
    }

    fun serviceStopped() {
        serviceUp = false
        update()
    }

    fun serviceRefused() = store(false, BackgroundRefusal.SERVICE_REFUSED)

    /** The system's time limit: whatever runs is paused, even if the app is visible. */
    fun timedOut() {
        serviceUp = false
        _canRun.value = false
        update()
    }

    private fun store(on: Boolean, refusal: BackgroundRefusal?) {
        prefs.edit { putBoolean(BACKGROUND, on) }
        _background.value = on
        _refusal.value = refusal
        update()
    }

    private fun endExpectation() {
        expected?.cancel()
        expected = null
    }

    private fun update() {
        val run = visible || expected != null || (_background.value && serviceUp)
        // Registered first and unregistered last, so that a run never sees stale or missing values.
        if (run) environment.register()
        _canRun.value = run
        if (!run && !serviceUp) environment.unregister()
    }

    private fun notificationsAllowed(): Boolean {
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_transfers), NotificationManager.IMPORTANCE_LOW),
        )
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }
}
