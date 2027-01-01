package io.github.krlooo.nebula.session

import android.content.Intent
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.os.BatteryManager
import android.os.PowerManager
import io.github.krlooo.nebula.Device
import io.github.krlooo.nebula.policy.DeviceSnapshot
import io.github.krlooo.nebula.policy.NetworkKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork

@RunWith(RobolectricTestRunner::class)
class AndroidEnvironmentTest {
    private val app = RuntimeEnvironment.getApplication()
    private val environment = AndroidEnvironment(app)
    private val ids = mutableSetOf<Long>()

    private fun assertNew(kind: NetworkKind) {
        val snapshot = environment.network.value
        assertEquals(kind, snapshot.kind)
        assertTrue("id ${snapshot.networkId} was used", ids.add(snapshot.networkId))
    }

    private fun bound() = environment.binding(environment.network.value.networkId)

    @Test
    fun everyLossReplacementAndKindChangeGetsANewId() {
        Device.network(Device.wifi())
        environment.register()
        assertNew(NetworkKind.UNMETERED_WIFI)
        assertNotNull(bound())
        val first = Device.connectivity.activeNetwork!!
        val id = environment.network.value.networkId
        Device.callback.onAvailable(first)
        Device.callback.onCapabilitiesChanged(first, Device.wifi())
        assertEquals("nothing changed", id, environment.network.value.networkId)
        Device.callback.onCapabilitiesChanged(first, Device.wifi(metered = true))
        assertNew(NetworkKind.METERED_WIFI)
        assertNull("an old id", environment.binding(id))
        val second = ShadowNetwork.newInstance(77)
        Device.callback.onAvailable(second)
        assertNew(NetworkKind.UNKNOWN)
        Device.callback.onCapabilitiesChanged(second, Device.wifi())
        assertNew(NetworkKind.UNMETERED_WIFI)
        Device.callback.onLost(first)
        assertEquals("a stale loss", NetworkKind.UNMETERED_WIFI, environment.network.value.kind)
        Device.callback.onLost(second)
        assertNew(NetworkKind.NONE)
        assertNull(bound())
        Device.callback.onCapabilitiesChanged(second, Device.wifi())
        assertNew(NetworkKind.UNMETERED_WIFI)
    }

    @Test
    fun aVpnAndABlockedNetwork() {
        Device.network(Device.capabilities(TRANSPORT_VPN))
        environment.register()
        assertNew(NetworkKind.UNKNOWN)
        Device.change(Device.capabilities(TRANSPORT_VPN, TRANSPORT_WIFI))
        assertNew(NetworkKind.UNMETERED_WIFI)
        Device.change(Device.capabilities(TRANSPORT_VPN, TRANSPORT_WIFI, TRANSPORT_CELLULAR, metered = true))
        assertNew(NetworkKind.CELLULAR)
        val network = Device.connectivity.activeNetwork!!
        Device.callback.onBlockedStatusChanged(network, true)
        assertNew(NetworkKind.NONE)
        assertNull(bound())
        Device.callback.onBlockedStatusChanged(network, false)
        assertNew(NetworkKind.CELLULAR)
        assertNotNull(bound())
    }

    @Test
    fun unregisteredIsNoNetworkAndIgnoresLateCallbacks() {
        Device.network(Device.wifi())
        assertEquals(NetworkKind.NONE, environment.network.value.kind)
        environment.register()
        environment.register()
        val late = Device.callback
        environment.unregister()
        assertEquals(NetworkKind.NONE, environment.network.value.kind)
        assertTrue(shadowOf(Device.connectivity).networkCallbacks.isEmpty())
        late.onCapabilitiesChanged(Device.connectivity.activeNetwork!!, Device.wifi())
        assertEquals(NetworkKind.NONE, environment.network.value.kind)
    }

    @Suppress("DEPRECATION")
    private fun battery(level: Int, status: Int) = app.sendStickyBroadcast(
        Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, level)
            .putExtra(BatteryManager.EXTRA_SCALE, 200).putExtra(BatteryManager.EXTRA_STATUS, status),
    )

    @Test
    fun batteryPowerSaveAndHeatAreReadAtOnceAndFollowed() {
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        battery(28, BatteryManager.BATTERY_STATUS_DISCHARGING)
        power.setIsPowerSaveMode(true)
        power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_MODERATE)
        environment.register()
        assertEquals(DeviceSnapshot(14, false, true, 2), environment.device.value)
        battery(100, BatteryManager.BATTERY_STATUS_CHARGING)
        Device.idle()
        assertEquals(DeviceSnapshot(50, true, true, 2), environment.device.value)
        power.setIsPowerSaveMode(false)
        app.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_SEVERE)
        Device.idle()
        assertEquals(DeviceSnapshot(50, true, false, 3), environment.device.value)
    }
}
