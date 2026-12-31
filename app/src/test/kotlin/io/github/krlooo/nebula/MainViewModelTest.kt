package io.github.krlooo.nebula

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.PowerManager
import androidx.lifecycle.SavedStateHandle
import io.github.krlooo.nebula.data.JobState
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.fixtures.Fault
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.RateChoice
import io.github.krlooo.nebula.session.TransferService
import io.github.krlooo.nebula.transfer.StartResult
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
import javax.crypto.KeyGenerator

/** The test mode from end to end: the view model, the real engine and the loopback providers. */
@RunWith(RobolectricTestRunner::class)
class MainViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as NebulaApp
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val graph = AppGraph(app) { key }.also { app.graph = it }
    private val saved = SavedStateHandle()
    private val model = MainViewModel(graph, saved)
    private val state get() = model.state.value
    private val session = graph.session

    @After
    fun tearDown() {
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
        assertEquals(8L shl 20, job().bytesUp)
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
    fun savedStateHoldsOnlyTheDraftId() {
        enter()
        choose()
        assertEquals(setOf("draftId"), saved.keys())
        assertEquals(state.draft!!.id, saved.get<String>("draftId"))
    }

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
}
