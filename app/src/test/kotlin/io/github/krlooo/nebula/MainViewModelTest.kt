package io.github.krlooo.nebula

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineDispatcher
import io.github.krlooo.nebula.policy.NetworkSnapshot
import io.github.krlooo.nebula.policy.DeviceSnapshot
import io.github.krlooo.nebula.transfer.TransferEngine
import io.github.krlooo.nebula.transfer.Environment
import io.github.krlooo.nebula.data.JobStore
import io.github.krlooo.nebula.provider.SourceRef
import io.github.krlooo.nebula.provider.LibraryFile
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.PowerManager
import io.github.krlooo.nebula.data.JobState
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.fixtures.Fault
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.RateChoice
import io.github.krlooo.nebula.session.BackgroundRefusal
import io.github.krlooo.nebula.session.TransferService
import io.github.krlooo.nebula.transfer.StartResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

/** The test mode from end to end: the view model, the real engine and the loopback providers. */
@RunWith(RobolectricTestRunner::class)
class MainViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as NebulaApp
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var keystoreBroken = false
    private val dispatcher = Held()
    private val graph = AppGraph(app, dispatcher) { if (keystoreBroken) throw java.security.ProviderException() else key }.also { app.graph = it }
    private val model = MainViewModel(graph)
    private val state get() = model.state.value
    private val session = graph.session

    @After
    fun tearDown() {
        dispatcher.release()
        model.leaveTestMode()
        Device.until("left test mode") { state.mode != Mode.TEST }
    }

    private fun fixture() = (graph.current.value!!.testMode as FixtureTestMode).providers

    private fun enter(capabilities: android.net.NetworkCapabilities = Device.wifi()) {
        Device.network(capabilities)
        session.onStart()
        model.enterTestMode()
        Device.until("test mode") { state.mode == Mode.TEST }
    }

    private fun choose() {
        model.openLibrary(Provider.ALLDEBRID)
        state.library?.askData?.let(model::useData)
        Device.until("page") { state.library?.page != null }
        model.choose(state.library!!.page!!.files.first())
    }

    private fun job() = state.jobs.single()

    private fun await(jobState: JobState) = Device.until("$jobState, was ${state.jobs}") { state.jobs.singleOrNull()?.state == jobState }

    /** A confirmed transfer that is still moving bytes. */
    private fun running() {
        choose()
        model.setRate(RateChoice.MIB_1)
        model.confirm(state.network)
        Device.until("bytes") { (state.active?.bytesUp ?: 0) > 0 }
    }

    private fun service(intent: Intent? = Intent(app, TransferService::class.java).setAction(TransferService.ACTION_RUN)) =
        Robolectric.buildService(TransferService::class.java).create().get().also { it.onStartCommand(intent, 0, 1) }

    /** Running with the background session on and its service in the foreground. */
    private fun inBackground(): TransferService {
        enter()
        session.setBackground(true)
        running()
        val service = service()
        Device.idle()
        session.onStop(false)
        assertTrue(session.canRun.value)
        return service
    }

    private fun wakeLock(): PowerManager.WakeLock? = ShadowPowerManager.getLatestWakeLock()

    private fun assertEnded(service: TransferService) {
        Device.until("service end") { shadowOf(service).isStoppedBySelf }
        assertFalse(wakeLock()?.isHeld == true)
        assertFalse(session.canRun.value)
    }

    @Test
    fun browseChooseConfirmAndReceive() {
        enter()
        choose()
        assertEquals("Archivo generado 1.bin", state.draft!!.file.name)
        model.confirm(state.network)
        assertNull(state.draft)
        await(JobState.RECEIVED)
        assertEquals(4L shl 20, job().bytesUp)
        assertEquals(1, fixture().completedUploads.size)
        assertEquals(emptyList<String>(), fixture().violations.toList())
    }

    @Test
    fun aSecondTapOnConfirmDoesNothing() {
        enter()
        choose()
        model.confirm(state.network)
        model.confirm(state.network)
        await(JobState.RECEIVED)
        assertEquals(1, job().attempt)
        assertNull(state.notice)
    }

    @Test
    fun consentIsForTheNetworkTheUserSaw() {
        enter(Device.cellular())
        choose()
        Device.until("cellular") { state.network.kind == NetworkKind.CELLULAR }
        val seen = state.network
        Device.change(Device.wifi(metered = true))
        model.confirm(seen)
        Device.idle()
        assertEquals(StartResult.Blocked(Reason.NETWORK_CHANGED), state.notice!!.result)
        assertNotNull(state.draft)
        assertTrue(state.jobs.isEmpty())
        Device.until("redrawn") { state.network.kind == NetworkKind.METERED_WIFI }
        model.confirm(state.network)
        await(JobState.RECEIVED)
    }

    @Test
    fun waitingForWifiOnlyEnqueues() {
        enter(Device.cellular())
        choose()
        model.waitForWifi()
        await(JobState.QUEUED)
        assertEquals(0, job().attempt)
        Device.change(Device.wifi())
        await(JobState.RECEIVED)
    }

    @Test
    fun browsingNeedsAKnownNetwork() {
        enter()
        Device.callback.onLost(Device.connectivity.activeNetwork!!)
        model.openLibrary(Provider.ALLDEBRID)
        Device.until("error") { state.library?.error == Reason.NO_NETWORK }
    }

    @Test
    fun aMeteredListWaitsForATapAndTheConsentEndsWithTheVisit() {
        enter(Device.cellular())
        model.openLibrary(Provider.ALLDEBRID)
        Device.idle()
        assertEquals(NetworkKind.CELLULAR, state.library!!.askData?.kind)
        assertFalse(state.library!!.loading)
        assertEquals(0, fixtureRequests())
        model.useData(state.library!!.askData!!)
        Device.until("page") { state.library?.page != null }
        // It was for the list only.
        model.choose(state.library!!.page!!.files.first())
        model.confirm(state.network.copy(networkId = -1))
        assertTrue(state.jobs.isEmpty())
        model.closeLibrary()
        model.openLibrary(Provider.ALLDEBRID)
        assertNotNull(state.library!!.askData)
    }

    @Test
    fun theConsentToListIsForOneNetwork() {
        enter(Device.cellular())
        model.openLibrary(Provider.ALLDEBRID)
        val seen = state.library!!.askData!!
        Device.change(Device.wifi(metered = true))
        model.useData(seen)
        assertEquals(NetworkKind.METERED_WIFI, state.library!!.askData?.kind)
        assertNull(state.library!!.page)
    }

    /** A list request that the server does not answer until released. */
    private fun listing(release: CountDownLatch): CountDownLatch {
        val asked = CountDownLatch(1)
        fixture().respond = {
            asked.countDown()
            release.await(20, TimeUnit.SECONDS)
            null
        }
        model.openLibrary(Provider.ALLDEBRID)
        Device.until("asked") { asked.count == 0L }
        return asked
    }

    private fun listStops(reason: Reason, change: () -> Unit) {
        enter()
        val release = CountDownLatch(1)
        listing(release)
        change()
        Device.until("stopped, was ${state.library}") { state.library?.error == reason }
        assertFalse(state.library!!.loading)
        release.countDown()
        Device.change(Device.wifi())
        Device.idle()
        assertEquals("nothing reloads on its own", reason, state.library!!.error)
    }

    @Test
    fun aNetworkChangeCancelsTheListRequest() = listStops(Reason.NETWORK_CHANGED) { Device.change(Device.cellular()) }

    @Test
    fun leavingCancelsTheListRequest() = listStops(Reason.FOREGROUND_LEFT) { session.onStop(false); session.onStart() }

    @Test
    fun aKeyThatCannotBeStoredSaysSo() {
        enter()
        keystoreBroken = true
        model.connect(Provider.ALLDEBRID, "x")
        Device.until("notice") { state.keyError }
        model.dismissKeyError()
        assertFalse(state.keyError)
    }

    private fun notifications() = shadowOf(app.getSystemService(NotificationManager::class.java))

    private fun assertBlockedEndsTheSession(service: TransferService) {
        await(JobState.PAUSED)
        assertEquals(Reason.FOREGROUND_LEFT, job().reason)
        assertFalse(session.background.value)
        assertEquals(BackgroundRefusal.NOTIFICATIONS_DENIED, session.refusal.value)
        assertEnded(service)
    }

    @Test
    fun blockingTheAppNotificationsEndsTheSession() {
        val service = inBackground()
        notifications().setNotificationsEnabled(false)
        app.sendBroadcast(Intent(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED))
        assertBlockedEndsTheSession(service)
    }

    @Test
    fun blockingTheChannelEndsTheSession() {
        val service = inBackground()
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.getNotificationChannel("transfers").importance = NotificationManager.IMPORTANCE_NONE
        app.sendBroadcast(Intent(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED))
        assertBlockedEndsTheSession(service)
    }

    @Test
    fun theNextProgressNotificationNoticesTheBlock() {
        val service = inBackground()
        notifications().setNotificationsEnabled(false)
        assertBlockedEndsTheSession(service)
    }

    @Test
    fun aStartDuringTheIdleWindowKeepsTheServiceAndItsNotification() {
        enter()
        session.setBackground(true)
        choose()
        model.confirm(state.network)
        val service = service()
        await(JobState.RECEIVED)
        running2()
        service.onStartCommand(Intent(app, TransferService::class.java).setAction(TransferService.ACTION_RUN), 0, 2)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertFalse(shadowOf(service).isForegroundStopped)
        assertNotNull(shadowOf(service).lastForegroundNotification)
        model.cancel(state.active!!.jobId)
        Device.until("service end") { shadowOf(service).isStoppedBySelf }
        // A newer start still on its way keeps the service: only the last one seen is given up.
        assertEquals(2, shadowOf(service).stopSelfResultId)
    }

    private fun running2() {
        model.choose(state.library!!.page!!.files.first())
        model.setRate(RateChoice.MIB_1)
        model.confirm(state.network)
        Device.until("bytes") { (state.active?.bytesUp ?: 0) > 0 }
    }

    @Test
    fun aCancelledModeSwitchStillFinishes() {
        enter()
        running()
        val scope = CoroutineScope(Dispatchers.Main)
        val leaving = scope.launch { graph.leaveTestMode() }
        Device.idle()
        leaving.cancel()
        Device.until("live") { graph.current.value?.mode == Mode.LIVE }
    }

    @Test
    fun aPhoneWithoutAWifiScreenDoesNotCrashAndEndsTheAllowance() {
        enter()
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).get()
        shadowOf(app).checkActivities(true)
        model.openWifiPanel(activity)
        session.onStop(false)
        assertFalse(session.canRun.value)
    }

    @Test
    fun theWifiPanelIsExpected() {
        enter()
        model.openWifiPanel(Robolectric.buildActivity(android.app.Activity::class.java).get())
        session.onStop(false)
        assertTrue(session.canRun.value)
    }

    private fun fixtureRequests() = fixture().requests.size

    @Test
    fun switchingModeEndsTheActiveRunFirst() {
        enter()
        running()
        val test = graph.current.value!!
        model.leaveTestMode()
        Device.until("live") { state.mode == Mode.LIVE }
        assertNull(test.engine.active.value)
        val job = test.engine.jobs.value.single()
        assertEquals(JobState.PAUSED to Reason.USER_STOP, job.state to job.reason)
        assertTrue(state.jobs.isEmpty())
        assertNull(state.active)
        assertTrue(app.getDatabasePath("test-jobs.db").exists())
    }

    @Test
    fun theNotificationNamesNoFile() {
        inBackground()
        val manager = app.getSystemService(NotificationManager::class.java)
        val notification = shadowOf(manager).allNotifications.single()
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertNotNull(notification.publicVersion)
        for (shown in listOf(notification, notification.publicVersion)) {
            val text = shown.extras.keySet().joinToString { "${@Suppress("DEPRECATION") shown.extras.get(it)}" }
            assertFalse(text, "generado" in text)
        }
        assertEquals(1, notification.actions.size)
        assertTrue(wakeLock()!!.isHeld)
    }

    @Test
    fun aSuccessInTheBackgroundEndsTheSession() {
        val service = inBackground()
        model.setRate(RateChoice.UNLIMITED)
        await(JobState.RECEIVED)
        assertEnded(service)
    }

    @Test
    fun theStopActionEndsTheSessionWithoutARestart() {
        val service = inBackground()
        val action = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.single().actions.single()
        val pending = shadowOf(action.actionIntent)
        assertTrue(pending.isImmutable)
        assertEquals(TransferService::class.java.name, pending.savedIntent.component!!.className)
        service.onStartCommand(pending.savedIntent, 0, 2)
        await(JobState.PAUSED)
        assertEquals(Reason.USER_STOP, job().reason)
        assertEnded(service)
        session.onStart()
        Device.change(Device.wifi())
        Device.idle()
        assertEquals(1, job().attempt)
    }

    /** A background run with a second job waiting, the database write held, then [stop]. */
    private fun stoppedWhileTheWriteWaits(stop: (TransferService) -> Unit): TransferService {
        val service = inBackground()
        choose()
        model.waitForWifi()
        Device.until("queued") { state.jobs.size == 2 }
        dispatcher.hold()
        stop(service)
        // Longer than the idle wait of the service.
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        return service
    }

    private fun assertStillForeground(service: TransferService) {
        assertFalse(shadowOf(service).isForegroundStopped)
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    /** What a new process would do with the same database when Wi-Fi arrives. */
    private fun assertTheQueuedJobNeverStartsOnItsOwn() {
        val test = graph.current.value!!
        val mode = test.testMode!!
        val network = MutableStateFlow(NetworkSnapshot(NetworkKind.CELLULAR, 100))
        val phone = object : Environment {
            override val network = network
            override val device = MutableStateFlow(DeviceSnapshot(80, false, false, 0))
            override fun binding(networkId: Long) = mode.binding
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = TransferEngine(
            JobStore(app, "test-jobs.db"), test.vault, phone, mode.policy, graph.rate, MutableStateFlow(true), scope, mode.trust,
        )
        network.value = NetworkSnapshot(NetworkKind.UNMETERED_WIFI, 101)
        assertEquals(listOf(JobState.PAUSED, JobState.QUEUED), engine.jobs.value.map { it.state })
        scope.cancel()
    }

    private fun assertEndsOnlyAfterTheStopIsStored(stop: (TransferService) -> Unit) {
        val service = stoppedWhileTheWriteWaits(stop)
        assertStillForeground(service)
        // Neither may switching background off end it.
        session.setBackground(false)
        Device.idle()
        assertStillForeground(service)
        dispatcher.release()
        Device.until("service end") { shadowOf(service).isStoppedBySelf }
        assertTrue(shadowOf(service).isForegroundStopped)
        Device.until("paused") { state.jobs.first().state == JobState.PAUSED }
        assertTheQueuedJobNeverStartsOnItsOwn()
    }

    @Test
    fun theStopActionKeepsTheServiceUntilTheStopIsStored() = assertEndsOnlyAfterTheStopIsStored {
        it.onStartCommand(Intent(app, TransferService::class.java).setAction(TransferService.ACTION_STOP), 0, 2)
    }

    @Test
    fun removingTheTaskKeepsTheServiceUntilTheStopIsStored() =
        assertEndsOnlyAfterTheStopIsStored { it.onTaskRemoved(null) }

    @Test
    fun aStartWhileAStopIsBeingStoredKeepsTheNotification() {
        val service = stoppedWhileTheWriteWaits {
            it.onStartCommand(Intent(app, TransferService::class.java).setAction(TransferService.ACTION_STOP), 0, 2)
        }
        service.onStartCommand(Intent(app, TransferService::class.java).setAction(TransferService.ACTION_RUN), 0, 3)
        dispatcher.release()
        Device.until("paused") { state.active == null && state.jobs.first().state == JobState.PAUSED }
        Device.idle()
        assertStillForeground(service)
        // With nothing to do it still ends on its own.
        Device.until("service end") { shadowOf(service).isStoppedBySelf }
    }

    @Test
    fun theSystemTimeLimitPauses() {
        val service = inBackground()
        service.onTimeout(1, 1)
        await(JobState.PAUSED)
        assertEnded(service)
    }

    @Test
    fun removingTheTaskStopsTheSession() {
        val service = inBackground()
        service.onTaskRemoved(null)
        await(JobState.PAUSED)
        assertEquals(Reason.USER_STOP, job().reason)
        assertEnded(service)
    }

    @Test
    fun aCancelReleasesTheWakeLock() {
        val service = inBackground()
        model.cancel(job().id)
        await(JobState.CANCELLED)
        assertEnded(service)
    }

    @Test
    fun aFailureReleasesTheWakeLock() {
        enter()
        session.setBackground(true)
        choose()
        fixture().fault = Fault.TRUNCATED_SOURCE
        model.setRate(RateChoice.MIB_5)
        model.confirm(state.network)
        Device.until("claimed") { state.jobs.isNotEmpty() && state.jobs.single().attempt == 1 }
        val service = service()
        await(JobState.FAILED)
        Device.until("service end") { shadowOf(service).isStoppedBySelf }
        assertFalse(wakeLock()?.isHeld == true)
    }

    @Test
    fun aStickyRestartDoesNothing() {
        val service = service(null)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull(shadowOf(service).lastForegroundNotification)
    }

    @Test
    fun theSystemTimeLimitPausesEvenWhileTheAppIsVisible() {
        enter()
        session.setBackground(true)
        running()
        val service = service()
        Device.idle()
        // Nested in an unconfined loop, collectors only resume afterwards: a false-then-true pulse is lost.
        CoroutineScope(Dispatchers.Unconfined).launch { service.onTimeout(1, 1) }
        await(JobState.PAUSED)
        assertEquals(Reason.FOREGROUND_LEFT, job().reason)
    }

    @Test
    fun aCancelledFirstBuildLeavesOneLiveEngine() {
        val builds = java.util.concurrent.atomic.AtomicInteger()
        val counting = object : android.content.ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                if (name == "vault") builds.incrementAndGet()
                return super.getSharedPreferences(name, mode)
            }
        }
        // The one of setUp is built first, so that only the counted graph is in flight.
        Device.until("model") { state.mode == Mode.LIVE }
        val other = AppGraph(counting) { key }
        val scope = CoroutineScope(Dispatchers.Main)
        val first = scope.launch { other.ready() }
        Device.idle()
        while (builds.get() == 0) Thread.sleep(5)
        first.cancel()
        Device.until("cancelled") { first.isCompleted }
        val second = scope.launch { other.ready() }
        Device.until("ready") { second.isCompleted }
        assertEquals(1, builds.get())
    }

    @Test
    fun aDraftThatCannotBeQueuedSaysSoAndKeepsANewerOne() {
        enter()
        fun file(name: String) = LibraryFile(SourceRef.AllDebrid(name), name, null)
        model.choose(file("a"))
        val refused = state.draft!!
        model.waitForWifi()
        Device.until("notice") { state.notice != null }
        assertEquals(Notice(refused.id, StartResult.NotStartable), state.notice)
        assertEquals(refused, state.draft)
        model.waitForWifi()
        model.choose(file("b"))
        Device.until("notice") { state.notice != null }
        assertEquals("b", state.draft!!.file.name)
    }

    /** Runs on the default dispatcher until told to hold what comes next. */
    private class Held : CoroutineDispatcher() {
        private val waiting = mutableListOf<Pair<CoroutineContext, Runnable>>()
        private var holding = false

        @Synchronized
        fun hold() {
            holding = true
        }

        @Synchronized
        fun release() {
            holding = false
            waiting.forEach { (context, block) -> Dispatchers.Default.dispatch(context, block) }
            waiting.clear()
        }

        @Synchronized
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (holding) waiting += context to block else Dispatchers.Default.dispatch(context, block)
        }
    }
}
