package io.github.krlooo.nebula.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import io.github.krlooo.nebula.net.NetworkBinding
import io.github.krlooo.nebula.policy.DeviceSnapshot
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.NetworkSnapshot
import io.github.krlooo.nebula.policy.networkKindOf
import io.github.krlooo.nebula.transfer.Environment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Dns

/**
 * The phone, watched only between [register] and [unregister], both called on the main thread.
 * Unregistered, there is no network.
 */
class AndroidEnvironment(private val context: Context) : Environment {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    private val _network = MutableStateFlow(NetworkSnapshot.NONE)
    override val network: StateFlow<NetworkSnapshot> = _network.asStateFlow()
    private val _device = MutableStateFlow(DeviceSnapshot(100, charging = false, powerSave = false, thermalStatus = 0))
    override val device: StateFlow<DeviceSnapshot> = _device.asStateFlow()

    // Guarded by this: network callbacks arrive on their own thread.
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var current: Network? = null
    private var capabilities: NetworkCapabilities? = null
    private var blocked = false
    private var published: Network? = null
    private var ids = 0L

    // Read without the lock: the engine asks while holding its own, and it listens while we hold ours.
    @Volatile private var bound: Pair<Long, Network>? = null

    private var battery: Intent? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) battery = intent
            readDevice()
        }
    }
    private val thermal = PowerManager.OnThermalStatusChangedListener { status ->
        _device.value = _device.value.copy(thermalStatus = status)
    }

    override fun binding(networkId: Long): NetworkBinding? {
        val network = bound?.takeIf { it.first == networkId }?.second ?: return null
        return NetworkBinding(network.socketFactory, Dns { network.getAllByName(it).toList() })
    }

    /** The snapshots are current when this returns. */
    fun register() {
        if (callback != null) return
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply { addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) }
        // The return value is the sticky battery state.
        battery = ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        power.addThermalStatusListener(thermal)
        readDevice()

        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = update(this) { switchTo(network) }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = update(this) {
                switchTo(network)
                capabilities = networkCapabilities
            }

            override fun onBlockedStatusChanged(network: Network, isBlocked: Boolean) =
                update(this) { if (network == current) blocked = isBlocked }

            override fun onLost(network: Network) = update(this) { if (network == current) current = null }
        }
        synchronized(this) {
            callback = listener
            connectivity.registerDefaultNetworkCallback(listener)
            // Callbacks are asynchronous and wait for the lock; this is what is true right now.
            current = connectivity.activeNetwork
            capabilities = current?.let(connectivity::getNetworkCapabilities)
            blocked = false
            publish()
        }
    }

    fun unregister() {
        synchronized(this) {
            val listener = callback ?: return
            callback = null
            connectivity.unregisterNetworkCallback(listener)
            current = null
            publish()
        }
        context.unregisterReceiver(receiver)
        power.removeThermalStatusListener(thermal)
    }

    private fun switchTo(network: Network) {
        if (network == current) return
        current = network
        capabilities = null
        blocked = false
    }

    @Synchronized
    private fun update(from: ConnectivityManager.NetworkCallback, change: () -> Unit) {
        if (from !== callback) return
        change()
        publish()
    }

    /** A new id for every loss, replacement or kind change. */
    private fun publish() {
        val caps = capabilities
        val kind = when {
            current == null || blocked -> NetworkKind.NONE
            caps == null -> NetworkKind.UNKNOWN
            else -> kindOf(caps)
        }
        if (kind == _network.value.kind && current == published) return
        published = current
        val id = ++ids
        bound = current?.takeIf { kind != NetworkKind.NONE }?.let { id to it }
        _network.value = NetworkSnapshot(kind, id)
    }

    private fun kindOf(caps: NetworkCapabilities) = networkKindOf(
        wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
        validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
        notMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        notRoaming = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
    )

    private fun readDevice() {
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        _device.value = DeviceSnapshot(
            // A phone that does not say is not treated as empty.
            batteryPercent = if (level >= 0 && scale > 0) level * 100 / scale else 100,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            powerSave = power.isPowerSaveMode,
            thermalStatus = power.currentThermalStatus,
        )
    }
}
