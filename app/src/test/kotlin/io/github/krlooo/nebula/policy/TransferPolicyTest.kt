package io.github.krlooo.nebula.policy

import io.github.krlooo.nebula.policy.NetworkKind.CELLULAR
import io.github.krlooo.nebula.policy.NetworkKind.METERED_WIFI
import io.github.krlooo.nebula.policy.NetworkKind.NONE
import io.github.krlooo.nebula.policy.NetworkKind.ROAMING
import io.github.krlooo.nebula.policy.NetworkKind.UNKNOWN
import io.github.krlooo.nebula.policy.NetworkKind.UNMETERED_WIFI
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferPolicyTest {
    private val healthy = DeviceSnapshot(batteryPercent = 80, charging = false, powerSave = false, thermalStatus = 0)

    private fun kind(
        wifi: Boolean = false,
        cellular: Boolean = false,
        validated: Boolean = true,
        captive: Boolean = false,
        notMetered: Boolean = true,
        notRoaming: Boolean = true,
    ) = networkKindOf(wifi, cellular, validated, captive, notMetered, notRoaming)

    private fun decide(
        kind: NetworkKind,
        device: DeviceSnapshot = healthy,
        rate: RateChoice = RateChoice.DEFAULT,
        consent: CostConsent? = null,
        job: String = "job",
        network: Long = 7,
    ) = TransferPolicy.evaluate(NetworkSnapshot(kind, network), device, rate, job, consent)

    @Test
    fun mapsCapabilities() {
        assertEquals(UNMETERED_WIFI, kind(wifi = true))
        assertEquals(METERED_WIFI, kind(wifi = true, notMetered = false))
        assertEquals(CELLULAR, kind(cellular = true))
        assertEquals(ROAMING, kind(cellular = true, notRoaming = false))
        // VPN showing both transports.
        assertEquals(CELLULAR, kind(wifi = true, cellular = true))
        assertEquals(ROAMING, kind(wifi = true, cellular = true, notRoaming = false))
        // Passpoint Wi-Fi can roam too.
        assertEquals(ROAMING, kind(wifi = true, notRoaming = false))
        assertEquals(ROAMING, kind(wifi = true, notRoaming = false, notMetered = false))
        // VPN or ethernet without a visible Wi-Fi or cellular transport.
        assertEquals(UNKNOWN, kind())
        assertEquals(UNKNOWN, kind(wifi = true, validated = false))
        assertEquals(UNKNOWN, kind(wifi = true, captive = true))
    }

    @Test
    fun onlyUnmeteredWifiRunsWithoutConsent() {
        assertEquals(Decision.Allow(5L shl 20), decide(UNMETERED_WIFI))
        for (kind in listOf(METERED_WIFI, CELLULAR, ROAMING)) assertEquals(Decision.NeedsConsent(kind), decide(kind))
        assertEquals(Decision.Block(BlockReason.UNKNOWN_NETWORK), decide(UNKNOWN, consent = CostConsent("job", 7, UNKNOWN)))
        assertEquals(Decision.Block(BlockReason.NO_NETWORK), decide(NONE, consent = CostConsent("job", 7, NONE)))
    }

    @Test
    fun consentCoversExactlyOneJobNetworkAndKind() {
        val consent = CostConsent("job", 7, CELLULAR)
        assertEquals(Decision.Allow(5L shl 20), decide(CELLULAR, consent = consent))
        assertEquals(Decision.NeedsConsent(CELLULAR), decide(CELLULAR, consent = consent, job = "other"))
        assertEquals(Decision.NeedsConsent(CELLULAR), decide(CELLULAR, consent = consent, network = 8))
        assertEquals(Decision.NeedsConsent(ROAMING), decide(ROAMING, consent = consent))
        assertEquals(Decision.NeedsConsent(METERED_WIFI), decide(METERED_WIFI, consent = consent))
    }

    @Test
    fun lowBatteryAndHeatStop() {
        assertEquals(Decision.Block(BlockReason.BATTERY_LOW), decide(UNMETERED_WIFI, healthy.copy(batteryPercent = 14)))
        assertEquals(Decision.Allow(5L shl 20), decide(UNMETERED_WIFI, healthy.copy(batteryPercent = 15)))
        assertEquals(Decision.Allow(5L shl 20), decide(UNMETERED_WIFI, healthy.copy(batteryPercent = 3, charging = true)))
        assertEquals(Decision.Block(BlockReason.THERMAL), decide(UNMETERED_WIFI, healthy.copy(thermalStatus = 3)))
        assertEquals(Decision.Block(BlockReason.THERMAL), decide(CELLULAR, healthy.copy(thermalStatus = 4)))
    }

    @Test
    fun lowestRateCapWins() {
        val oneMib = Decision.Allow(1L shl 20)
        assertEquals(oneMib, decide(UNMETERED_WIFI, healthy.copy(thermalStatus = 2)))
        assertEquals(oneMib, decide(UNMETERED_WIFI, healthy.copy(powerSave = true), RateChoice.UNLIMITED))
        assertEquals(Decision.Allow(2L shl 20), decide(UNMETERED_WIFI, rate = RateChoice.MIB_2))
        assertEquals(Decision.Allow(null), decide(UNMETERED_WIFI, rate = RateChoice.UNLIMITED))
    }

    @Test
    fun estimatesBothDirections() {
        assertEquals(TrafficEstimate.Known(5, 5, 10), TrafficEstimate.of(5))
        for (size in listOf(null, 0L, -1L)) assertEquals(TrafficEstimate.Unknown, TrafficEstimate.of(size))
        assertEquals(
            TrafficEstimate.Known(300_000_000_000, 300_000_000_000, 600_000_000_000),
            TrafficEstimate.of(300_000_000_000),
        )
        assertEquals(TrafficEstimate.TooLarge, TrafficEstimate.of(300_000_000_001))
        assertEquals(TrafficEstimate.TooLarge, TrafficEstimate.of(Long.MAX_VALUE))
    }
}
