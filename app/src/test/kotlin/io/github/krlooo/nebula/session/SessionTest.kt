package io.github.krlooo.nebula.session

import android.app.NotificationManager
import io.github.krlooo.nebula.Device
import io.github.krlooo.nebula.policy.NetworkKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class SessionTest {
    private val app = RuntimeEnvironment.getApplication()
    private val environment = AndroidEnvironment(app)
    private val prefs = app.getSharedPreferences("test-settings", 0)
    private var starts = 0
    private var refuse: RuntimeException? = null
    private val session = session()

    private fun session() = Session(app, environment, prefs) {
        refuse?.let { throw it }
        starts++
    }

    private fun canRun() = session.canRun.value

    private fun later(seconds: Long) = shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun visible() {
        Device.network(Device.wifi())
        session.onStart()
        session.onResume()
    }

    @Test
    fun leavingStopsAndRotationDoesNot() {
        assertFalse(canRun())
        visible()
        assertTrue(canRun())
        assertEquals("fresh at once", NetworkKind.UNMETERED_WIFI, environment.network.value.kind)
        session.onStop(changingConfigurations = true)
        assertTrue(canRun())
        session.onStart()
        session.onStop(changingConfigurations = false)
        assertFalse(canRun())
        assertEquals("unregistered", NetworkKind.NONE, environment.network.value.kind)
    }

    @Test
    fun aSecondActivityOutlivesTheStopOfTheFirst() {
        visible()
        session.onStart() // the new one starts before the old one stops
        session.onStop(false)
        assertTrue(canRun())
        session.onStop(false)
        assertFalse(canRun())
    }

    @Test
    fun aSystemScreenIsAllowedForTwoMinutes() {
        visible()
        session.expectSystemScreen()
        session.onStop(false)
        later(119)
        assertTrue(canRun())
        later(2)
        assertFalse(canRun())
    }

    @Test
    fun returningEndsTheAllowance() {
        visible()
        session.expectSystemScreen()
        session.onResume() // a dialog: the activity never stopped
        session.onStop(false)
        assertFalse(canRun())
    }

    @Test
    fun backgroundIsOffByDefaultAndNeedsNotifications() {
        assertFalse(session.background.value)
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        notifications.setNotificationsEnabled(false)
        session.setBackground(true)
        assertFalse(session.background.value)
        assertEquals(BackgroundRefusal.NOTIFICATIONS_DENIED, session.refusal.value)
        visible()
        session.userStarted()
        assertEquals(0, starts)
        notifications.setNotificationsEnabled(true)
        session.setBackground(true)
        assertTrue(session.background.value)
        assertEquals(null, session.refusal.value)
        assertTrue("persisted", session().background.value)
    }

    @Test
    fun anOptedInSessionRunsOnAfterLeavingUntilSwitchedOff() {
        session.setBackground(true)
        visible()
        session.userStarted()
        assertEquals(1, starts)
        session.serviceStarted()
        session.onStop(false)
        assertTrue(canRun())
        session.setBackground(false)
        assertFalse(canRun())
    }

    @Test
    fun leavingBeforeTheServiceIsUpStopsTheRun() {
        session.setBackground(true)
        visible()
        session.userStarted()
        session.onStop(false)
        assertFalse(canRun())
    }

    @Test
    fun aRefusedServiceTurnsBackgroundOff() {
        for (error in listOf(SecurityException(), IllegalStateException())) {
            refuse = error
            session.setBackground(true)
            visible()
            session.userStarted()
            assertFalse(session.background.value)
            assertEquals(BackgroundRefusal.SERVICE_REFUSED, session.refusal.value)
            session.onStop(false)
            assertFalse(canRun())
        }
    }
}
