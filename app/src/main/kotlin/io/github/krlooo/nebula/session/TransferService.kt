package io.github.krlooo.nebula.session

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.krlooo.nebula.MainActivity
import io.github.krlooo.nebula.Mode
import io.github.krlooo.nebula.NebulaApp
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.transfer.Progress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val NOTIFICATION = 1
private const val NOTIFY_MILLIS = 1_000L

/** Renewed on every progress update, so it only runs out if a transfer stops moving. */
private const val WAKE_MILLIS = 10 * 60 * 1_000L

/** Nothing active for this long means nothing is coming: the engine starts the next job at once. */
private const val IDLE_MILLIS = 1_000L

private fun Progress.percent() = (bytesUp * 100 / size).toInt()

/** Keeps the process working on a session the user started with the background switch on. */
class TransferService : Service() {
    private var scope: CoroutineScope? = null
    private var posted: Int? = null
    private var lastStart = 0
    private val main = MainScope()

    /** Set while the user's stop is not yet stored: until then only the system may end the service. */
    private var ending: Job? = null
    private val blocking = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = graph.session.checkNotifications()
    }

    private val graph get() = (application as NebulaApp).graph
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nebula:transfer")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        when (intent?.action) {
            ACTION_RUN -> run()
            ACTION_STOP -> stopTransfers()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) = stopTransfers()

    override fun onTimeout(startId: Int, fgsType: Int) {
        graph.current.value?.engine?.pause()
        end()
    }

    override fun onDestroy() {
        main.cancel()
        release()
        graph.session.serviceStopped()
    }

    private fun run() {
        try {
            posted = graph.current.value?.engine?.active?.value?.percent() ?: 0
            ServiceCompat.startForeground(this, NOTIFICATION, notification(posted!!), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: IllegalStateException) {
            return refused()
        } catch (_: SecurityException) {
            return refused()
        }
        graph.session.serviceStarted()
        // A new start outlives a pending end; watching again ends the service if nothing came of it.
        ending?.let {
            it.cancel()
            ending = null
            release()
        }
        if (scope == null) watch()
    }

    private fun refused() {
        graph.session.serviceRefused()
        stopSelf()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun watch() {
        val scope = MainScope().also { scope = it }
        val blocks = IntentFilter(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
            .apply { addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED) }
        ContextCompat.registerReceiver(this, blocking, blocks, ContextCompat.RECEIVER_NOT_EXPORTED)
        val active = graph.current.filterNotNull().flatMapLatest { it.engine.active }
        scope.launch {
            active.collect { if (it != null) wakeLock.acquire(WAKE_MILLIS) else releaseWakeLock() }
        }
        scope.launch {
            active.map { it?.percent() }.filterNotNull().distinctUntilChanged().conflate().collect {
                graph.session.checkNotifications()
                if (graph.session.background.value && it != posted) {
                    posted = it
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(it))
                    delay(NOTIFY_MILLIS)
                }
            }
        }
        scope.launch {
            active.map { it == null }.distinctUntilChanged().collectLatest { idle ->
                if (idle) {
                    delay(IDLE_MILLIS)
                    endUnlessStopping()
                }
            }
        }
        scope.launch { graph.session.background.collect { if (!it) endUnlessStopping() } }
    }

    /** The user's stop: stored before the session ends, so a process death loses it only if that write failed. */
    private fun stopTransfers() {
        val stored = graph.current.value?.engine?.stopSoon() ?: return end()
        ending?.cancel()
        ending = main.launch {
            stored.join()
            end()
        }
    }

    private fun endUnlessStopping() {
        if (ending == null) end()
    }

    private fun end() {
        release()
        graph.session.serviceStopped()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // Not stopSelf(): a newer start that is still on its way must find the service alive.
        stopSelfResult(lastStart)
    }

    private fun release() {
        if (scope != null) unregisterReceiver(blocking)
        scope?.cancel()
        scope = null
        releaseWakeLock()
    }

    private fun releaseWakeLock() {
        if (wakeLock.isHeld) wakeLock.release()
    }

    /** No file name anywhere; the lock screen gets the public version. */
    private fun notification(percent: Int): Notification {
        fun builder(title: Int) = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(title))
            .setSubText(getString(R.string.test_mode).takeIf { graph.current.value?.mode == Mode.TEST })
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, TransferService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return builder(R.string.notification_title)
            .setContentText(getString(R.string.notification_percent, percent))
            .setProgress(100, percent, false)
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(builder(R.string.app_name).setContentText(getString(R.string.notification_public)).build())
            .addAction(0, getString(R.string.action_stop), stop)
            .build()
    }

    companion object {
        const val ACTION_RUN = "io.github.krlooo.nebula.RUN"
        const val ACTION_STOP = "io.github.krlooo.nebula.STOP"
    }
}
