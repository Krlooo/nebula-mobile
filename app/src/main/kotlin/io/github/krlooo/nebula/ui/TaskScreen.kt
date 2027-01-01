package io.github.krlooo.nebula.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.UiState
import io.github.krlooo.nebula.data.Job
import io.github.krlooo.nebula.data.JobState
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.policy.Decision
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.NetworkSnapshot
import io.github.krlooo.nebula.policy.RateChoice
import io.github.krlooo.nebula.policy.TrafficEstimate
import io.github.krlooo.nebula.transfer.StartResult
import kotlinx.coroutines.launch

internal class TaskActions(
    val start: (NetworkSnapshot) -> Unit,
    val stop: () -> Unit,
    val cancel: () -> Unit,
    val check: (NetworkSnapshot) -> Unit,
    val missing: () -> Unit,
    val remove: () -> Unit,
    val receipt: suspend () -> String?,
    val wifiPanel: () -> Unit,
    val another: () -> Unit,
)

private enum class Ask { CANCEL, MISSING, REMOVE }

/** The detail pane: one job, its real state, and what can be done about it. */
@Composable
internal fun TaskPane(
    state: UiState,
    job: Job,
    actions: TaskActions,
    background: Boolean,
    modifier: Modifier = Modifier,
    back: (() -> Unit)? = null,
) {
    // A question does not outlive the state it was asked in.
    var ask by remember(job.id, job.state) { mutableStateOf<Ask?>(null) }
    var link by remember(job.id) { mutableStateOf<String?>(null) }
    var linkLost by remember(job.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val seen = state.network
    val progress = state.active?.takeIf { it.jobId == job.id }
    val total = (TrafficEstimate.of(job.size) as? TrafficEstimate.Known)?.total ?: job.size
    val source = stringResource(job.provider.label())
    val startable = job.state == JobState.QUEUED || job.state == JobState.PAUSED || job.state == JobState.FAILED

    Screen(
        modifier,
        back = back,
        backLabel = if (back == null) "" else stringResource(R.string.home_title),
        bottom = {
            // A run that is ending has nothing left to ask it.
            if (progress?.stopping != true) when (job.state) {
                JobState.QUEUED, JobState.PAUSED, JobState.FAILED -> {
                    if (state.active == null) {
                        val start = if (job.state == JobState.QUEUED) R.string.task_start else R.string.task_restart
                        when (val decision = state.decision) {
                            is Decision.Allow -> Primary(stringResource(start)) { actions.start(seen) }
                            is Decision.NeedsConsent -> {
                                Primary(stringResource(R.string.wifi_settings), actions.wifiPanel)
                                val once = if (decision.kind == NetworkKind.METERED_WIFI) R.string.use_wifi_once else R.string.use_data_once
                                Quiet(stringResource(once, bytes(total))) { actions.start(seen) }
                            }
                            is Decision.Block ->
                                if (seen.kind == NetworkKind.NONE || seen.kind == NetworkKind.UNKNOWN) {
                                    Primary(stringResource(R.string.wifi_settings), actions.wifiPanel)
                                }
                        }
                    }
                    if (job.state == JobState.FAILED) {
                        Quiet(stringResource(R.string.task_remove)) { actions.remove() }
                    } else {
                        Quiet(stringResource(R.string.task_cancel), onClick = actions.cancel)
                    }
                }
                JobState.TRANSFERRING -> {
                    Primary(stringResource(R.string.action_stop), actions.stop)
                    Quiet(stringResource(R.string.task_cancel)) { ask = Ask.CANCEL }
                }
                // Stopping here cannot take the file back, so there is nothing to cancel.
                JobState.AWAITING_RECEIPT -> Quiet(stringResource(R.string.action_stop), onClick = actions.stop)
                JobState.UNCERTAIN -> {
                    when (seen.kind) {
                        NetworkKind.CELLULAR, NetworkKind.ROAMING -> Body(stringResource(R.string.task_check_data))
                        NetworkKind.METERED_WIFI -> Body(stringResource(R.string.task_check_wifi))
                        else -> Unit
                    }
                    Primary(stringResource(R.string.task_check)) { actions.check(seen) }
                    Quiet(stringResource(R.string.task_missing)) { ask = Ask.MISSING }
                }
                JobState.RECEIVED, JobState.CANCELLED -> {
                    Primary(stringResource(R.string.pick_other), actions.another)
                    Quiet(stringResource(R.string.task_remove)) {
                        // Only a receipt link is worth a question.
                        if (job.state == JobState.RECEIVED) ask = Ask.REMOVE else actions.remove()
                    }
                }
            }
        },
    ) {
        Title(
            stringResource(if (progress?.stopping == true) R.string.state_stopping else job.title(seen.kind)),
            live = true,
            color = if (job.state == JobState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        Text(job.name, style = MaterialTheme.typography.titleLarge)
        Body(bytes(job.size))
        Route(source)

        if (state.checking == job.id) Body(stringResource(R.string.task_checking), live = true)
        // Only an answer without a receipt is "not yet"; any other end says its own reason below.
        if (state.checked == job.id && job.state == JobState.UNCERTAIN && job.reason == Reason.RECEIPT_MISSING) {
            Body(stringResource(R.string.task_checked), live = true)
        }
        state.notice?.takeIf { it.jobId == job.id }?.result?.let { result ->
            val blocked = (result as? StartResult.Blocked)?.reason?.takeIf { job.state == JobState.UNCERTAIN }
            (blocked?.uncertainText() ?: result.text())?.let { Body(stringResource(it), live = true) }
        }
        // Why it cannot start now, or what starting it here costs, next to the buttons that depend on it.
        if (startable && state.active == null) {
            when (val decision = state.decision) {
                is Decision.Allow -> Unit
                is Decision.NeedsConsent -> CostNotice(decision.kind, total)
                is Decision.Block -> Notice(
                    stringResource(R.string.blocked_title),
                    stringResource(Reason.valueOf(decision.reason.name).text()),
                )
            }
        }

        when (job.state) {
            JobState.QUEUED -> {
                Body(stringResource(if (job.held) R.string.task_held else R.string.task_auto))
                Fact(stringResource(R.string.review_total), stringResource(R.string.about, bytes(total)), strong = true)
                Fact(stringResource(R.string.review_network), stringResource(seen.kind.label()))
            }
            JobState.PAUSED, JobState.FAILED -> {
                job.reason?.let { Body(stringResource(it.text()), color = MaterialTheme.colorScheme.onSurface) }
                if (job.bytesUp > 0) Body(stringResource(R.string.task_sent_before, bytes(job.bytesUp), bytes(job.size)))
                Body(stringResource(R.string.task_restart_cost, bytes(total)))
                Fact(stringResource(R.string.review_network), stringResource(seen.kind.label()))
            }
            JobState.TRANSFERRING, JobState.AWAITING_RECEIPT -> {
                if (job.state == JobState.AWAITING_RECEIPT) Body(stringResource(R.string.task_awaiting))
                if (progress != null) {
                    ProgressLine(stringResource(R.string.task_downloaded, source), progress.bytesDown, progress.size)
                    ProgressLine(stringResource(R.string.task_uploaded), progress.bytesUp, progress.size)
                    // The run's own limit: battery saver or heat can lower the chosen one.
                    val rate = RateChoice.entries.first { it.bytesPerSecond == progress.rateLimit }
                    Fact(stringResource(R.string.task_limit), stringResource(rate.label()))
                }
                if (job.state == JobState.TRANSFERRING) {
                    Body(stringResource(if (background) R.string.task_background else R.string.task_foreground))
                    Body(stringResource(R.string.task_stop_help))
                }
            }
            JobState.UNCERTAIN -> {
                Body(stringResource(R.string.task_uncertain), color = MaterialTheme.colorScheme.onSurface)
                job.reason?.let { Body(stringResource(it.uncertainText())) }
                Body(stringResource(R.string.task_uncertain_help))
            }
            JobState.CANCELLED -> Body(stringResource(Reason.USER_CANCEL.text()))
            JobState.RECEIVED -> {
                Body(stringResource(R.string.task_processing))
                Fact(stringResource(R.string.task_nebula), stringResource(R.string.task_nebula_none))
                val shown = link
                when {
                    shown != null -> {
                        // Not selectable: a selection would copy the private link without the sensitive flag.
                        Body(shown, color = MaterialTheme.colorScheme.onSurface)
                        Quiet(stringResource(R.string.task_copy)) {
                            val clip = ClipData.newPlainText(null, shown)
                            // ClipDescription.EXTRA_IS_SENSITIVE, by value: it is read from API 33 on.
                            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                        }
                    }
                    linkLost -> Body(stringResource(R.string.task_receipt_lost))
                    else -> Quiet(stringResource(R.string.task_show_receipt)) {
                        scope.launch {
                            link = actions.receipt()
                            linkLost = link == null
                        }
                    }
                }
            }
        }
        if (startable && state.active != null) Body(stringResource(R.string.task_other_active))
    }

    val dismiss = { ask = null }
    when (ask) {
        null -> Unit
        Ask.CANCEL -> Confirm(
            stringResource(R.string.task_cancel_title),
            stringResource(R.string.task_cancel_body),
            stringResource(R.string.task_cancel_confirm),
            stringResource(R.string.task_cancel_keep),
            actions.cancel,
            dismiss,
        )
        Ask.MISSING -> Confirm(
            stringResource(R.string.task_missing_title),
            stringResource(R.string.task_missing_body, bytes(total)),
            stringResource(R.string.task_missing_confirm),
            stringResource(R.string.cancel),
            actions.missing,
            dismiss,
        )
        Ask.REMOVE -> Confirm(
            stringResource(R.string.task_remove_title),
            stringResource(R.string.task_remove_body),
            stringResource(R.string.task_remove),
            stringResource(R.string.cancel),
            actions.remove,
            dismiss,
        )
    }
}
