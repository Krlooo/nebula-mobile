package io.github.krlooo.nebula.transfer

import io.github.krlooo.nebula.BuildConfig
import io.github.krlooo.nebula.data.Job
import io.github.krlooo.nebula.data.JobState
import io.github.krlooo.nebula.data.JobStore
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.data.Vault
import io.github.krlooo.nebula.net.EndpointPolicy
import io.github.krlooo.nebula.net.HttpClientFactory
import io.github.krlooo.nebula.net.NetworkBinding
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.net.TlsTrust
import io.github.krlooo.nebula.net.TransferException
import io.github.krlooo.nebula.policy.CostConsent
import io.github.krlooo.nebula.policy.Decision
import io.github.krlooo.nebula.policy.DeviceSnapshot
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.NetworkSnapshot
import io.github.krlooo.nebula.policy.RateChoice
import io.github.krlooo.nebula.policy.TrafficEstimate
import io.github.krlooo.nebula.policy.TransferPolicy
import io.github.krlooo.nebula.provider.AllDebridClient
import io.github.krlooo.nebula.provider.LibraryFile
import io.github.krlooo.nebula.provider.OneFichierClient
import io.github.krlooo.nebula.provider.Receipt
import io.github.krlooo.nebula.provider.SourceRef
import io.github.krlooo.nebula.provider.TorBoxClient
import io.github.krlooo.nebula.provider.UploadTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.IdentityHashMap

/**
 * What the device reports. A StateFlow drops intermediate values, so [NetworkSnapshot.networkId] is what tells
 * a loss apart from nothing: an implementation must give a new id, never used before, every time the default
 * network is lost or replaced or its kind changes. [binding] answers only for the current id.
 */
interface Environment {
    val network: StateFlow<NetworkSnapshot>
    val device: StateFlow<DeviceSnapshot>
    fun binding(networkId: Long): NetworkBinding?
}

/** [rateLimit] is in bytes per second; null is no limit. */
data class Progress(val jobId: String, val bytesDown: Long, val bytesUp: Long, val size: Long, val rateLimit: Long?, val stopping: Boolean = false)

/** The answer to [TransferEngine.start] and [TransferEngine.checkReceipt]. */
sealed interface StartResult {
    data object Started : StartResult
    data object AlreadyActive : StartResult
    data class NeedsConsent(val kind: NetworkKind) : StartResult
    data class Blocked(val reason: Reason) : StartResult
    data object LiveDisabled : StartResult
    data object NotStartable : StartResult
}

private const val PROGRESS_NANOS = 250_000_000L

/**
 * The one entry point to the queue. Build one per process: building it recovers what a dead process left
 * half done, before anything can start. The app being visible, or an opted-in session running, is [canRun].
 *
 * Only the coroutine of a run writes how it ended; cancel, stop and policy changes just record why.
 */
class TransferEngine(
    private val store: JobStore,
    private val vault: Vault,
    private val environment: Environment,
    private val policy: EndpointPolicy,
    private val userRate: StateFlow<RateChoice>,
    private val canRun: StateFlow<Boolean>,
    private val scope: CoroutineScope,
    private val trust: TlsTrust? = null,
) {
    private class Run(val jobId: String, val size: Long, val network: NetworkSnapshot, val consent: CostConsent?, rate: Long?) {
        /** The first reason to stop wins. */
        val stop = CompletableDeferred<Reason>()
        val limiter = RateLimiter(rate)

        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        fun stopped(): Reason? = if (stop.isCompleted) stop.getCompleted() else null

        @Volatile var down = 0L
        @Volatile var up = 0L
        @Volatile var published = System.nanoTime()
    }

    private class Permit(val network: NetworkSnapshot, val rate: Long?, val binding: NetworkBinding, val consent: CostConsent?)

    /** Guards every state change and the fields below. */
    private val lock = Any()
    private var current: Run? = null
    private val checking = mutableMapOf<String, Run>()

    // By identity: a second tap makes a new, equal consent; the same object was already used.
    private val spent: MutableSet<CostConsent> = Collections.newSetFromMap(IdentityHashMap())
    private var lastClear: Long? = null
    private var queueDue = false

    /** A stop that is recorded but not yet in the database. Everything that could start a job writes it first. */
    private var holdDue = false

    private val _jobs = MutableStateFlow(emptyList<Job>())
    val jobs: StateFlow<List<Job>> = _jobs.asStateFlow()
    private val _active = MutableStateFlow<Progress?>(null)
    val active: StateFlow<Progress?> = _active.asStateFlow()

    /** True when this build refuses to reach the real providers. */
    val liveDisabled: Boolean = policy.isLive && !BuildConfig.LIVE_TRANSFERS_ENABLED

    init {
        store.recover()
        publish()
        lastClear = clearWifi()
        // Unconfined: seen on the reporting thread, so nothing is conflated away before it is looked at.
        scope.launch(Dispatchers.Unconfined) { environment.network.collect { onConditions() } }
        scope.launch(Dispatchers.Unconfined) { canRun.collect { onConditions() } }
        scope.launch(Dispatchers.Unconfined) { environment.device.collect { onConditions() } }
    }

    /**
     * Idempotent on [draftId], which is also the job id. Null if it cannot be sent: live transfers disabled,
     * not selectable, or a size that is unknown or too large. [wait] asks the queue to start it now if it may.
     * A queued job can also start on its own later, with or without it: see [finish] and [onConditions].
     */
    fun enqueue(draftId: String, file: LibraryFile, wait: Boolean = false): String? = synchronized(lock) {
        val size = file.size
        if (liveDisabled || !file.selectable || size == null || TrafficEstimate.of(size) !is TrafficEstimate.Known) return null
        writeHold()
        if (store.insert(draftId, file.ref, file.name, size)) {
            store.hold(false)
            publish()
        }
        if (wait) {
            queueDue = true
            startNext()
        }
        draftId
    }

    /** A tap. [consent] is good for this start only. */
    fun start(jobId: String, consent: CostConsent? = null): StartResult = synchronized(lock) {
        writeHold()
        begin(jobId, consent).also {
            if (it == StartResult.Started) {
                store.hold(false)
                publish()
            }
        }
    }

    /** Ends CANCELLED, or UNCERTAIN once the last chunk may have left. Also ends a receipt check of the job. */
    fun cancel(jobId: String): Unit = synchronized(lock) {
        checking[jobId]?.let { halt(it, Reason.USER_CANCEL) }
        val run = current?.takeIf { it.jobId == jobId }
        if (run != null) {
            halt(run, Reason.USER_CANCEL)
        } else if (store.cancelIdle(jobId)) {
            publish()
        }
    }

    /** The user ends the session: nothing else starts on its own until the next confirmation. */
    fun stop(): Unit = synchronized(lock) {
        // Recorded first: the database can be slow, and the run must not go on meanwhile.
        recordStop()
        writeHold()
    }

    /** [stop] for the main thread: recorded when this returns, written to the database on [scope] by the job's end. */
    fun stopSoon(): kotlinx.coroutines.Job {
        synchronized(lock) { recordStop() }
        // A write that fails stays due: whatever could start a job tries it again.
        return scope.launch(start = CoroutineStart.ATOMIC) { runCatching { synchronized(lock) { writeHold() } } }
    }

    /** The system takes the time to run away: pauses what is in flight, even with the app visible. */
    fun pause(): Unit = synchronized(lock) { haltAll(Reason.FOREGROUND_LEFT) }

    private fun haltAll(reason: Reason) {
        current?.let { halt(it, reason) }
        checking.values.forEach { halt(it, reason) }
    }

    private fun recordStop() {
        haltAll(Reason.USER_STOP)
        holdDue = true
    }

    private fun writeHold() {
        if (!holdDue) return
        store.hold(true)
        holdDue = false
        publish()
    }

    /**
     * Asks 1fichier once what it received. Uploads nothing. [StartResult.Started] means it was asked;
     * the policy stops the question as it stops a transfer.
     */
    suspend fun checkReceipt(jobId: String, consent: CostConsent? = null): StartResult {
        val run: Run
        val target: UploadTarget
        val client: OneFichierClient
        synchronized(lock) {
            if (liveDisabled) return StartResult.LiveDisabled
            val job = store.find(jobId)?.takeIf { it.state == JobState.UNCERTAIN } ?: return StartResult.NotStartable
            if (jobId in checking) return StartResult.AlreadyActive
            if (!canRun.value) return StartResult.Blocked(Reason.FOREGROUND_LEFT)
            val permit = permit(jobId, consent) { return it }
            val key = vault.get(Provider.ONEFICHIER.name) ?: return StartResult.Blocked(Reason.CREDENTIAL_REJECTED)
            // Without the upload id there is only manual reconciliation.
            val stored = store.target(jobId)?.let { vault.open("target:$jobId", it) } ?: return StartResult.NotStartable
            target = UploadTarget(stored.substringBefore('\n'), stored.substringAfter('\n'))
            client = OneFichierClient(factory(permit.binding), key)
            run = Run(jobId, job.size, permit.network, permit.consent, permit.rate)
            permit.consent?.let(spent::add)
            checking[jobId] = run
        }
        var receipt: Receipt? = null
        var failure: Reason? = null
        try {
            guarded(run) { receipt = client.receipt(target, run.size) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TransferException) {
            failure = reasonOf(e)
        } catch (_: Exception) {
            failure = Reason.INTERNAL
        } finally {
            synchronized(lock) {
                checking -= jobId
                val answer = receipt
                if (answer != null) {
                    received(jobId, JobState.UNCERTAIN, answer)
                } else {
                    (run.stopped() ?: failure)?.let { store.move(jobId, JobState.UNCERTAIN, JobState.UNCERTAIN, it) }
                }
                publish()
            }
        }
        return run.stopped()?.takeIf { receipt == null }?.let(StartResult::Blocked) ?: StartResult.Started
    }

    /** Only after the user states that the file is not on 1fichier. The job needs a new start. */
    fun confirmMissing(jobId: String): Boolean = synchronized(lock) {
        // A receipt still being asked for belongs to the upload this would forget.
        (jobId !in checking && store.requeue(jobId)).also { publish() }
    }

    fun remove(jobId: String): Boolean = synchronized(lock) { store.delete(jobId).also { publish() } }

    /** The private 1fichier link of a RECEIVED job. */
    fun receiptLink(jobId: String): String? = store.receipt(jobId)?.let { vault.open("receipt:$jobId", it) }

    private fun publish() {
        _jobs.value = store.all()
    }

    private fun factory(binding: NetworkBinding) = HttpClientFactory(binding, policy, trust)

    private fun reasonOf(e: TransferException) = Reason.valueOf(e.failure.name)

    /** The network policy for one operation on [jobId]. */
    private inline fun permit(jobId: String, consent: CostConsent?, refuse: (StartResult) -> Nothing): Permit {
        val network = environment.network.value
        val usable = consent?.takeIf { it !in spent }
        val rate = when (val decision = TransferPolicy.evaluate(network, environment.device.value, userRate.value, jobId, usable)) {
            is Decision.Allow -> decision.rateBytesPerSecond
            is Decision.NeedsConsent -> refuse(StartResult.NeedsConsent(decision.kind))
            is Decision.Block -> refuse(StartResult.Blocked(Reason.valueOf(decision.reason.name)))
        }
        val binding = environment.binding(network.networkId) ?: refuse(StartResult.Blocked(Reason.NO_NETWORK))
        return Permit(network, rate, binding, usable)
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun begin(jobId: String, consent: CostConsent?): StartResult {
        if (liveDisabled) return StartResult.LiveDisabled
        val job = store.find(jobId) ?: return StartResult.NotStartable
        if (current != null || job.state == JobState.TRANSFERRING || job.state == JobState.AWAITING_RECEIPT) {
            return StartResult.AlreadyActive
        }
        if (job.state !in STARTABLE) return StartResult.NotStartable
        if (!canRun.value) return StartResult.Blocked(Reason.FOREGROUND_LEFT)
        val permit = permit(jobId, consent) { return it }
        val ref = store.source(jobId) ?: return StartResult.NotStartable
        val sourceKey = vault.get(ref.provider.name)
        val fichierKey = vault.get(Provider.ONEFICHIER.name)
        if (sourceKey == null || fichierKey == null) return StartResult.Blocked(Reason.CREDENTIAL_REJECTED)
        if (!store.claim(jobId)) return StartResult.AlreadyActive
        permit.consent?.let(spent::add)

        val run = Run(jobId, job.size, permit.network, permit.consent, permit.rate)
        current = run
        _active.value = Progress(jobId, 0, 0, job.size, permit.rate)
        publish()
        // ATOMIC: even if the scope dies first, the end of the run is written.
        scope.launch(start = CoroutineStart.ATOMIC) { execute(run, ref, job.name, sourceKey, fichierKey, permit.binding) }
        return StartResult.Started
    }

    private suspend fun execute(run: Run, ref: SourceRef, name: String, sourceKey: String, fichierKey: String, binding: NetworkBinding) {
        var result: RelayResult? = null
        var crash: Reason? = null
        try {
            guarded(run) {
                val factory = factory(binding)
                val source = when (ref) {
                    is SourceRef.AllDebrid -> AllDebridClient(factory, sourceKey)
                    is SourceRef.TorBox -> TorBoxClient(factory, sourceKey)
                }
                val relay = Relay(factory, OneFichierClient(factory, fichierKey))
                result = relay.run(source, ref, name, run.size, run.limiter, listener(run))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Nothing of the exception is kept: it may name a URL or a file.
            crash = Reason.INTERNAL
        } finally {
            finish(run, result, crash)
        }
    }

    /** Does [work] under the watch of every way a run can be stopped, and returns once it has ended. */
    private suspend fun guarded(run: Run, work: suspend () -> Unit): Unit = coroutineScope {
        val job = launch(start = CoroutineStart.LAZY) { work() }
        fun watch(block: suspend () -> Unit) = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { block() }
        val watchers = listOf(
            watch {
                run.stop.await()
                job.cancel()
            },
            watch { environment.network.collect { enforce(run) } },
            watch { environment.device.collect { enforce(run) } },
            watch { userRate.collect { enforce(run) } },
            watch { canRun.collect { enforce(run) } },
        )
        // Once more before any request.
        enforce(run)
        if (run.stop.isCompleted) job.cancel() else job.start()
        job.join()
        watchers.forEach { it.cancel() }
    }

    /** Records why [run] must end, and shows at once that it is ending. */
    private fun halt(run: Run, reason: Reason) {
        if (run.stop.complete(reason)) _active.update { it?.takeIf { p -> p.jobId == run.jobId }?.copy(stopping = true) ?: it }
    }

    /** Applies the policy to a run: a new rate, or the reason to stop it. */
    private fun enforce(run: Run) {
        val network = environment.network.takeIf { canRun.value }?.value
        val cause = when {
            network == null -> Reason.FOREGROUND_LEFT
            network.kind == NetworkKind.NONE -> Reason.NO_NETWORK
            network != run.network -> Reason.NETWORK_CHANGED
            else -> when (
                val decision = TransferPolicy.evaluate(network, environment.device.value, userRate.value, run.jobId, run.consent)
            ) {
                is Decision.Allow -> {
                    run.limiter.bytesPerSecond = decision.rateBytesPerSecond
                    _active.update { it?.takeIf { p -> p.jobId == run.jobId }?.copy(rateLimit = decision.rateBytesPerSecond) ?: it }
                    null
                }
                is Decision.Block -> Reason.valueOf(decision.reason.name)
                is Decision.NeedsConsent -> Reason.NETWORK_CHANGED
            }
        }
        if (cause != null) synchronized(lock) { halt(run, cause) }
    }

    private fun listener(run: Run) = object : RelayListener {
        override suspend fun onTarget(target: UploadTarget) = synchronized(lock) {
            val sealed = vault.seal("target:${run.jobId}", "${target.host}\n${target.id}")
            check(store.move(run.jobId, JobState.TRANSFERRING, JobState.TRANSFERRING, target = sealed))
        }

        // Under the lock, so a cancel is either seen here or finds AWAITING_RECEIPT.
        override fun onLastChunk() = synchronized(lock) {
            enforce(run)
            check(!run.stop.isCompleted)
            check(store.move(run.jobId, JobState.TRANSFERRING, JobState.AWAITING_RECEIPT, down = run.down, up = run.up))
            publish()
        }

        override fun onProgress(down: Long, up: Long) {
            run.down = down
            run.up = up
            val now = System.nanoTime()
            if (now - run.published < PROGRESS_NANOS) return
            run.published = now
            // Only the bytes: a stop or a new limit recorded meanwhile stays.
            _active.update { it?.takeIf { p -> p.jobId == run.jobId }?.copy(bytesDown = down, bytesUp = up) ?: it }
        }
    }

    private fun received(jobId: String, from: JobState, receipt: Receipt) {
        // A keystore failure costs the link, not the fact that 1fichier has the file.
        val sealed = runCatching { vault.seal("receipt:$jobId", receipt.link) }.getOrNull()
        store.move(jobId, from, JobState.RECEIVED, down = receipt.size, up = receipt.size, receipt = sealed)
    }

    /** The only place a run's end is written, from what is persisted. */
    private fun finish(run: Run, result: RelayResult?, crash: Reason?): Unit = synchronized(lock) {
        val cause = run.stopped()
        val id = run.jobId
        // Only a receipt or a failure of the job's own source lets the next one start by itself.
        var next = false
        try {
            when (store.find(id)?.state) {
                JobState.TRANSFERRING -> {
                    val failure = (result as? RelayResult.Failed)?.let { Reason.valueOf(it.failure.name) }
                    // No cause, result or crash: the scope itself was cancelled.
                    val reason = cause ?: failure ?: crash ?: Reason.PROCESS_DEATH
                    val state = when {
                        reason == Reason.USER_CANCEL -> JobState.CANCELLED
                        cause != null || reason == Reason.NETWORK || reason == Reason.PROCESS_DEATH -> JobState.PAUSED
                        else -> JobState.FAILED
                    }
                    store.move(id, JobState.TRANSFERRING, state, reason, down = run.down, up = run.up)
                    next = state == JobState.FAILED && reason in OWN_SOURCE
                }
                JobState.AWAITING_RECEIPT -> if (result is RelayResult.Received) {
                    received(id, JobState.AWAITING_RECEIPT, result.receipt)
                    next = true
                } else {
                    val failure = (result as? RelayResult.Uncertain)?.let { Reason.valueOf(it.failure.name) }
                    val reason = cause ?: failure ?: crash ?: Reason.PROCESS_DEATH
                    store.move(id, JobState.AWAITING_RECEIPT, JobState.UNCERTAIN, reason, down = run.down, up = run.up)
                }
                else -> Unit
            }
        } finally {
            // Any other end also drops what was due before it, unless a condition ended the run: it may be fine again by now.
            queueDue = next || (queueDue && cause in CONDITIONS)
            current = null
            _active.value = null
            publish()
        }
        startNext()
    }

    /** The id of the network on which a job may start on its own, or null while none may. */
    private fun clearWifi(): Long? {
        val network = environment.network.value
        if (!canRun.value || network.kind != NetworkKind.UNMETERED_WIFI) return null
        val decision = TransferPolicy.evaluate(network, environment.device.value, userRate.value, "", null)
        return network.networkId.takeIf { decision is Decision.Allow }
    }

    /**
     * Unmetered Wi-Fi arriving, the app becoming visible on it, or battery and heat recovering lets the queue
     * go on. Callers report on the main thread, so the database and keystore work of a start moves to [scope].
     */
    private fun onConditions() = synchronized(lock) {
        val clear = clearWifi()
        if (clear != lastClear) {
            lastClear = clear
            if (clear != null) {
                queueDue = true
                scope.launch { synchronized(lock) { startNext() } }
            }
        }
    }

    /** Starts the oldest waiting job that needs no consent, once the queue is due and idle. */
    private fun startNext() {
        writeHold()
        if (!queueDue || current != null) return
        queueDue = false
        for (id in store.waiting()) if (begin(id, null) == StartResult.Started) break
    }

    private companion object {
        val STARTABLE = setOf(JobState.QUEUED, JobState.PAUSED, JobState.FAILED)
        val CONDITIONS = setOf(Reason.NETWORK_CHANGED, Reason.NO_NETWORK, Reason.BATTERY_LOW, Reason.THERMAL)
        val OWN_SOURCE = setOf(
            Reason.UNSUPPORTED_SOURCE, Reason.SOURCE_FAILED, Reason.SOURCE_TIMEOUT,
            Reason.SIZE_CHANGED, Reason.TRUNCATED, Reason.OVERRUN,
        )
    }
}
