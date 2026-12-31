package io.github.krlooo.nebula.policy

enum class NetworkKind { UNMETERED_WIFI, METERED_WIFI, CELLULAR, ROAMING, UNKNOWN, NONE }

data class NetworkSnapshot(val kind: NetworkKind, val networkId: Long) {
    companion object {
        val NONE = NetworkSnapshot(NetworkKind.NONE, 0)
    }
}

/**
 * Maps the NetworkCapabilities of the active network. No active network is [NetworkKind.NONE].
 * Cellular wins over Wi-Fi: a VPN lists both transports and may be using either.
 */
fun networkKindOf(
    wifi: Boolean,
    cellular: Boolean,
    validated: Boolean,
    captivePortal: Boolean,
    notMetered: Boolean,
    notRoaming: Boolean,
): NetworkKind = when {
    !validated || captivePortal -> NetworkKind.UNKNOWN
    cellular -> if (notRoaming) NetworkKind.CELLULAR else NetworkKind.ROAMING
    // Passpoint Wi-Fi can roam too.
    wifi && !notRoaming -> NetworkKind.ROAMING
    wifi -> if (notMetered) NetworkKind.UNMETERED_WIFI else NetworkKind.METERED_WIFI
    else -> NetworkKind.UNKNOWN
}

/** [thermalStatus] is PowerManager.THERMAL_STATUS_*. */
data class DeviceSnapshot(val batteryPercent: Int, val charging: Boolean, val powerSave: Boolean, val thermalStatus: Int)

/** Permission to spend metered data. Held in memory for one start; never persisted. */
data class CostConsent(val jobId: String, val networkId: Long, val kind: NetworkKind)

enum class RateChoice(val bytesPerSecond: Long?) {
    MIB_1(1L shl 20), MIB_2(2L shl 20), MIB_5(5L shl 20), MIB_10(10L shl 20), UNLIMITED(null);

    companion object {
        val DEFAULT = MIB_5
    }
}

enum class BlockReason { NO_NETWORK, UNKNOWN_NETWORK, BATTERY_LOW, THERMAL }

sealed interface Decision {
    /** A null rate means no limit. */
    data class Allow(val rateBytesPerSecond: Long?) : Decision
    data class NeedsConsent(val kind: NetworkKind) : Decision
    data class Block(val reason: BlockReason) : Decision
}

object TransferPolicy {
    /** Pure: evaluate again on every change, during a run with the same consent it started with. */
    fun evaluate(
        network: NetworkSnapshot,
        device: DeviceSnapshot,
        userRate: RateChoice,
        jobId: String,
        consent: CostConsent?,
    ): Decision {
        if (!device.charging && device.batteryPercent < MIN_BATTERY_PERCENT) return Decision.Block(BlockReason.BATTERY_LOW)
        if (device.thermalStatus >= THERMAL_SEVERE) return Decision.Block(BlockReason.THERMAL)
        when (network.kind) {
            NetworkKind.NONE -> return Decision.Block(BlockReason.NO_NETWORK)
            NetworkKind.UNKNOWN -> return Decision.Block(BlockReason.UNKNOWN_NETWORK)
            NetworkKind.UNMETERED_WIFI -> Unit
            NetworkKind.METERED_WIFI, NetworkKind.CELLULAR, NetworkKind.ROAMING ->
                if (consent != CostConsent(jobId, network.networkId, network.kind)) return Decision.NeedsConsent(network.kind)
        }
        val backOff = device.powerSave || device.thermalStatus >= THERMAL_MODERATE
        val caps = listOfNotNull(userRate.bytesPerSecond, RateChoice.MIB_1.bytesPerSecond.takeIf { backOff })
        return Decision.Allow(caps.minOrNull())
    }

    private const val MIN_BATTERY_PERCENT = 15

    // PowerManager.THERMAL_STATUS_MODERATE and _SEVERE.
    private const val THERMAL_MODERATE = 2
    private const val THERMAL_SEVERE = 3
}

sealed interface TrafficEstimate {
    data class Known(val down: Long, val up: Long, val total: Long) : TrafficEstimate
    data object Unknown : TrafficEstimate
    data object TooLarge : TrafficEstimate

    companion object {
        /** 1fichier's documented per-file limit, read as decimal gigabytes. */
        const val MAX_FILE_BYTES = 300_000_000_000L

        fun of(size: Long?): TrafficEstimate = when {
            size == null || size <= 0 -> Unknown
            size > MAX_FILE_BYTES -> TooLarge
            // Cannot overflow below the limit; addExact keeps it that way if the limit is raised.
            else -> Known(size, size, Math.addExact(size, size))
        }
    }
}
