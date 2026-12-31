package io.github.krlooo.nebula.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.krlooo.nebula.Mode
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.UiState
import io.github.krlooo.nebula.data.Job
import io.github.krlooo.nebula.data.JobState

/** A ruled row that opens something: a title and a line under it. */
@Composable
internal fun Entry(title: String, detail: String, selected: Boolean = false, onClick: (() -> Unit)?) {
    Column {
        Column(
            Modifier.fillMaxWidth()
                .then(if (onClick == null) Modifier.semantics(mergeDescendants = true) {} else Modifier.clickable(role = Role.Button, onClick = onClick))
                .semantics { if (selected) this.selected = true }
                .heightIn(min = 48.dp)
                .padding(vertical = 12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider()
    }
}

/**
 * The list pane. [filled] is false when a detail next to it has its own actions, so that the window keeps one
 * filled button.
 */
@Composable
internal fun HomePane(
    state: UiState,
    modifier: Modifier = Modifier,
    selected: String? = null,
    filled: Boolean = true,
    onPick: () -> Unit,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
    onTestMode: (Boolean) -> Unit,
) {
    Screen(
        modifier,
        barAction = { Quiet(stringResource(R.string.settings), fill = false, onClick = onSettings) },
        bottom = {
            if (state.mode != null) {
                if (filled) Primary(stringResource(R.string.pick_file), onPick) else Quiet(stringResource(R.string.pick_file), onClick = onPick)
                if (state.mode == Mode.TEST) {
                    Quiet(stringResource(R.string.test_leave)) { onTestMode(false) }
                } else if (state.testModeAvailable) {
                    Quiet(stringResource(R.string.test_mode)) { onTestMode(true) }
                }
            }
        },
    ) {
        Title(stringResource(R.string.home_title))
        if (state.mode == null) {
            Body(stringResource(R.string.loading))
            return@Screen
        }
        if (state.liveDisabled) Body(stringResource(R.string.home_live_disabled))
        if (state.jobs.isEmpty()) Body(stringResource(R.string.home_empty))
        Jobs(R.string.home_now, state, selected, onOpen) {
            it == JobState.TRANSFERRING || it == JobState.AWAITING_RECEIPT || it == JobState.UNCERTAIN
        }
        Jobs(R.string.home_queue, state, selected, onOpen) {
            it == JobState.QUEUED || it == JobState.PAUSED || it == JobState.FAILED
        }
        Jobs(R.string.home_done, state, selected, onOpen) { it == JobState.RECEIVED || it == JobState.CANCELLED }
    }
}

@Composable
private fun Jobs(heading: Int, state: UiState, selected: String?, onOpen: (String) -> Unit, include: (JobState) -> Boolean) {
    val jobs: List<Job> = state.jobs.filter { include(it.state) }
    if (jobs.isEmpty()) return
    Section(stringResource(heading))
    for (job in jobs) {
        val moving = state.active?.takeIf { it.jobId == job.id }
        val title = if (moving?.stopping == true) R.string.state_stopping else job.title(state.network.kind)
        val detail = stringResource(title) + " · " +
            if (moving == null) bytes(job.size) else stringResource(R.string.task_of, bytes(moving.bytesUp), bytes(job.size))
        Entry(job.name, detail, job.id == selected) { onOpen(job.id) }
    }
}
