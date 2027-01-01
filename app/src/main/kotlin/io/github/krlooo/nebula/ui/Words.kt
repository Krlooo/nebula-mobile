package io.github.krlooo.nebula.ui

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.data.Job
import io.github.krlooo.nebula.data.JobState
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.RateChoice
import io.github.krlooo.nebula.transfer.StartResult

/** Decimal units, as the providers count, in the phone's locale. */
@Composable
internal fun bytes(count: Long): String = Formatter.formatShortFileSize(LocalContext.current, count)

@Composable
internal fun sizeText(size: Long?): String =
    if (size == null || size <= 0) stringResource(R.string.size_unknown) else bytes(size)

@StringRes
internal fun Provider.label(): Int = when (this) {
    Provider.ALLDEBRID -> R.string.alldebrid
    Provider.TORBOX -> R.string.torbox
    Provider.ONEFICHIER -> R.string.onefichier
}

@StringRes
internal fun NetworkKind.label(): Int = when (this) {
    NetworkKind.UNMETERED_WIFI -> R.string.net_wifi
    NetworkKind.METERED_WIFI -> R.string.net_metered
    NetworkKind.CELLULAR -> R.string.net_cellular
    NetworkKind.ROAMING -> R.string.net_roaming
    NetworkKind.UNKNOWN -> R.string.net_unknown
    NetworkKind.NONE -> R.string.net_none
}

@StringRes
internal fun RateChoice.label(): Int = when (this) {
    RateChoice.MIB_1 -> R.string.rate_1
    RateChoice.MIB_2 -> R.string.rate_2
    RateChoice.MIB_5 -> R.string.rate_5
    RateChoice.MIB_10 -> R.string.rate_10
    RateChoice.UNLIMITED -> R.string.rate_none
}

/** What happened and what to do. Reasons with the same way out share a text. */
@StringRes
internal fun Reason.text(): Int = when (this) {
    Reason.NETWORK -> R.string.reason_network
    Reason.NO_NETWORK -> R.string.reason_no_network
    Reason.UNKNOWN_NETWORK -> R.string.reason_unknown_network
    Reason.NETWORK_CHANGED -> R.string.reason_network_changed
    Reason.RATE_LIMITED -> R.string.reason_busy
    Reason.CREDENTIAL_REJECTED -> R.string.reason_credential
    Reason.PROVIDER_ERROR, Reason.BAD_RESPONSE, Reason.RESPONSE_TOO_LARGE -> R.string.reason_provider
    Reason.DESTINATION_REJECTED -> R.string.reason_destination
    Reason.ENDPOINT_REJECTED, Reason.REDIRECT_REJECTED -> R.string.reason_address
    Reason.UNSUPPORTED_SOURCE -> R.string.reason_unsupported
    Reason.SOURCE_FAILED, Reason.SOURCE_TIMEOUT -> R.string.reason_source
    Reason.SIZE_CHANGED, Reason.TRUNCATED, Reason.OVERRUN -> R.string.reason_mismatch
    Reason.RECEIPT_MISSING, Reason.RECEIPT_INVALID -> R.string.reason_receipt
    Reason.BATTERY_LOW -> R.string.reason_battery
    Reason.THERMAL -> R.string.reason_thermal
    Reason.FOREGROUND_LEFT -> R.string.reason_left
    Reason.USER_STOP -> R.string.reason_stopped
    Reason.USER_CANCEL -> R.string.reason_cancelled
    Reason.PROCESS_DEATH -> R.string.reason_process
    Reason.INTERNAL -> R.string.reason_internal
}

/** For an uncertain job: only what stopped the check, never a way to send the file again. */
@StringRes
internal fun Reason.uncertainText(): Int = when (this) {
    Reason.NETWORK, Reason.NO_NETWORK, Reason.UNKNOWN_NETWORK, Reason.NETWORK_CHANGED -> R.string.uncertain_network
    Reason.RATE_LIMITED -> R.string.uncertain_busy
    Reason.CREDENTIAL_REJECTED -> R.string.uncertain_credential
    Reason.PROVIDER_ERROR, Reason.BAD_RESPONSE, Reason.RESPONSE_TOO_LARGE, Reason.DESTINATION_REJECTED,
    Reason.ENDPOINT_REJECTED, Reason.REDIRECT_REJECTED, Reason.UNSUPPORTED_SOURCE, Reason.SOURCE_FAILED,
    Reason.SOURCE_TIMEOUT, Reason.SIZE_CHANGED, Reason.TRUNCATED, Reason.OVERRUN,
    -> R.string.uncertain_error
    Reason.RECEIPT_MISSING, Reason.RECEIPT_INVALID -> R.string.uncertain_receipt
    Reason.BATTERY_LOW -> R.string.uncertain_battery
    Reason.THERMAL -> R.string.uncertain_thermal
    Reason.FOREGROUND_LEFT -> R.string.uncertain_left
    Reason.USER_STOP, Reason.USER_CANCEL -> R.string.uncertain_stopped
    Reason.PROCESS_DEATH -> R.string.uncertain_process
    Reason.INTERNAL -> R.string.uncertain_internal
}

/** What an action that did not start says. */
@StringRes
internal fun StartResult.text(): Int? = when (this) {
    StartResult.Started -> null
    StartResult.AlreadyActive -> R.string.notice_active
    is StartResult.NeedsConsent -> R.string.notice_consent
    is StartResult.Blocked -> reason.text()
    StartResult.LiveDisabled -> R.string.live_title
    StartResult.NotStartable -> R.string.notice_not_startable
}

/** The real state of a job in words. [network] is the current one. */
@StringRes
internal fun Job.title(network: NetworkKind): Int = when (state) {
    JobState.QUEUED ->
        if (!held && network != NetworkKind.UNMETERED_WIFI) R.string.state_waiting else R.string.state_queued
    JobState.TRANSFERRING -> when (network) {
        NetworkKind.UNMETERED_WIFI -> R.string.state_sending_wifi
        NetworkKind.METERED_WIFI -> R.string.state_sending_metered
        NetworkKind.CELLULAR -> R.string.state_sending_cellular
        NetworkKind.ROAMING -> R.string.state_sending_roaming
        NetworkKind.UNKNOWN, NetworkKind.NONE -> R.string.state_sending
    }
    JobState.AWAITING_RECEIPT -> R.string.state_awaiting
    JobState.UNCERTAIN -> R.string.state_uncertain
    JobState.PAUSED -> R.string.state_paused
    JobState.FAILED -> R.string.state_failed
    JobState.CANCELLED -> R.string.state_cancelled
    JobState.RECEIVED -> R.string.state_received
}
