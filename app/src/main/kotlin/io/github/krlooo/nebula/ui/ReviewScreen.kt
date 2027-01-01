package io.github.krlooo.nebula.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.krlooo.nebula.Draft
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.UiState
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.policy.BlockReason
import io.github.krlooo.nebula.policy.Decision
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.NetworkSnapshot
import io.github.krlooo.nebula.policy.TrafficEstimate
import io.github.krlooo.nebula.data.Reason

internal class ReviewActions(
    /** Sends now, with consent for the network in the argument. */
    val confirm: (NetworkSnapshot) -> Unit,
    /** Queues only. */
    val wait: () -> Unit,
    val connectFichier: () -> Unit,
    /** Back to the file list. */
    val another: () -> Unit,
    val testMode: () -> Unit,
    val wifiPanel: () -> Unit,
)

/** The cost decision, made before any download link is created. */
@Composable
internal fun ReviewScreen(state: UiState, draft: Draft, back: () -> Unit, actions: ReviewActions, background: Background) {
    val source = stringResource(draft.provider.label())
    val estimate = draft.estimate
    // What was drawn is what gets consented to.
    val seen = state.network
    val decision = state.decision
    val sendable = !state.liveDisabled && estimate is TrafficEstimate.Known && Provider.ONEFICHIER in state.connected
    val busy = state.active != null
    val consent = (decision as? Decision.NeedsConsent)?.takeUnless { busy }
    val network = (decision as? Decision.Block)?.reason
    val offline = network == BlockReason.NO_NETWORK || network == BlockReason.UNKNOWN_NETWORK
    // Another send, low battery or heat: no network would start it now.
    val queueOnly = busy || (network != null && !offline)

    Screen(
        back = back,
        backLabel = stringResource(draft.provider.label()),
        bottom = {
            when {
                state.liveDisabled && state.testModeAvailable -> {
                    Primary(stringResource(R.string.test_use), actions.testMode)
                    Quiet(stringResource(R.string.live_back), onClick = actions.another)
                }
                state.liveDisabled -> Primary(stringResource(R.string.live_back), actions.another)
                estimate !is TrafficEstimate.Known -> Primary(stringResource(R.string.pick_other), actions.another)
                !sendable -> Primary(stringResource(R.string.review_connect_fichier), actions.connectFichier)
                queueOnly -> Primary(stringResource(R.string.review_add), actions.wait)
                decision is Decision.Allow -> Primary(stringResource(R.string.review_confirm)) { actions.confirm(seen) }
                else -> {
                    Primary(stringResource(R.string.review_wait), actions.wait)
                    if (consent != null) {
                        val once = if (consent.kind == NetworkKind.METERED_WIFI) R.string.use_wifi_once else R.string.use_data_once
                        Quiet(stringResource(once, bytes(estimate.total))) { actions.confirm(seen) }
                    } else if (offline) {
                        Quiet(stringResource(R.string.wifi_settings), onClick = actions.wifiPanel)
                    }
                }
            }
        },
    ) {
        Title(stringResource(R.string.review_title))
        // Wraps as far as it needs: the user must be able to read all of it.
        Text(draft.file.name, style = MaterialTheme.typography.titleLarge)
        Body(sizeText(draft.file.size))
        Route(source)

        // What stops the send, or what it costs, comes before the figures.
        when {
            state.liveDisabled -> Notice(
                stringResource(R.string.live_title),
                stringResource(if (state.testModeAvailable) R.string.live_body else R.string.live_body_release),
            )
            estimate == TrafficEstimate.Unknown ->
                Notice(stringResource(R.string.size_unknown), stringResource(R.string.unknown_size_body))
            estimate == TrafficEstimate.TooLarge ->
                Notice(stringResource(R.string.too_large_title), stringResource(R.string.too_large_body))
            !sendable -> Body(stringResource(R.string.review_fichier_missing))
            busy -> Body(stringResource(R.string.review_busy))
            consent != null -> CostNotice(consent.kind, estimate.total)
            network != null -> Notice(
                stringResource(R.string.blocked_title),
                stringResource(
                    when (network) {
                        BlockReason.BATTERY_LOW -> R.string.review_battery
                        BlockReason.THERMAL -> R.string.review_thermal
                        BlockReason.NO_NETWORK, BlockReason.UNKNOWN_NETWORK -> Reason.valueOf(network.name).text()
                    },
                ),
            )
        }
        state.notice?.takeIf { it.jobId == draft.id }?.result?.text()?.let { Body(stringResource(it), live = true) }

        if (estimate is TrafficEstimate.Known) {
            Fact(stringResource(R.string.review_download), bytes(estimate.down))
            Fact(stringResource(R.string.review_upload), bytes(estimate.up))
            Fact(stringResource(R.string.review_total), stringResource(R.string.about, bytes(estimate.total)), strong = true)
        }
        Fact(stringResource(R.string.review_network), stringResource(seen.kind.label()))
        if (sendable) {
            BackgroundSwitch(background)
            if (!queueOnly && decision !is Decision.Allow) Body(stringResource(R.string.review_wait_note))
        }
        Body(stringResource(R.string.review_no_copy))
        Section(stringResource(R.string.review_who_title))
        Body(stringResource(R.string.review_who, source))
    }
}
