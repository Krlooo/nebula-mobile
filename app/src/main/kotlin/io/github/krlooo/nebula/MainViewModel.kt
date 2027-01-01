package io.github.krlooo.nebula

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.krlooo.nebula.data.Job
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.net.TransferException
import io.github.krlooo.nebula.policy.CostConsent
import io.github.krlooo.nebula.policy.Decision
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.NetworkSnapshot
import io.github.krlooo.nebula.policy.RateChoice
import io.github.krlooo.nebula.policy.TrafficEstimate
import io.github.krlooo.nebula.policy.TransferPolicy
import io.github.krlooo.nebula.provider.LibraryFile
import io.github.krlooo.nebula.provider.LibraryFolder
import io.github.krlooo.nebula.provider.LibraryPage
import io.github.krlooo.nebula.session.BackgroundRefusal
import io.github.krlooo.nebula.transfer.Progress
import io.github.krlooo.nebula.transfer.StartResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** [path] is the folder stack, empty at the root. While [loading], [page] is null. */
data class LibraryState(
    val provider: Provider,
    val path: List<LibraryFolder> = emptyList(),
    val loading: Boolean = false,
    val page: LibraryPage? = null,
    val error: Reason? = null,
    /** Set instead of a request: listing on this network costs money and waits for a tap. */
    val askData: NetworkSnapshot? = null,
)

/** A chosen file under review. [id] becomes the job id. */
data class Draft(val id: String, val provider: Provider, val file: LibraryFile) {
    val estimate: TrafficEstimate get() = TrafficEstimate.of(file.size)
}

/** The last action that was refused, or found something already running. */
data class Notice(val jobId: String, val result: StartResult)

/** Everything the screens draw. */
data class UiState(
    /** Null until the queue is open. */
    val mode: Mode? = null,
    val testModeAvailable: Boolean = false,
    val liveDisabled: Boolean = false,
    val connected: Set<Provider> = emptySet(),
    val library: LibraryState? = null,
    val draft: Draft? = null,
    /** What to show, and to pass back with any action that may spend data. */
    val network: NetworkSnapshot = NetworkSnapshot.NONE,
    /** The policy for a start without consent, on this network and device. */
    val decision: Decision = Decision.Block(io.github.krlooo.nebula.policy.BlockReason.NO_NETWORK),
    val jobs: List<Job> = emptyList(),
    val active: Progress? = null,
    val rate: RateChoice = RateChoice.DEFAULT,
    val background: Boolean = false,
    val backgroundRefused: BackgroundRefusal? = null,
    val notice: Notice? = null,
    /** The job whose receipt is being asked for, and the last one that was asked. */
    val checking: String? = null,
    val checked: String? = null,
    /** The last change of a key could not be stored. */
    val keyError: Boolean = false,
)

/**
 * Actions are called on the main thread and do their blocking work elsewhere.
 *
 * Browsing follows the network rule too. It only happens on a user's tap, on a metered network only after a tap
 * that names it, and a request ends if the network changes or the app may no longer run. Nothing browses on
 * its own.
 */
class MainViewModel(private val app: AppGraph) : ViewModel() {
    private val _state = MutableStateFlow(UiState(testModeAvailable = app.testModeAvailable))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var browsing: kotlinx.coroutines.Job? = null

    /** The metered network the user agreed to list on, for this visit to the library only. Never for a transfer. */
    private var listingOn: NetworkSnapshot? = null

    init {
        viewModelScope.launch {
            app.ready()
            app.current.filterNotNull().collectLatest { graph ->
                browsing?.cancel()
                // What belongs to the previous mode goes.
                _state.update {
                    it.copy(
                        mode = graph.mode, liveDisabled = graph.engine.liveDisabled, connected = emptySet(),
                        library = null, draft = null, notice = null, jobs = emptyList(), active = null,
                        checking = null, checked = null,
                    )
                }
                coroutineScope {
                    launch { refreshConnected(graph) }
                    launch { graph.engine.jobs.collect { jobs -> _state.update { it.copy(jobs = jobs) } } }
                    launch { graph.engine.active.collect { active -> _state.update { it.copy(active = active) } } }
                }
            }
        }
        viewModelScope.launch {
            combine(app.environment.network, app.environment.device, app.rate) { network, device, rate ->
                Triple(network, rate, TransferPolicy.evaluate(network, device, rate, "", null))
            }.collect { (network, rate, decision) ->
                _state.update { it.copy(network = network, rate = rate, decision = decision) }
            }
        }
        viewModelScope.launch {
            combine(app.session.background, app.session.refusal, ::Pair).collect { (on, refused) ->
                _state.update { it.copy(background = on, backgroundRefused = refused) }
            }
        }
    }

    /** In test mode the typed key is dropped and the generated one is used: a real key never goes in there. */
    fun connect(provider: Provider, key: String) {
        val graph = app.current.value ?: return
        val value = graph.testMode?.keys?.get(provider) ?: key.trim()
        if (value.isEmpty()) return
        viewModelScope.launch {
            val stored = withContext(Dispatchers.IO) { runCatching { graph.vault.put(provider.name, value) }.isSuccess }
            if (!stored) _state.update { it.copy(keyError = true) }
            refreshConnected(graph)
        }
    }

    fun disconnect(provider: Provider) {
        val graph = app.current.value ?: return
        if (_state.value.library?.provider == provider) closeLibrary()
        if (_state.value.draft?.provider == provider) discardDraft()
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) { graph.vault.remove(provider.name) }
            if (!removed) _state.update { it.copy(keyError = true) }
            refreshConnected(graph)
        }
    }

    fun openLibrary(provider: Provider) {
        listingOn = null
        browse(provider, emptyList())
    }

    /** Lists on the metered network the screen named. If it changed since, this asks again. */
    fun useData(seen: NetworkSnapshot) {
        listingOn = seen
        reload()
    }

    fun dismissKeyError() = _state.update { it.copy(keyError = false) }

    fun openFolder(folder: LibraryFolder) {
        val library = _state.value.library ?: return
        browse(library.provider, library.path + folder)
    }

    /** Also the way out of an error: the same folder again. */
    fun reload() {
        val library = _state.value.library ?: return
        browse(library.provider, library.path)
    }

    /** One folder up, or out of the library. */
    fun back() {
        val library = _state.value.library ?: return
        if (library.path.isEmpty()) closeLibrary() else browse(library.provider, library.path.dropLast(1))
    }

    fun closeLibrary() {
        browsing?.cancel()
        _state.update { it.copy(library = null) }
    }

    fun choose(file: LibraryFile) {
        if (!file.selectable) return
        setDraft(Draft(UUID.randomUUID().toString(), file.ref.provider, file))
    }

    fun discardDraft() = setDraft(null)

    /** Enqueues the draft and starts it. [seen] is the network the screen showed when the user tapped. */
    fun confirm(seen: NetworkSnapshot) {
        val graph = app.current.value ?: return
        val draft = _state.value.draft ?: return
        if (graph.engine.liveDisabled || !stillSeen(draft.id, seen)) return
        enqueue(graph, draft) { start(graph, it, seen) }
    }

    /** "Esperar a la Wi-Fi": queued, to start by itself on unmetered Wi-Fi. */
    fun waitForWifi() {
        val graph = app.current.value ?: return
        val draft = _state.value.draft ?: return
        if (!graph.engine.liveDisabled) enqueue(graph, draft, wait = true) {}
    }

    /** Starts or resumes a queued, paused or failed job. */
    fun start(jobId: String, seen: NetworkSnapshot) {
        val graph = app.current.value ?: return
        if (stillSeen(jobId, seen)) viewModelScope.launch { start(graph, jobId, seen) }
    }

    fun checkReceipt(jobId: String, seen: NetworkSnapshot) {
        val graph = app.current.value ?: return
        if (!stillSeen(jobId, seen)) return
        _state.update { it.copy(checking = jobId, checked = null, notice = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { graph.engine.checkReceipt(jobId, consent(jobId, seen)) }
            _state.update { it.copy(checking = null, checked = jobId.takeIf { result == StartResult.Started }) }
            notice(jobId, result)
        }
    }

    fun cancel(jobId: String) = onEngine { it.cancel(jobId) }

    /** The user ends the session; nothing restarts on its own. */
    fun stop() = onEngine { it.stop() }

    fun confirmMissing(jobId: String) = onEngine { it.confirmMissing(jobId) }

    fun remove(jobId: String) = onEngine { it.remove(jobId) }

    /** The private 1fichier link of a received job, fetched on demand so that it is in no state. */
    suspend fun receiptLink(jobId: String): String? {
        val graph = app.current.value ?: return null
        return withContext(Dispatchers.IO) { graph.engine.receiptLink(jobId) }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null, checked = null) }

    fun setRate(rate: RateChoice) = app.setRate(rate)

    /** Ask for the notification permission first; [UiState.backgroundRefused] says why it stayed off. */
    fun setBackground(on: Boolean) {
        app.session.setBackground(on)
        // Switched on during a run: the user is here, so the service can take it over.
        if (on && _state.value.active != null) app.session.userStarted()
    }

    fun expectSystemScreen() = app.session.expectSystemScreen()

    fun openWifiPanel(activity: Context) {
        expectSystemScreen()
        for (action in listOf(Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS)) {
            try {
                return activity.startActivity(Intent(action))
            } catch (_: ActivityNotFoundException) {
                // Try the next one.
            }
        }
        // Nothing covers the app, so nothing is expected.
        app.session.onResume()
    }

    fun enterTestMode() {
        viewModelScope.launch { app.enterTestMode() }
    }

    fun leaveTestMode() {
        viewModelScope.launch { app.leaveTestMode() }
    }

    private fun onEngine(action: (io.github.krlooo.nebula.transfer.TransferEngine) -> Unit) {
        val engine = app.current.value?.engine ?: return
        viewModelScope.launch(Dispatchers.IO) { action(engine) }
    }

    private fun setDraft(draft: Draft?) {
        _state.update { it.copy(draft = draft, notice = null) }
    }

    private fun enqueue(graph: Graph, draft: Draft, wait: Boolean = false, then: suspend (String) -> Unit) {
        // Taken before any suspension: a second tap finds no draft.
        setDraft(null)
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) { graph.engine.enqueue(draft.id, draft.file, wait) }
            if (id == null) {
                // Back under review, unless another file was chosen meanwhile.
                _state.update { if (it.draft == null) it.copy(draft = draft) else it }
                notice(draft.id, StartResult.NotStartable)
            } else {
                then(id)
            }
        }
    }

    /** Consent is for the network on the screen; if it changed since, the tap means nothing. */
    private fun stillSeen(jobId: String, seen: NetworkSnapshot): Boolean =
        (app.environment.network.value == seen).also {
            if (!it) notice(jobId, StartResult.Blocked(Reason.NETWORK_CHANGED))
        }

    private fun consent(jobId: String, seen: NetworkSnapshot) = CostConsent(jobId, seen.networkId, seen.kind)

    private suspend fun start(graph: Graph, jobId: String, seen: NetworkSnapshot) {
        val result = withContext(Dispatchers.IO) { graph.engine.start(jobId, consent(jobId, seen)) }
        if (result == StartResult.Started) app.session.userStarted()
        notice(jobId, result)
    }

    private fun notice(jobId: String, result: StartResult) =
        _state.update { it.copy(notice = Notice(jobId, result).takeIf { result != StartResult.Started }) }

    private suspend fun refreshConnected(graph: Graph) {
        val connected = withContext(Dispatchers.IO) { Provider.entries.filter { graph.vault.get(it.name) != null }.toSet() }
        _state.update { if (it.mode == graph.mode) it.copy(connected = connected) else it }
    }

    private fun browse(provider: Provider, path: List<LibraryFolder>) {
        val graph = app.current.value ?: return
        browsing?.cancel()
        fun show(library: LibraryState) = _state.update { it.copy(library = library) }
        val at = LibraryState(provider, path)
        val network = graph.environment.network.value
        val binding = when (network.kind) {
            NetworkKind.NONE, NetworkKind.UNKNOWN -> null
            else -> graph.environment.binding(network.networkId)
        }
        if (binding == null) {
            val reason = if (network.kind == NetworkKind.UNKNOWN) Reason.UNKNOWN_NETWORK else Reason.NO_NETWORK
            return show(at.copy(error = reason))
        }
        if (network.kind != NetworkKind.UNMETERED_WIFI && network != listingOn) return show(at.copy(askData = network))
        show(at.copy(loading = true))
        val request = flow {
            val result = try {
                withContext(Dispatchers.IO) {
                    val key = graph.vault.get(provider.name)
                    if (key == null) {
                        at.copy(error = Reason.CREDENTIAL_REJECTED)
                    } else {
                        at.copy(page = graph.library(provider, binding, key).browse(path.lastOrNull()?.ref))
                    }
                }
            } catch (e: TransferException) {
                at.copy(error = Reason.valueOf(e.failure.name))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                at.copy(error = Reason.INTERNAL)
            }
            emit(result)
        }
        val stopped = combine(graph.environment.network, app.session.canRun) { now, canRun ->
            when {
                !canRun -> Reason.FOREGROUND_LEFT
                now.kind == NetworkKind.NONE -> Reason.NO_NETWORK
                now != network -> Reason.NETWORK_CHANGED
                else -> null
            }
        }.filterNotNull().map { at.copy(error = it) }
        // Whichever comes first; the other is cancelled, and with it the HTTP call.
        browsing = viewModelScope.launch { show(merge(request, stopped).first()) }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val application = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as NebulaApp
                MainViewModel(application.graph)
            }
        }
    }
}
