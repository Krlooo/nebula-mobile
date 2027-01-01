package io.github.krlooo.nebula.transfer

import io.github.krlooo.nebula.data.Job
import io.github.krlooo.nebula.data.JobState
import io.github.krlooo.nebula.data.JobStore
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.data.Vault
import io.github.krlooo.nebula.fixtures.Fault
import io.github.krlooo.nebula.fixtures.FixtureProviders
import io.github.krlooo.nebula.net.EndpointPolicy
import io.github.krlooo.nebula.net.Failure
import io.github.krlooo.nebula.net.NetworkBinding
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.policy.BlockReason
import io.github.krlooo.nebula.policy.CostConsent
import io.github.krlooo.nebula.policy.DeviceSnapshot
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.NetworkSnapshot
import io.github.krlooo.nebula.policy.RateChoice
import io.github.krlooo.nebula.provider.LibraryFile
import io.github.krlooo.nebula.provider.SourceRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.net.SocketFactory
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

private const val SIZE = 2 * 1024 * 1024 + 7

/** How long a test waits for what must happen. Below OkHttp's 60 s, so a timeout never passes for a closed stream. */
private const val DEADLINE_MILLIS = 45_000L

/** A held request outlives every deadline: a run that ends meanwhile was really stopped. */
private const val GATE_MILLIS = 120_000L

@RunWith(RobolectricTestRunner::class)
class TransferEngineTest {
    private val app = RuntimeEnvironment.getApplication()
    private val fixture = FixtureProviders(SIZE)
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val recording = object : SocketFactory() {
        override fun createSocket() = Socket().also { sockets += it }
        override fun createSocket(host: String?, port: Int) = throw UnsupportedOperationException()
        override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int) =
            throw UnsupportedOperationException()
        override fun createSocket(host: InetAddress?, port: Int) = throw UnsupportedOperationException()
        override fun createSocket(a: InetAddress?, port: Int, l: InetAddress?, p: Int) = throw UnsupportedOperationException()
    }

    private var ids = 1L
    private val network = MutableStateFlow(wifi())
    private val device = MutableStateFlow(DeviceSnapshot(80, false, false, 0))
    private val rate = MutableStateFlow(RateChoice.UNLIMITED)
    private val canRun = MutableStateFlow(true)
    private var onPolicyRead: () -> Unit = {}
    private var dns: okhttp3.Dns? = null
    private val bindings = AtomicInteger()
    private val environment = object : Environment {
        override val network: StateFlow<NetworkSnapshot> get() = this@TransferEngineTest.network.also { onPolicyRead() }
        override val device: StateFlow<DeviceSnapshot> get() = this@TransferEngineTest.device
        override fun binding(networkId: Long): NetworkBinding? {
            bindings.incrementAndGet()
            return NetworkBinding(recording, dns ?: fixture.binding.dns).takeIf { networkId == this@TransferEngineTest.network.value.networkId }
        }
    }

    private val secretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val vault = Vault(app.getSharedPreferences("test-vault", 0)) { secretKey }
    private val store = JobStore(app, "test-jobs.db")
    private val scopes = mutableListOf<CoroutineScope>()
    private val gates = mutableListOf<Gate>()
    private val engine by lazy { newEngine() }

    init {
        vault.put(Provider.ALLDEBRID.name, FixtureProviders.ALLDEBRID_KEY)
        vault.put(Provider.TORBOX.name, FixtureProviders.TORBOX_TOKEN)
        vault.put(Provider.ONEFICHIER.name, FixtureProviders.FICHIER_KEY)
    }

    @After
    fun tearDown() {
        gates.forEach { it.release.countDown() }
        scopes.forEach { it.cancel() }
        assertEquals(emptyList<String>(), fixture.violations.toList())
        fixture.close()
    }

    private fun wifi() = NetworkSnapshot(NetworkKind.UNMETERED_WIFI, ids++)

    private fun net(kind: NetworkKind) = NetworkSnapshot(kind, ids++)

    private fun newEngine(
        policy: EndpointPolicy = fixture.policy,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): TransferEngine {
        val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val trust = fixture.trust.takeUnless { policy.isLive }
        return TransferEngine(store, vault, environment, policy, rate, canRun, scope, trust)
    }

    private fun file(size: Long? = SIZE.toLong()) =
        LibraryFile(SourceRef.AllDebrid(FixtureProviders.SAVED_LINK), "Prueba privada.mkv", size)

    private fun add(id: String = "a", on: TransferEngine = engine) = assertEquals(id, on.enqueue(id, file()))

    private fun job(id: String = "a", on: TransferEngine = engine): Job = on.jobs.value.single { it.id == id }

    private fun await(state: JobState, id: String = "a", on: TransferEngine = engine): Job = runBlocking {
        try {
            withTimeout(DEADLINE_MILLIS) { on.jobs.first { list -> list.any { it.id == id && it.state == state } } }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("$id never reached $state: ${on.jobs.value}")
        }
        job(id, on)
    }

    private fun assertState(state: JobState, reason: Reason?, id: String = "a", on: TransferEngine = engine) {
        val job = await(state, id, on)
        assertEquals(reason, job.reason)
    }

    /** Starts slowly enough to act while file bytes are moving. */
    private fun uploading(id: String = "a", consent: CostConsent? = null, on: TransferEngine = engine) {
        rate.value = RateChoice.MIB_1
        assertEquals(StartResult.Started, on.start(id, consent))
        runBlocking { withTimeout(DEADLINE_MILLIS) { on.active.first { it != null && it.jobId == id && it.bytesUp > 0 } } }
    }

    private class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun reached() = assertTrue(entered.await(DEADLINE_MILLIS, TimeUnit.MILLISECONDS))
    }

    /** Holds the first request for [path] until released. */
    private fun hold(path: String): Gate {
        val gate = Gate().also { gates += it }
        fixture.respond = {
            if (it.url.encodedPath == path && gate.entered.count > 0) {
                gate.entered.countDown()
                gate.release.await(GATE_MILLIS, TimeUnit.MILLISECONDS)
            }
            null
        }
        return gate
    }

    private fun requests(path: String) = fixture.requests.count { it.url.encodedPath == path }

    private fun assertStreamsClosed() {
        // Library API, download, 1fichier API, upload.
        assertEquals(4, sockets.size)
        assertTrue(sockets.all { it.isClosed })
        assertTrue(fixture.completedUploads.isEmpty())
    }

    @Test
    fun aDraftMakesOneJob() {
        add()
        add()
        assertEquals(listOf(JobState.QUEUED), engine.jobs.value.map { it.state })
        assertNull(engine.enqueue("unknown", file(null)))
        assertNull(engine.enqueue("large", file(300_000_000_001)))
        assertNull(engine.enqueue("infected", LibraryFile(SourceRef.AllDebrid("x"), "x", 1, selectable = false)))
        assertEquals(1, engine.jobs.value.size)
    }

    @Test
    fun relaysAndKeepsTheReceipt() {
        add()
        var updates = 0
        CoroutineScope(Dispatchers.Unconfined).also { scopes += it }.launch { engine.active.collect { updates++ } }
        val started = System.nanoTime()
        assertEquals(StartResult.Started, engine.start("a"))
        val done = await(JobState.RECEIVED)
        val quarters = (System.nanoTime() - started) / 250_000_000
        assertEquals(SIZE.toLong(), done.bytesDown)
        assertEquals(SIZE.toLong(), done.bytesUp)
        assertEquals(1, done.attempt)
        assertEquals("https://1fichier.com/?fixture", engine.receiptLink("a"))
        assertEquals(1, fixture.completedUploads.size)
        assertNull(engine.active.value)
        assertTrue("$updates progress values", updates <= quarters + 6)
        assertEquals(StartResult.NotStartable, engine.start("a"))
        assertEquals(StartResult.NotStartable, engine.start("none"))
    }

    @Test
    fun theLiveGateHasNoEffectAtAll() {
        add()
        val live = newEngine(EndpointPolicy())
        assertNull(live.enqueue("b", file()))
        assertEquals(StartResult.LiveDisabled, live.start("a"))
        assertEquals(StartResult.LiveDisabled, runBlocking { live.checkReceipt("a") })
        assertEquals(JobState.QUEUED, job("a", live).state)
        assertEquals(0, job("a", live).attempt)
        assertEquals(0, bindings.get())
        assertEquals(0, fixture.requests.size)
    }

    @Test
    fun aMissingCredentialStopsBeforeTheNetwork() {
        add()
        for (provider in listOf(Provider.ALLDEBRID, Provider.ONEFICHIER)) {
            val key = vault.get(provider.name)!!
            vault.remove(provider.name)
            assertEquals(StartResult.Blocked(Reason.CREDENTIAL_REJECTED), engine.start("a"))
            vault.put(provider.name, key)
        }
        assertEquals(JobState.QUEUED, job().state)
        assertEquals(0, fixture.requests.size)
    }

    @Test
    fun concurrentStartsGiveOneActiveJob() {
        // Two engines on one database: only the SQL condition stands between them.
        val other = newEngine()
        canRun.value = false
        val engines = listOf(engine, other)
        repeat(50) { round ->
            add("x$round")
            add("y$round")
            engine.stop() // held, so that only the taps below start anything
            canRun.value = true
            val go = CountDownLatch(1)
            val results = CopyOnWriteArrayList<StartResult>()
            val threads = (0 until 4).map {
                thread { go.await(); results += engines[it % 2].start(if (it < 2) "x$round" else "y$round") }
            }
            go.countDown()
            threads.forEach { it.join() }
            assertEquals("$results", 1, results.count { it == StartResult.Started })
            assertEquals("$results", 3, results.count { it == StartResult.AlreadyActive })
            engines.forEach { it.stop() }
            canRun.value = false
            runBlocking { engines.forEach { e -> withTimeout(DEADLINE_MILLIS) { e.active.first { it == null } } } }
        }
    }

    @Test
    fun aSecondTapIsANoOpAndTheNextJobFollowsSuccess() {
        add("a")
        add("b")
        val most = AtomicInteger()
        CoroutineScope(Dispatchers.Unconfined).also { scopes += it }.launch {
            engine.jobs.collect { list ->
                most.accumulateAndGet(list.count { it.state == JobState.TRANSFERRING || it.state == JobState.AWAITING_RECEIPT }, ::maxOf)
            }
        }
        assertEquals(StartResult.Started, engine.start("a"))
        assertEquals(StartResult.AlreadyActive, engine.start("a"))
        assertEquals(StartResult.AlreadyActive, engine.start("b"))
        await(JobState.RECEIVED, "a")
        await(JobState.RECEIVED, "b")
        assertEquals(1, most.get())
        assertEquals(2, fixture.completedUploads.size)
    }

    @Test
    fun blockedStatesDoNotStart() {
        canRun.value = false
        add()
        assertEquals(StartResult.Blocked(Reason.FOREGROUND_LEFT), engine.start("a"))
        engine.stop() // or returning to the app would start it
        canRun.value = true
        val ok = device.value
        for ((snapshot, state, expected) in listOf(
            Triple(NetworkSnapshot.NONE, ok, StartResult.Blocked(Reason.NO_NETWORK)),
            Triple(net(NetworkKind.UNKNOWN), ok, StartResult.Blocked(Reason.UNKNOWN_NETWORK)),
            Triple(net(NetworkKind.CELLULAR), ok, StartResult.NeedsConsent(NetworkKind.CELLULAR)),
            Triple(net(NetworkKind.ROAMING), ok, StartResult.NeedsConsent(NetworkKind.ROAMING)),
            Triple(net(NetworkKind.METERED_WIFI), ok, StartResult.NeedsConsent(NetworkKind.METERED_WIFI)),
            Triple(wifi(), ok.copy(batteryPercent = 14), StartResult.Blocked(Reason.BATTERY_LOW)),
            Triple(wifi(), ok.copy(thermalStatus = 3), StartResult.Blocked(Reason.THERMAL)),
        )) {
            network.value = snapshot
            device.value = state
            assertEquals(expected, engine.start("a"))
        }
        assertEquals(JobState.QUEUED, job().state)
        assertEquals(0, fixture.requests.size)
    }

    @Test
    fun aChangeBetweenTheClaimAndTheRunSendsNothing() {
        add()
        CoroutineScope(Dispatchers.Unconfined).also { scopes += it }.launch {
            engine.jobs.collect { list ->
                if (list.any { it.state == JobState.TRANSFERRING }) device.value = device.value.copy(batteryPercent = 14)
            }
        }
        engine.start("a")
        assertState(JobState.PAUSED, Reason.BATTERY_LOW)
        assertEquals(0, fixture.requests.size)
    }

    private fun stoppedDuringRun(reason: Reason, change: () -> Unit) {
        add()
        uploading()
        change()
        assertState(JobState.PAUSED, reason)
        assertStreamsClosed()
    }

    @Test
    fun losingTheNetworkStopsTheRun() = stoppedDuringRun(Reason.NO_NETWORK) { network.value = NetworkSnapshot.NONE }

    @Test
    fun cellularStopsTheRun() = stoppedDuringRun(Reason.NETWORK_CHANGED) { network.value = net(NetworkKind.CELLULAR) }

    @Test
    fun roamingStopsTheRun() = stoppedDuringRun(Reason.NETWORK_CHANGED) { network.value = net(NetworkKind.ROAMING) }

    @Test
    fun meteredWifiStopsTheRun() = stoppedDuringRun(Reason.NETWORK_CHANGED) { network.value = net(NetworkKind.METERED_WIFI) }

    @Test
    fun anUnknownNetworkStopsTheRun() = stoppedDuringRun(Reason.NETWORK_CHANGED) { network.value = net(NetworkKind.UNKNOWN) }

    @Test
    fun aNewNetworkOfTheSameKindStopsTheRunAndTheJobStaysPaused() {
        stoppedDuringRun(Reason.NETWORK_CHANGED) {
            // A loss that conflation hid: all that is left of it is the new id.
            network.value = wifi()
        }
        network.value = wifi()
        canRun.value = false
        canRun.value = true
        add("b")
        // A later waiting job runs; the paused one is left alone.
        network.value = wifi()
        await(JobState.RECEIVED, "b")
        assertEquals(JobState.PAUSED, job("a").state)
        assertEquals(1, job("a").attempt)
    }

    @Test
    fun aLowBatteryStopsTheRun() = stoppedDuringRun(Reason.BATTERY_LOW) { device.value = device.value.copy(batteryPercent = 14) }

    @Test
    fun heatStopsTheRun() = stoppedDuringRun(Reason.THERMAL) { device.value = device.value.copy(thermalStatus = 3) }

    @Test
    fun leavingTheForegroundPausesAndReturningDoesNotRestart() {
        stoppedDuringRun(Reason.FOREGROUND_LEFT) { canRun.value = false }
        canRun.value = true
        network.value = wifi()
        add("b")
        network.value = wifi()
        await(JobState.RECEIVED, "b")
        assertEquals(1, job("a").attempt)
        assertEquals(JobState.PAUSED, job("a").state)
    }

    @Test
    fun consentCoversOneStartOfOneJobOnOneNetwork() {
        network.value = net(NetworkKind.CELLULAR)
        val id = network.value.networkId
        add()
        val needed = StartResult.NeedsConsent(NetworkKind.CELLULAR)
        assertEquals(needed, engine.start("a", CostConsent("b", id, NetworkKind.CELLULAR)))
        assertEquals(needed, engine.start("a", CostConsent("a", id + 1, NetworkKind.CELLULAR)))
        assertEquals(needed, engine.start("a", CostConsent("a", id, NetworkKind.METERED_WIFI)))
        assertEquals(0, fixture.requests.size)
        val consent = CostConsent("a", id, NetworkKind.CELLULAR)
        uploading(consent = consent)
        engine.stop()
        assertState(JobState.PAUSED, Reason.USER_STOP)
        assertEquals(needed, engine.start("a"))
        assertEquals(needed, engine.start("a", consent))
        rate.value = RateChoice.UNLIMITED
        assertEquals(StartResult.Started, engine.start("a", consent.copy()))
        await(JobState.RECEIVED)
        assertEquals(2, job().attempt)
    }

    @Test
    fun theRunningLimiterFollowsTheUserAndTheDevice() {
        add()
        uploading()
        fun limit(expected: Long?) = assertEquals(expected, engine.active.value!!.rateLimit)
        limit(1L shl 20)
        rate.value = RateChoice.MIB_5
        limit(5L shl 20)
        device.value = device.value.copy(powerSave = true)
        limit(1L shl 20)
        device.value = device.value.copy(powerSave = false, thermalStatus = 2)
        limit(1L shl 20)
        rate.value = RateChoice.UNLIMITED
        limit(1L shl 20)
        device.value = device.value.copy(thermalStatus = 0)
        limit(null)
        await(JobState.RECEIVED)
    }

    @Test
    fun aUserStopHoldsTheQueueUntilTheUserStartsAgain() {
        add("a")
        add("b")
        uploading("a")
        engine.stop()
        assertState(JobState.PAUSED, Reason.USER_STOP, "a")
        // Neither new Wi-Fi nor a new process releases the queue.
        network.value = wifi()
        val reopened = newEngine()
        network.value = wifi()
        assertEquals(JobState.QUEUED, job("b", reopened).state)
        rate.value = RateChoice.UNLIMITED
        assertEquals(StartResult.Started, engine.start("a"))
        await(JobState.RECEIVED, "a")
        await(JobState.RECEIVED, "b")
    }

    @Test
    fun aWaitingJobStartsWhenUnmeteredWifiArrivesAndTheAppIsVisible() {
        network.value = net(NetworkKind.CELLULAR)
        add()
        canRun.value = false
        network.value = wifi()
        assertEquals(JobState.QUEUED, job().state)
        assertEquals(0, fixture.requests.size)
        canRun.value = true
        await(JobState.RECEIVED)
    }

    @Test
    fun theThreadThatReportsWifiDoesNoQueueWork() {
        val held = mutableListOf<Runnable>()
        val later = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                held += block
            }
        }
        network.value = net(NetworkKind.CELLULAR)
        val engine = newEngine(dispatcher = later)
        add(on = engine)
        network.value = wifi()
        assertEquals(JobState.QUEUED, job(on = engine).state)
        assertEquals(0, bindings.get())
        held.removeAt(0).run()
        assertEquals(JobState.TRANSFERRING, job(on = engine).state)
        assertEquals(1, bindings.get())
    }

    @Test
    fun cancelWhileQueued() {
        add()
        engine.cancel("a")
        assertState(JobState.CANCELLED, Reason.USER_CANCEL)
        assertEquals(StartResult.NotStartable, engine.start("a"))
        assertEquals(0, fixture.requests.size)
    }

    @Test
    fun cancelWhileResolving() {
        add()
        val gate = hold("/v4/link/unlock")
        engine.start("a")
        gate.reached()
        engine.cancel("a")
        assertState(JobState.CANCELLED, Reason.USER_CANCEL)
        gate.release.countDown()
        assertEquals(1, fixture.requests.size)
    }

    @Test
    fun cancelWhileUploading() {
        add()
        uploading()
        engine.cancel("a")
        assertState(JobState.CANCELLED, Reason.USER_CANCEL)
        assertStreamsClosed()
    }

    private fun cancelAfterTheLastChunk(path: String) {
        add()
        val gate = hold(path)
        engine.start("a")
        gate.reached()
        assertEquals(JobState.AWAITING_RECEIPT, job().state)
        engine.cancel("a")
        assertState(JobState.UNCERTAIN, Reason.USER_CANCEL)
        gate.release.countDown()
        engine.cancel("a")
        assertEquals(JobState.UNCERTAIN, job().state)
        assertEquals(StartResult.NotStartable, engine.start("a"))
        assertEquals(1, requests("/upload.cgi"))
    }

    @Test
    fun cancelAfterTheLastChunkIsUncertain() = cancelAfterTheLastChunk("/upload.cgi")

    @Test
    fun cancelWhileAskingForTheReceiptIsUncertain() = cancelAfterTheLastChunk("/end.pl")

    @Test
    fun cancelAfterTheReceiptChangesNothing() {
        add()
        engine.start("a")
        await(JobState.RECEIVED)
        engine.cancel("a")
        engine.stop()
        assertState(JobState.RECEIVED, null)
    }

    /** Runs [action] on the writing thread, inside onLastChunk and before the state changes. */
    private fun atTheLastChunk(action: () -> Unit) {
        var done = false
        onPolicyRead = {
            if (!done && Thread.currentThread().stackTrace.any { it.methodName == "onLastChunk" }) {
                done = true
                action()
            }
        }
    }

    @Test
    fun aCancelRecordedBeforeTheLastChunkAbortsTheUpload() {
        add()
        atTheLastChunk { engine.cancel("a") }
        engine.start("a")
        assertState(JobState.CANCELLED, Reason.USER_CANCEL)
        assertTrue(fixture.completedUploads.isEmpty())
    }

    @Test
    fun aFailedTransitionAtTheLastChunkAbortsTheUpload() {
        add()
        atTheLastChunk { assertTrue(store.move("a", JobState.TRANSFERRING, JobState.PAUSED)) }
        engine.start("a")
        await(JobState.PAUSED)
        assertTrue(fixture.completedUploads.isEmpty())
        assertEquals(0, requests("/end.pl"))
    }

    /** A dispatcher that stops running anything: the process is gone, nothing gets to clean up. */
    private class Mortal : CoroutineDispatcher() {
        @Volatile var dead = false
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (!dead) Dispatchers.Default.dispatch(context) { if (!dead) block.run() }
        }
    }

    private fun processDeath(state: JobState, after: JobState, reason: Reason?, reach: (TransferEngine) -> Unit) {
        val mortal = Mortal()
        val old = newEngine(dispatcher = mortal)
        add(on = old)
        reach(old)
        assertEquals(state, job(on = old).state)
        mortal.dead = true
        canRun.value = false
        val requests = fixture.requests.size
        val reopened = newEngine()
        assertEquals(after, job(on = reopened).state)
        assertEquals(reason, job(on = reopened).reason)
        assertEquals(requests, fixture.requests.size)
    }

    @Test
    fun processDeathWhileQueued() {
        canRun.value = false
        processDeath(JobState.QUEUED, JobState.QUEUED, null) {}
    }

    @Test
    fun processDeathWhileResolving() {
        val gate = hold("/v4/link/unlock")
        processDeath(JobState.TRANSFERRING, JobState.PAUSED, Reason.PROCESS_DEATH) { it.start("a"); gate.reached() }
    }

    @Test
    fun processDeathWhileUploading() =
        processDeath(JobState.TRANSFERRING, JobState.PAUSED, Reason.PROCESS_DEATH) { uploading(on = it) }

    @Test
    fun processDeathAfterTheLastChunk() {
        val gate = hold("/upload.cgi")
        processDeath(JobState.AWAITING_RECEIPT, JobState.UNCERTAIN, Reason.PROCESS_DEATH) { it.start("a"); gate.reached() }
    }

    @Test
    fun processDeathWhileAskingForTheReceipt() {
        val gate = hold("/end.pl")
        processDeath(JobState.AWAITING_RECEIPT, JobState.UNCERTAIN, Reason.PROCESS_DEATH) { it.start("a"); gate.reached() }
    }

    @Test
    fun processDeathAfterTheReceipt() = processDeath(JobState.RECEIVED, JobState.RECEIVED, null) {
        it.start("a")
        await(JobState.RECEIVED, on = it)
    }

    private fun uncertain(fault: Fault, reason: Reason) {
        add()
        fixture.fault = fault
        engine.start("a")
        assertState(JobState.UNCERTAIN, reason)
    }

    private fun check(consent: CostConsent? = null) = runBlocking { engine.checkReceipt("a", consent) }

    @Test
    fun aMissingReceiptIsRecoveredWithoutASecondUpload() {
        uncertain(Fault.MISSING_RECEIPT, Reason.RECEIPT_MISSING)
        assertEquals(StartResult.Started, check())
        assertState(JobState.UNCERTAIN, Reason.RECEIPT_MISSING)
        fixture.fault = Fault.RATE_LIMITED
        check()
        assertState(JobState.UNCERTAIN, Reason.RATE_LIMITED)
        fixture.fault = Fault.WRONG_RECEIPT_SIZE
        check()
        assertState(JobState.UNCERTAIN, Reason.RECEIPT_INVALID)
        fixture.fault = null
        check()
        assertState(JobState.RECEIVED, null)
        assertEquals("https://1fichier.com/?fixture", engine.receiptLink("a"))
        assertEquals(1, requests("/upload.cgi"))
        assertEquals(1, fixture.completedUploads.size)
        assertEquals(StartResult.NotStartable, check())
    }

    @Test
    fun checkingTheReceiptObeysTheNetworkPolicy() {
        uncertain(Fault.MISSING_RECEIPT, Reason.RECEIPT_MISSING)
        fixture.fault = null
        val before = fixture.requests.size
        network.value = NetworkSnapshot.NONE
        assertEquals(StartResult.Blocked(Reason.NO_NETWORK), check())
        network.value = net(NetworkKind.CELLULAR)
        assertEquals(StartResult.NeedsConsent(NetworkKind.CELLULAR), check())
        assertEquals(before, fixture.requests.size)
        assertEquals(StartResult.Started, check(CostConsent("a", network.value.networkId, NetworkKind.CELLULAR)))
        assertState(JobState.RECEIVED, null)
    }

    @Test
    fun onlyOneReceiptCheckRunsAtATime() {
        uncertain(Fault.MISSING_RECEIPT, Reason.RECEIPT_MISSING)
        fixture.fault = null
        val gate = hold("/end.pl")
        val first = thread { check() }
        gate.reached()
        assertEquals(StartResult.AlreadyActive, check())
        assertFalse(engine.confirmMissing("a"))
        gate.release.countDown()
        first.join()
        assertState(JobState.RECEIVED, null)
        assertEquals(2, requests("/end.pl"))
    }

    @Test
    fun confirmingItIsMissingNeedsANewStartAndForgetsTheOldUpload() {
        uncertain(Fault.MISSING_RECEIPT, Reason.RECEIPT_MISSING)
        assertFalse(engine.remove("a"))
        assertTrue(engine.confirmMissing("a"))
        assertFalse(engine.confirmMissing("a"))
        assertState(JobState.QUEUED, null)
        assertEquals(0L, job().bytesUp)
        assertEquals(StartResult.NotStartable, check())
        fixture.fault = null
        add("b")
        network.value = wifi()
        await(JobState.RECEIVED, "b")
        assertEquals(JobState.QUEUED, job("a").state)
        engine.start("a")
        await(JobState.RECEIVED)
        assertEquals(listOf("fixture1", "fixture2", "fixture3"), fixture.completedUploads.toList())
    }

    @Test
    fun removeDeletesOnlyFinishedJobs() {
        canRun.value = false
        add()
        assertFalse(engine.remove("a"))
        engine.cancel("a")
        assertTrue(engine.remove("a"))
        assertTrue(engine.jobs.value.isEmpty())
        assertTrue(newEngine().jobs.value.isEmpty())
    }

    @Test
    fun uploadIdAndReceiptLinkAreNotStoredInPlain() {
        add()
        engine.start("a")
        await(JobState.RECEIVED)
        val files = app.getDatabasePath("test-jobs.db").parentFile!!.listFiles()!!.filter { it.name.startsWith("test-jobs.db") }
        val stored = files.joinToString("") { it.readBytes().toString(Charsets.ISO_8859_1) }
        assertTrue("the database file was read", "Prueba privada" in stored)
        for (secret in listOf("fixture1", "up1.1fichier.com", "1fichier.com/?fixture", "dl.debrid.it", FixtureProviders.FICHIER_KEY)) {
            assertFalse(secret, secret in stored)
        }
        for (text in listOf("${engine.jobs.value}", "${file()}", "${job()}")) assertFalse(text, "Prueba privada" in text)
    }

    private fun failed(fault: Fault, reason: Reason) {
        add()
        fixture.fault = fault
        engine.start("a")
        assertState(JobState.FAILED, reason)
        assertTrue(fixture.completedUploads.isEmpty())
    }

    @Test
    fun aTruncatedSourceFailsAndRestartsOnlyByHand() {
        failed(Fault.TRUNCATED_SOURCE, Reason.TRUNCATED)
        network.value = wifi()
        fixture.fault = null
        assertEquals(1, job().attempt)
        assertEquals(StartResult.Started, engine.start("a"))
        await(JobState.RECEIVED)
    }

    @Test
    fun aRateLimitedSourceIsNotRetried() {
        failed(Fault.RATE_LIMITED, Reason.RATE_LIMITED)
        assertEquals(1, fixture.requests.size)
    }

    private fun stoppedDuringCheck(reason: Reason, change: () -> Unit) {
        uncertain(Fault.MISSING_RECEIPT, Reason.RECEIPT_MISSING)
        fixture.fault = null
        val gate = hold("/end.pl")
        val asking = thread { check() }
        gate.reached()
        change()
        asking.join(5_000)
        assertFalse("still asking", asking.isAlive)
        assertState(JobState.UNCERTAIN, reason)
    }

    @Test
    fun aNetworkChangeStopsAReceiptCheck() = stoppedDuringCheck(Reason.NETWORK_CHANGED) { network.value = net(NetworkKind.CELLULAR) }

    @Test
    fun leavingStopsAReceiptCheck() = stoppedDuringCheck(Reason.FOREGROUND_LEFT) { canRun.value = false }

    @Test
    fun heatStopsAReceiptCheck() = stoppedDuringCheck(Reason.THERMAL) { device.value = device.value.copy(thermalStatus = 3) }

    @Test
    fun aReceiptCheckNeedsTheAppToBeAllowedToRun() {
        uncertain(Fault.MISSING_RECEIPT, Reason.RECEIPT_MISSING)
        val before = fixture.requests.size
        canRun.value = false
        assertEquals(StartResult.Blocked(Reason.FOREGROUND_LEFT), check())
        assertEquals(before, fixture.requests.size)
    }

    @Test
    fun aKeystoreFailureAtTheTargetFailsBeforeAnyUpload() {
        add()
        var broken = true
        val sealing = Vault(app.getSharedPreferences("test-vault", 0)) {
            if (broken && Thread.currentThread().stackTrace.any { it.methodName == "seal" }) throw java.security.ProviderException()
            secretKey
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val engine = TransferEngine(store, sealing, environment, fixture.policy, rate, canRun, scope, fixture.trust)
        assertEquals(StartResult.Started, engine.start("a"))
        assertState(JobState.FAILED, Reason.INTERNAL, on = engine)
        broken = false
        assertEquals(0, requests("/upload.cgi"))
    }

    /** Holds the first DNS lookup, which nothing can interrupt. */
    private fun holdDns(): Gate {
        val gate = Gate().also { gates += it }
        dns = okhttp3.Dns {
            if (gate.entered.count > 0) {
                gate.entered.countDown()
                gate.release.await(GATE_MILLIS, TimeUnit.MILLISECONDS)
            }
            fixture.binding.dns.lookup(it)
        }
        return gate
    }

    @Test
    fun aStopShowsAtOnceWhileADnsLookupBlocks() {
        val gate = holdDns()
        add()
        engine.start("a")
        gate.reached()
        assertFalse(engine.active.value!!.stopping)
        engine.stop()
        assertTrue(engine.active.value!!.stopping)
        gate.release.countDown()
        assertState(JobState.PAUSED, Reason.USER_STOP)
    }

    @Test
    fun aRecoveryWhileTheRunItStoppedStillEndsStartsTheWaitingJob() {
        for ((id, low) in listOf("battery" to device.value.copy(batteryPercent = 14), "heat" to device.value.copy(thermalStatus = 3))) {
            val fine = device.value
            val gate = holdDns()
            add(id)
            add("$id-next")
            engine.start(id)
            gate.reached()
            device.value = low
            device.value = fine
            gate.release.countDown()
            assertEquals(JobState.PAUSED, await(JobState.PAUSED, id).state)
            assertState(JobState.RECEIVED, null, "$id-next")
            assertEquals(1, job(id).attempt)
        }
    }

    @Test
    fun aStopIsRecordedBeforeTheQueueIsWritten() {
        val gate = holdDns()
        add("a")
        add("b")
        engine.start("a")
        gate.reached()
        var heldFirst: Boolean? = null
        CoroutineScope(Dispatchers.Unconfined).also { scopes += it }.launch {
            engine.active.collect { if (it?.stopping == true && heldFirst == null) heldFirst = store.find("b")!!.held }
        }
        engine.stop()
        assertEquals(false, heldFirst)
        assertTrue(store.find("b")!!.held)
        gate.release.countDown()
        assertState(JobState.PAUSED, Reason.USER_STOP)
    }

    @Test
    fun aStopFromTheMainThreadIsRecordedAtOnceAndNothingStartsBeforeItIsWritten() {
        val held = mutableListOf<Runnable>()
        val later = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                held += block
            }
        }
        network.value = net(NetworkKind.CELLULAR)
        val engine = newEngine(dispatcher = later)
        add(on = engine)
        engine.stopSoon()
        assertFalse("the database is not written by the caller", store.find("a")!!.held)
        network.value = wifi()
        // Last first: the start that the Wi-Fi asked for runs before the write of the stop.
        while (held.isNotEmpty()) held.removeAt(held.lastIndex).run()
        assertEquals(JobState.QUEUED, job(on = engine).state)
        assertTrue(store.find("a")!!.held)
        assertEquals(0, fixture.requests.size)
    }

    @Test
    fun aStopThatCouldNotBeWrittenIsNotForgotten() {
        network.value = net(NetworkKind.CELLULAR)
        val engine = newEngine(dispatcher = Dispatchers.Unconfined)
        add(on = engine)
        store.writableDatabase.execSQL("CREATE TRIGGER broken BEFORE UPDATE OF held ON jobs BEGIN SELECT RAISE(ABORT, 'x'); END")
        assertTrue(runCatching { engine.stop() }.isFailure)
        store.writableDatabase.execSQL("DROP TRIGGER broken")
        network.value = wifi()
        assertEquals(JobState.QUEUED, job(on = engine).state)
        assertTrue(store.find("a")!!.held)
        assertEquals(0, fixture.requests.size)
    }

    private fun wait(id: String) = assertEquals(id, engine.enqueue(id, file(), wait = true))

    @Test
    fun aJobAskedToWaitOnClearWifiStartsAtOnce() {
        engine
        wait("a")
        await(JobState.RECEIVED)
    }

    @Test
    fun aJobAskedToWaitOnCellularStaysQueued() {
        network.value = net(NetworkKind.CELLULAR)
        wait("a")
        assertEquals(JobState.QUEUED, job().state)
        assertEquals(0, fixture.requests.size)
    }

    @Test
    fun aWaitingJobStartsWhenTheBatteryOrHeatRecovers() {
        val ok = device.value
        for ((id, bad) in listOf("a" to ok.copy(batteryPercent = 14), "b" to ok.copy(thermalStatus = 3))) {
            device.value = bad
            wait(id)
            assertEquals(JobState.QUEUED, job(id).state)
            device.value = ok
            await(JobState.RECEIVED, id)
        }
    }

    @Test
    fun theNextJobFollowsAFailedRunAndTheFailedOneStays() {
        add("a")
        add("b")
        val gate = hold("/v4/link/unlock")
        fixture.fault = Fault.TRUNCATED_SOURCE
        engine.start("a")
        gate.reached()
        fixture.fault = Fault.TRUNCATED_SOURCE
        gate.release.countDown()
        assertState(JobState.FAILED, Reason.TRUNCATED, "a")
        // b got its turn, and with the same fault failed once too.
        assertState(JobState.FAILED, Reason.TRUNCATED, "b")
        assertEquals(1, job("a").attempt)
        assertEquals(1, job("b").attempt)
    }

    @Test
    fun aRateLimitDoesNotSendTheNextJobToTheSameProvider() {
        add("a")
        add("b")
        fixture.fault = Fault.RATE_LIMITED
        engine.start("a")
        assertState(JobState.FAILED, Reason.RATE_LIMITED, "a")
        // Takes the engine lock, so the end of the run is over.
        engine.cancel("none")
        assertState(JobState.QUEUED, null, "b")
        assertEquals(1, fixture.requests.size)
    }

    @Test
    fun aNewWifiPausesTheRunAndStartsTheWaitingJob() {
        add("a")
        add("b")
        val gate = hold("/v4/link/unlock")
        engine.start("a")
        gate.reached()
        network.value = wifi()
        gate.release.countDown()
        assertState(JobState.PAUSED, Reason.NETWORK_CHANGED, "a")
        assertState(JobState.RECEIVED, null, "b")
        assertEquals(1, job("a").attempt)
    }

    /** The waiting job was confirmed for unmetered Wi-Fi: no other network may start it. */
    private fun startsNothingOn(kind: NetworkKind) {
        add("a")
        add("b")
        val gate = hold("/v4/link/unlock")
        engine.start("a")
        gate.reached()
        network.value = net(kind)
        gate.release.countDown()
        assertState(JobState.PAUSED, Reason.NETWORK_CHANGED, "a")
        assertNextStillWaits()
        assertEquals(1, fixture.requests.size)
    }

    @Test
    fun aChangeToCellularStartsNothing() = startsNothingOn(NetworkKind.CELLULAR)

    @Test
    fun aChangeToRoamingStartsNothing() = startsNothingOn(NetworkKind.ROAMING)

    @Test
    fun aChangeToMeteredWifiStartsNothing() = startsNothingOn(NetworkKind.METERED_WIFI)

    @Test
    fun aChangeToAnUnknownNetworkStartsNothing() = startsNothingOn(NetworkKind.UNKNOWN)

    /** A run that never uploaded must not make the fixture cut another request of the next one. */
    @Test
    fun aFaultOnlyCutsTheUploadItIsMeantFor() {
        fun paths() = fixture.requests.map { it.url.encodedPath }
        val untilTheUpload = listOf("/v4/link/unlock", "/dl/1", "/v1/upload/get_upload_server.cgi")
        add("a")
        add("b")
        val gate = hold("/v1/upload/get_upload_server.cgi")
        engine.start("a")
        gate.reached()
        // The source is opened before the upload node is asked for, so a has its download already.
        assertEquals(untilTheUpload, paths())
        engine.cancel("a")
        gate.release.countDown()
        await(JobState.CANCELLED, "a")
        runBlocking { withTimeout(DEADLINE_MILLIS) { while (!fixture.uploadExpected) kotlinx.coroutines.delay(5) } }
        fixture.requests.clear()
        fixture.fault = Fault.DROP_MID_UPLOAD
        engine.start("b")
        assertState(JobState.PAUSED, Reason.NETWORK, "b")
        // The attempt of b, in order and each once: the fault cut its upload and nothing before it.
        assertEquals(untilTheUpload, paths().filter { it != "/upload.cgi" })
        assertTrue("uploads", requests("/upload.cgi") <= 1)
        assertTrue(fixture.completedUploads.isEmpty())
        assertEquals(1, job("b").attempt)
    }

    /** Fifty runs disturbed at random moments, the same ones every time. */
    @Test
    fun aFullyArrivedUploadIsNeverSentTwiceOrForgotten() {
        val random = java.util.Random(7)
        val most = AtomicInteger()
        CoroutineScope(Dispatchers.Unconfined).also { scopes += it }.launch {
            engine.jobs.collect { list ->
                most.accumulateAndGet(list.count { it.state == JobState.TRANSFERRING || it.state == JobState.AWAITING_RECEIPT }, ::maxOf)
            }
        }
        val ok = device.value
        val faults = listOf(null, null, null, Fault.MISSING_RECEIPT, Fault.DROP_AFTER_UPLOAD, Fault.DROP_MID_UPLOAD)
        val disturbances = listOf<(String) -> Unit>(
            {},
            { engine.cancel(it) },
            { engine.stop() },
            { network.value = net(NetworkKind.CELLULAR) },
            { network.value = NetworkSnapshot.NONE },
            { device.value = ok.copy(batteryPercent = 14) },
            { canRun.value = false },
            { engine.start(it) },
        )
        fun idle() = runBlocking { withTimeout(DEADLINE_MILLIS) { engine.active.first { it == null } } }
        repeat(50) { round ->
            val id = "r$round"
            fixture.fault = faults[random.nextInt(faults.size)]
            add(id)
            engine.start(id)
            Thread.sleep(random.nextInt(40).toLong())
            disturbances[random.nextInt(disturbances.size)](id)
            idle()
            engine.stop()
            idle()
            canRun.value = true
            device.value = ok
            network.value = wifi()
            idle()
            // Each upload body is 2 MiB; completedUploads keeps what is asserted.
            fixture.requests.clear()
        }
        assertEquals(1, most.get())
        val sent = fixture.completedUploads.toList()
        assertEquals("sent twice", sent.distinct(), sent)
        var arrived = 0
        for (job in engine.jobs.value) {
            val target = store.target(job.id)?.let { vault.open("target:${job.id}", it) }?.substringAfter('\n')
            if (target in sent) {
                arrived++
                assertTrue("$job", job.state == JobState.RECEIVED || job.state == JobState.UNCERTAIN)
                assertEquals(1, job.attempt)
            }
        }
        assertEquals(sent.size, arrived)
        assertTrue("$arrived arrived", arrived > 5)
    }

    @Test
    fun everyFailureAndBlockReasonHasAReason() {
        (Failure.entries.map { it.name } + BlockReason.entries.map { it.name }).forEach { Reason.valueOf(it) }
    }

    /** After [a] has ended, job b has not started. */
    private fun assertNextStillWaits() {
        // Takes the engine lock, so the end of the run is over.
        engine.cancel("none")
        assertNull(engine.active.value)
        assertState(JobState.QUEUED, null, "b")
        assertEquals(0, job("b").attempt)
    }

    @Test
    fun aRejectedCredentialDoesNotSendTheNextJob() {
        add("a")
        add("b")
        fixture.fault = Fault.AUTH_ERROR
        engine.start("a")
        assertState(JobState.FAILED, Reason.CREDENTIAL_REJECTED, "a")
        assertNextStillWaits()
    }

    private fun aJobAskedToWaitStaysQueuedAfter(fault: Fault, path: String, state: JobState, reason: Reason) {
        add("a")
        val gate = hold(path)
        fixture.fault = fault
        engine.start("a")
        gate.reached()
        wait("b")
        gate.release.countDown()
        assertState(state, reason, "a")
        assertNextStillWaits()
    }

    @Test
    fun aJobAskedToWaitDuringARateLimitedRunStaysQueued() =
        aJobAskedToWaitStaysQueuedAfter(Fault.RATE_LIMITED, "/v4/link/unlock", JobState.FAILED, Reason.RATE_LIMITED)

    @Test
    fun anUncertainRunKeepsTheRestWaiting() =
        aJobAskedToWaitStaysQueuedAfter(Fault.MISSING_RECEIPT, "/end.pl", JobState.UNCERTAIN, Reason.RECEIPT_MISSING)

    @Test
    fun aUserStopStopsAReceiptCheck() = stoppedDuringCheck(Reason.USER_STOP) { engine.stop() }

    @Test
    fun aCancelStopsAReceiptCheck() = stoppedDuringCheck(Reason.USER_CANCEL) { engine.cancel("a") }
}
