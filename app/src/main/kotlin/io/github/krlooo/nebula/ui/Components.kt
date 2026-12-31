package io.github.krlooo.nebula.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animateFloatAsState
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.policy.NetworkKind

/** Wide screens keep a readable line. */
private val CONTENT_WIDTH = 640.dp

/** The window: insets, the keyboard and, in test mode, the permanent banner. */
@Composable
internal fun Frame(test: Boolean, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            if (test) {
                Text(
                    stringResource(R.string.test_banner),
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.onSurface).padding(horizontal = 24.dp, vertical = 6.dp),
                    color = MaterialTheme.colorScheme.surface,
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center,
                )
            }
            content()
        }
    }
}

/**
 * A screen: top bar, content and the actions near the thumb. [bottom] stays above the navigation bar and the
 * keyboard; the content scrolls in the space that is left, never under it.
 */
@Composable
internal fun Screen(
    modifier: Modifier = Modifier,
    back: (() -> Unit)? = null,
    backLabel: String = "",
    barAction: (@Composable () -> Unit)? = null,
    scroll: Boolean = true,
    bottom: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        val width = Modifier.widthIn(max = CONTENT_WIDTH).fillMaxWidth()
        val position = rememberScrollState()
        Column(width.weight(1f).then(if (scroll) Modifier.verticalScroll(position) else Modifier)) {
            // The bar scrolls away with the content, which leaves room for large text. Without a bar its height
            // is kept, so that the headings of two panes line up.
            Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (back != null) {
                    IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                }
                Text(backLabel, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                barAction?.invoke()
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), content = content)
        }
        // Says that there is more above the actions.
        if (position.canScrollForward) HorizontalDivider()
        Column(width.padding(horizontal = 24.dp, vertical = 8.dp), content = bottom)
    }
}

/** The screen heading. With [live], a screen reader hears it when it changes. */
@Composable
internal fun Title(text: String, live: Boolean = false, color: Color = MaterialTheme.colorScheme.onSurface) {
    Text(
        text,
        Modifier.padding(top = 8.dp, bottom = 16.dp).semantics {
            heading()
            if (live) liveRegion = LiveRegionMode.Polite
        },
        color = color,
        style = MaterialTheme.typography.headlineLarge,
    )
}

@Composable
internal fun Section(text: String) {
    Text(text, Modifier.padding(top = 24.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
internal fun Body(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    live: Boolean = false,
) {
    Text(
        text,
        modifier.padding(vertical = 8.dp).semantics { if (live) liveRegion = LiveRegionMode.Polite },
        color = color,
        style = MaterialTheme.typography.bodyLarge,
    )
}

/** A ruled row of label and value. The value moves below the label when both do not fit. */
@Composable
internal fun Fact(label: String, value: String, strong: Boolean = false) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        FlowRow(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                label,
                Modifier.padding(end = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = if (strong) FontWeight.ExtraBold else FontWeight.SemiBold)
        }
        HorizontalDivider()
    }
}

/** Where the file comes from and where it goes. */
@Composable
internal fun Route(from: String) {
    val color = MaterialTheme.colorScheme.primary
    val description = stringResource(R.string.route_description, from)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp).clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(from, color = color, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Box(
            Modifier.weight(1f).padding(horizontal = 12.dp).height(12.dp).drawBehind {
                val end = Offset(size.width, center.y)
                val head = size.height / 2
                drawLine(color, Offset(0f, center.y), end, 2.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(end.x - head, 0f), end, 2.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(end.x - head, size.height), end, 2.dp.toPx(), StrokeCap.Round)
            },
        )
        Text(stringResource(R.string.onefichier), color = color, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

/** One measured direction. The bar is drawn only from real bytes. */
@Composable
internal fun ProgressLine(label: String, done: Long, size: Long) {
    val fraction = if (size > 0) (done.toFloat() / size).coerceIn(0f, 1f) else 0f
    val percent = (fraction * 100).toInt()
    val of = stringResource(R.string.task_of, bytes(done), bytes(size))
    val state = stringResource(R.string.task_progress_state, bytes(done), bytes(size), percent)
    // No overshoot. Compose ends it at once when the system removes animations.
    val shown by animateFloatAsState(fraction, ProgressIndicatorDefaults.ProgressAnimationSpec, label = "progress")
    Column(Modifier.padding(vertical = 8.dp).semantics(mergeDescendants = true) { stateDescription = state }) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.padding(end = 16.dp), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.task_percent, percent), style = MaterialTheme.typography.titleLarge)
        }
        LinearProgressIndicator(
            progress = { shown },
            Modifier.fillMaxWidth().padding(top = 8.dp).height(8.dp).clearAndSetSemantics {},
            trackColor = MaterialTheme.colorScheme.outlineVariant,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
        Body(of)
    }
}

/** What a send on a network that can cost money will use, before the user agrees to it. */
@Composable
internal fun CostNotice(kind: NetworkKind, total: Long) {
    val (title, body) = when (kind) {
        NetworkKind.ROAMING -> R.string.cost_roaming to R.string.cost_roaming_body
        NetworkKind.METERED_WIFI -> R.string.cost_metered to R.string.cost_metered_body
        else -> R.string.cost_cellular to R.string.cost_cellular_body
    }
    Notice(stringResource(title), stringResource(body, bytes(total)))
}

/** The amber note about cost, or about why something cannot be done. */
@Composable
internal fun Notice(title: String, body: String) {
    Surface(
        Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics(mergeDescendants = true) {},
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(body, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun SwitchRow(label: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            Switch(checked, onCheckedChange = null)
        }
        HorizontalDivider()
    }
}

/** The one filled button of a screen. */
@Composable
internal fun Primary(text: String, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 56.dp), shape = RoundedCornerShape(16.dp)) {
        Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
}

/** Every other action, above all the costly and the destructive ones. */
@Composable
internal fun Quiet(text: String, modifier: Modifier = Modifier, fill: Boolean = true, onClick: () -> Unit) {
    val width = if (fill) modifier.fillMaxWidth() else modifier
    TextButton(onClick, width.heightIn(min = 48.dp)) { Text(text, textAlign = TextAlign.Center) }
}

@Composable
internal fun Confirm(title: String, body: String, confirm: String, dismiss: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
    )
}
