package io.github.krlooo.nebula

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.time.Duration

/** The fake phone shared by the Android tests. */
object Device {
    val connectivity: ConnectivityManager
        get() = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)

    val callback get() = shadowOf(connectivity).networkCallbacks.single()

    fun capabilities(vararg transports: Int, metered: Boolean = false): NetworkCapabilities =
        ShadowNetworkCapabilities.newInstance().also { capabilities ->
            val shadow = shadowOf(capabilities)
            transports.forEach { shadow.addTransportType(it) }
            shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
            if (!metered) shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }

    fun wifi(metered: Boolean = false) = capabilities(NetworkCapabilities.TRANSPORT_WIFI, metered = metered)

    fun cellular() = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, metered = true)

    /** What a later registration reads. */
    fun network(capabilities: NetworkCapabilities) =
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)

    /** What a registered callback is told. */
    fun change(capabilities: NetworkCapabilities) {
        network(capabilities)
        callback.onCapabilitiesChanged(connectivity.activeNetwork!!, capabilities)
    }

    fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs the main looper until [done], while other threads work. */
    fun until(what: String = "condition", done: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000
        while (true) {
            // The clock moves too, for the delays the code waits out.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (done()) return
            check(System.nanoTime() < end) { "never: $what" }
            Thread.sleep(5)
        }
    }
}
