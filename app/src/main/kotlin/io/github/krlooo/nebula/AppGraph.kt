package io.github.krlooo.nebula

import android.content.Context
import androidx.core.content.edit
import io.github.krlooo.nebula.data.JobStore
import io.github.krlooo.nebula.data.Vault
import io.github.krlooo.nebula.data.androidKeystoreKey
import io.github.krlooo.nebula.net.EndpointPolicy
import io.github.krlooo.nebula.net.HttpClientFactory
import io.github.krlooo.nebula.net.NetworkBinding
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.net.TlsTrust
import io.github.krlooo.nebula.policy.RateChoice
import io.github.krlooo.nebula.provider.AllDebridClient
import io.github.krlooo.nebula.provider.LibrarySource
import io.github.krlooo.nebula.provider.TorBoxClient
import io.github.krlooo.nebula.session.AndroidEnvironment
import io.github.krlooo.nebula.session.Session
import io.github.krlooo.nebula.transfer.Environment
import io.github.krlooo.nebula.transfer.TransferEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import javax.crypto.SecretKey

/** Everything the test mode replaces. Only debug builds have an implementation. */
interface TestMode : Closeable {
    val policy: EndpointPolicy
    val trust: TlsTrust
    val binding: NetworkBinding
    val keys: Map<Provider, String>
}

enum class Mode { LIVE, TEST }

/** One mode's queue, keys and engine. */
class Graph internal constructor(
    val mode: Mode,
    context: Context,
    val environment: Environment,
    private val policy: EndpointPolicy,
    rate: StateFlow<RateChoice>,
    private val canRun: StateFlow<Boolean>,
    vaultKey: () -> SecretKey,
    val testMode: TestMode?,
    dispatcher: CoroutineDispatcher,
) {
    /** Closed while this is not the current mode, so its engine can start nothing. */
    private val gate = MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var follow: kotlinx.coroutines.Job? = null

    val vault = Vault(context.getSharedPreferences(if (testMode == null) "vault" else "test-vault", 0), key = vaultKey)
    val engine: TransferEngine

    init {
        // A keystore failure leaves the test accounts unconnected rather than ending the app.
        testMode?.keys?.forEach { (provider, key) -> runCatching { vault.put(provider.name, key) } }
        val store = JobStore(context, if (testMode == null) "jobs.db" else "test-jobs.db")
        engine = TransferEngine(store, vault, environment, policy, rate, gate, scope, testMode?.trust)
    }

    fun library(provider: Provider, binding: NetworkBinding, key: String): LibrarySource {
        val factory = HttpClientFactory(binding, policy, testMode?.trust)
        return when (provider) {
            Provider.ALLDEBRID -> AllDebridClient(factory, key)
            Provider.TORBOX -> TorBoxClient(factory, key)
            Provider.ONEFICHIER -> error("1fichier is only a destination")
        }
    }

    internal fun open() {
        // Unconfined: the gate closes in the same call that takes canRun away.
        follow = scope.launch(Dispatchers.Unconfined) { canRun.collect { gate.value = it } }
    }

    /** Stops the active run and returns once it has ended. */
    internal suspend fun close() {
        if (engine.active.value != null) withContext(Dispatchers.IO) { engine.stop() }
        follow?.cancel()
        gate.value = false
        engine.active.first { it == null }
    }

    internal suspend fun dispose() {
        scope.cancel()
        withContext(Dispatchers.IO) { testMode?.close() }
    }
}

/** The hand-written graph. Cheap to build; a mode's [Graph] is built on first use, off the main thread. */
class AppGraph(
    private val context: Context,
    /** Where the engines work; a test can hold it back. */
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val vaultKey: () -> SecretKey = { androidKeystoreKey() },
) {
    private val settings = context.getSharedPreferences("settings", 0)
    val environment = AndroidEnvironment(context)
    val session = Session(context, environment, settings)

    private val _rate = MutableStateFlow(
        RateChoice.entries.find { it.name == settings.getString("rate", null) } ?: RateChoice.DEFAULT,
    )
    val rate: StateFlow<RateChoice> = _rate.asStateFlow()

    private val _current = MutableStateFlow<Graph?>(null)
    val current: StateFlow<Graph?> = _current.asStateFlow()
    val testModeAvailable = testModeFactory != null

    // One switch at a time. Built once: a process has one live engine.
    private val switching = Mutex()
    private var live: Graph? = null

    fun setRate(rate: RateChoice) {
        settings.edit { putString("rate", rate.name) }
        _rate.value = rate
    }

    /** The current mode, live until told otherwise. Call these three from the main thread. */
    suspend fun ready(): Graph = switching.withLock { _current.value ?: show(live()) }

    suspend fun enterTestMode(): Unit = switching.withLock {
        val factory = testModeFactory ?: return
        if (_current.value?.mode == Mode.TEST) return
        // Once the gate of one mode closes, the next one has to open.
        withContext(NonCancellable) {
            _current.value?.close()
            show(
                withContext(Dispatchers.IO) {
                    val test = factory()
                    val loopback = object : Environment by environment {
                        override fun binding(networkId: Long) = test.binding.takeIf { environment.network.value.networkId == networkId }
                    }
                    Graph(Mode.TEST, context, loopback, test.policy, rate, session.canRun, vaultKey, test, dispatcher)
                },
            )
        }
    }

    suspend fun leaveTestMode(): Unit = switching.withLock {
        val test = _current.value?.takeIf { it.mode == Mode.TEST } ?: return
        withContext(NonCancellable) {
            test.close()
            show(live())
            test.dispose()
        }
    }

    // Kept inside the non-cancellable block: a cancelled caller must not leave a second engine to be built.
    private suspend fun live(): Graph = live ?: withContext(NonCancellable + Dispatchers.IO) {
        Graph(Mode.LIVE, context, environment, EndpointPolicy(), rate, session.canRun, vaultKey, null, dispatcher).also { live = it }
    }

    private fun show(graph: Graph): Graph {
        graph.open()
        _current.value = graph
        return graph
    }
}
