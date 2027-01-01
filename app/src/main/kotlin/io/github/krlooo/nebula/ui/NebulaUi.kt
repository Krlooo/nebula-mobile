package io.github.krlooo.nebula.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.krlooo.nebula.MainViewModel
import io.github.krlooo.nebula.Mode
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.net.Provider

private const val HOME = "home"
private const val SOURCE = "source"
private const val FILES = "files"
private const val REVIEW = "review"
private const val SETTINGS = "settings"
private const val TASK = "task:"
private const val KEY = "key:"

/** From this window width the list and the selected task sit side by side. */
private val TWO_PANES = 840.dp

/** Navigation is a saved stack of route names. */
@Composable
fun NebulaUi(model: MainViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    var stack by rememberSaveable { mutableStateOf(listOf(HOME)) }
    val top = stack.last()
    val saved = rememberSaveableStateHolder()
    val activity = LocalActivity.current

    fun push(route: String) {
        stack = stack + route
    }
    fun pop() {
        if (stack.size > 1) stack = stack.dropLast(1)
    }
    fun open(jobId: String) {
        model.dismissNotice()
        stack = listOf(HOME, TASK + jobId)
    }
    fun back() {
        when (top) {
            FILES -> if (model.state.value.library?.path.isNullOrEmpty()) {
                model.closeLibrary()
                pop()
            } else {
                model.back()
            }
            REVIEW -> {
                model.discardDraft()
                pop()
            }
            else -> pop()
        }
    }
    BackHandler(stack.size > 1) { back() }

    // A screen whose content is gone, after a restored process or a removed key, is left.
    LaunchedEffect(top, state.library == null, state.draft == null) {
        // The current value: the collected one may be a frame behind the action that opened the screen.
        val now = model.state.value
        if ((top == FILES && now.library == null) || (top == REVIEW && now.draft == null)) pop()
    }

    val background = Background(state.background, state.backgroundRefused, model::setBackground, model::expectSystemScreen)
    val wifiPanel = { activity?.let(model::openWifiPanel) ?: Unit }
    val pick = {
        stack = listOf(HOME, SOURCE)
    }
    val testMode = { on: Boolean ->
        if (on) model.enterTestMode() else model.leaveTestMode()
        stack = listOf(HOME)
    }

    @Composable
    fun home(modifier: Modifier = Modifier, selected: String? = null, filled: Boolean = true) =
        HomePane(state, modifier, selected, filled, pick, ::open, { push(SETTINGS) }, testMode)

    @Composable
    fun task(id: String, modifier: Modifier = Modifier, back: (() -> Unit)?) {
        val job = state.jobs.find { it.id == id }
        if (job == null) {
            // Just confirmed: the queue has not published it yet.
            Screen(modifier, back = back) { Body(stringResource(R.string.loading)) }
            return
        }
        val actions = TaskActions(
            start = { model.start(id, it) },
            stop = model::stop,
            cancel = { model.cancel(id) },
            check = { model.checkReceipt(id, it) },
            missing = { model.confirmMissing(id) },
            remove = {
                model.remove(id)
                stack = listOf(HOME)
            },
            receipt = { model.receiptLink(id) },
            wifiPanel = wifiPanel,
            another = pick,
        )
        TaskPane(state, job, actions, state.background, modifier, back)
    }

    if (state.keyError) {
        AlertDialog(
            onDismissRequest = model::dismissKeyError,
            title = { Text(stringResource(R.string.key_error_title)) },
            text = { Text(stringResource(R.string.key_error_body)) },
            confirmButton = { TextButton(model::dismissKeyError) { Text(stringResource(R.string.ok)) } },
        )
    }

    Frame(state.mode == Mode.TEST) {
        BoxWithConstraints {
            val selected = top.takeIf { it.startsWith(TASK) }?.removePrefix(TASK)
            if (maxWidth >= TWO_PANES && (top == HOME || selected != null)) {
                Row {
                    home(Modifier.width(360.dp), selected, filled = selected == null)
                    VerticalDivider()
                    if (selected != null) {
                        task(selected, back = null)
                    } else {
                        Screen { Body(stringResource(R.string.home_select)) }
                    }
                }
                return@BoxWithConstraints
            }
            saved.SaveableStateProvider(top) {
                when {
                    top == SOURCE -> SourceScreen(
                        state.connected,
                        ::back,
                        onSource = {
                            model.openLibrary(it)
                            push(FILES)
                        },
                        onConnect = { push(KEY + it.name) },
                    )
                    top.startsWith(KEY) -> {
                        val provider = Provider.valueOf(top.removePrefix(KEY))
                        KeyScreen(provider, state.mode == Mode.TEST, ::back) {
                            model.connect(provider, it)
                            pop()
                        }
                    }
                    top == FILES -> state.library?.let { library ->
                        FilesScreen(
                            library,
                            ::back,
                            onFolder = model::openFolder,
                            onFile = {
                                model.choose(it)
                                if (model.state.value.draft != null) push(REVIEW)
                            },
                            onReload = model::reload,
                            onUseData = model::useData,
                            wifiPanel = wifiPanel,
                            onChangeKey = {
                                model.disconnect(library.provider)
                                stack = listOf(HOME, SOURCE, KEY + library.provider.name)
                            },
                        )
                    }
                    top == REVIEW -> state.draft?.let { draft ->
                        val leave = { then: () -> Unit ->
                            then()
                            // Both actions take the draft at once; a refused one leaves it and says why.
                            if (model.state.value.draft == null) open(draft.id)
                        }
                        val actions = ReviewActions(
                            confirm = { seen -> leave { model.confirm(seen) } },
                            wait = { leave(model::waitForWifi) },
                            connectFichier = { push(KEY + Provider.ONEFICHIER.name) },
                            another = ::back,
                            testMode = { testMode(true) },
                            wifiPanel = wifiPanel,
                        )
                        ReviewScreen(state, draft, ::back, actions, background)
                    }
                    top == SETTINGS -> SettingsScreen(
                        state,
                        ::back,
                        model::setRate,
                        background,
                        onConnect = { push(KEY + it.name) },
                        onRemove = model::disconnect,
                    )
                    selected != null -> task(selected, back = ::back)
                    else -> Column { home() }
                }
            }
        }
    }
}
