package io.github.krlooo.nebula.transfer

import io.github.krlooo.nebula.fixtures.Fault
import io.github.krlooo.nebula.fixtures.FixtureProviders
import io.github.krlooo.nebula.net.Failure
import io.github.krlooo.nebula.net.NetworkBinding
import io.github.krlooo.nebula.net.TransferException
import io.github.krlooo.nebula.provider.AllDebridClient
import io.github.krlooo.nebula.provider.LibrarySource
import io.github.krlooo.nebula.provider.OneFichierClient
import io.github.krlooo.nebula.provider.ResolvedSource
import io.github.krlooo.nebula.provider.SourceRef
import io.github.krlooo.nebula.provider.TorBoxClient
import io.github.krlooo.nebula.provider.TorBoxKind
import io.github.krlooo.nebula.provider.UploadTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import okio.Sink
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

private const val SIZE = 1024 * 1024 + 7

class RelayTest {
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
    private val factory = fixture.factory(NetworkBinding(recording, fixture.binding.dns))
    private val relay = Relay(factory, OneFichierClient(factory, FixtureProviders.FICHIER_KEY))
    private val allDebrid = AllDebridClient(factory, FixtureProviders.ALLDEBRID_KEY)
    private val listener = Recorder()

    private inner class Recorder : RelayListener {
        val events = CopyOnWriteArrayList<String>()
        var down = 0L
        var up = 0L
        var lastChunk: () -> Unit = {}

        override suspend fun onTarget(target: UploadTarget) {
            events += "target:${target.host}:${target.id}:uploads=${uploads()}"
        }

        override fun onLastChunk() {
            events += "lastChunk:up=$up:completed=${fixture.completedUploads.size}"
            lastChunk()
        }

        override fun onProgress(down: Long, up: Long) {
            this.down = down
            this.up = up
        }
    }

    @After
    fun tearDown() {
        assertEquals(emptyList<String>(), fixture.violations.toList())
        fixture.close()
    }

    private fun uploads() = fixture.requests.count { it.url.encodedPath == "/upload.cgi" }

    private suspend fun run(
        source: LibrarySource = allDebrid,
        ref: SourceRef = SourceRef.AllDebrid(FixtureProviders.SAVED_LINK),
        size: Long = SIZE.toLong(),
        limiter: RateLimiter = RateLimiter(null),
    ) = relay.run(source, ref, "Prueba/vídeo.mkv", size, limiter, listener)

    private fun failed(fault: Fault): Failure = runBlocking {
        fixture.fault = fault
        val result = run() as RelayResult.Failed
        assertTrue(fixture.completedUploads.isEmpty())
        assertTrue(listener.events.none { it.startsWith("lastChunk") })
        result.failure
    }

    @Test
    fun relaysEveryByteAndReturnsTheReceipt() = runBlocking {
        val result = run() as RelayResult.Received
        assertEquals("https://1fichier.com/?fixture", result.receipt.link)
        assertEquals(SIZE.toLong(), result.receipt.size)
        assertEquals(listOf("fixture1"), fixture.completedUploads.toList())
        assertEquals(SIZE.toLong(), listener.down)
        assertEquals(SIZE.toLong(), listener.up)
    }

    @Test
    fun relaysFromTorBox() = runBlocking {
        val torBox = TorBoxClient(factory, FixtureProviders.TORBOX_TOKEN)
        assertTrue(run(torBox, SourceRef.TorBox(TorBoxKind.TORRENT, 7, 0)) is RelayResult.Received)
    }

    @Test
    fun persistsTargetBeforeUploadAndLastChunkBeforeItIsSent() = runBlocking {
        run()
        assertEquals(
            listOf("target:up1.1fichier.com:fixture1:uploads=0", "lastChunk:up=${SIZE - 7}:completed=0"),
            listener.events.toList(),
        )
    }

    @Test
    fun aThrowFromLastChunkAbortsTheUpload() = runBlocking {
        listener.lastChunk = { throw IllegalStateException("database") }
        val error = runCatching { run() }.exceptionOrNull()
        assertEquals("database", error?.message)
        assertTrue(fixture.completedUploads.isEmpty())
    }

    @Test
    fun sizeChangeStopsBeforeAnyUploadRequest() {
        assertEquals(Failure.SIZE_CHANGED, failed(Fault.WRONG_LENGTH))
        assertEquals(0, fixture.requests.count { "upload" in it.url.encodedPath })
    }

    @Test
    fun encodedOrUnframedOrFailedSourceStopsBeforeAnyUploadRequest() = runBlocking {
        for (response in listOf(
            MockResponse.Builder().addHeader("Content-Encoding", "gzip").body("x".repeat(9)).build(),
            MockResponse.Builder().chunkedBody("x".repeat(9), 4).build(),
            MockResponse.Builder().code(206).body("x".repeat(9)).build(),
        )) {
            fixture.respond = { if (it.url.encodedPath.startsWith("/dl/")) response else null }
            assertEquals(RelayResult.Failed(Failure.UNSUPPORTED_SOURCE), run(size = 9))
        }
        assertEquals(0, fixture.requests.count { "upload" in it.url.encodedPath })
    }

    @Test
    fun truncatedSourceNeverCompletesTheUpload() = assertEquals(Failure.TRUNCATED, failed(Fault.TRUNCATED_SOURCE))

    @Test
    fun overrunNeverCompletesTheUpload() = assertEquals(Failure.OVERRUN, failed(Fault.EXTRA_BYTES))

    @Test
    fun rateLimitedSource() = assertEquals(Failure.RATE_LIMITED, failed(Fault.RATE_LIMITED))

    @Test
    fun rejectedCredential() = assertEquals(Failure.CREDENTIAL_REJECTED, failed(Fault.AUTH_ERROR))

    @Test
    fun redirectOffOriginIsNotFollowed() {
        assertEquals(Failure.REDIRECT_REJECTED, failed(Fault.REDIRECT_OFF_ORIGIN))
        assertEquals(1, fixture.requests.count { it.url.encodedPath.startsWith("/dl/") })
    }

    @Test
    fun atMostThreeSameOriginRedirectsAreFollowed() = runBlocking {
        var hops = 0
        var limit = 3
        fixture.respond = {
            if (it.url.encodedPath.startsWith("/dl/") && hops < limit) {
                hops++
                MockResponse.Builder().code(302).addHeader("Location", "/dl/1?hop=$hops").build()
            } else {
                null
            }
        }
        assertTrue(run() is RelayResult.Received)
        hops = 0
        limit = 4
        assertEquals(RelayResult.Failed(Failure.REDIRECT_REJECTED), run())
    }

    @Test
    fun linksOutsideThePolicyAreNeverRequested() = runBlocking {
        for (link in listOf("http://dl.debrid.it/x", "https://evil.tld/x", "https://api.1fichier.com/x")) {
            val source = object : LibrarySource by allDebrid {
                override suspend fun resolve(ref: SourceRef) = ResolvedSource(link.toHttpUrl(), null, null)
            }
            assertEquals(link, RelayResult.Failed(Failure.ENDPOINT_REJECTED), run(source))
        }
        assertEquals(0, fixture.requests.size)
    }

    /** A file the socket buffers cannot swallow once the server stops reading half way. */
    private fun largeUpload(fault: Fault, test: (FixtureProviders, suspend (RelayListener) -> RelayResult) -> Unit) {
        val size = 32 * 1024 * 1024
        FixtureProviders(size).use { large ->
            large.fault = fault
            val factory = large.factory(NetworkBinding(recording, large.binding.dns))
            val relay = Relay(factory, OneFichierClient(factory, FixtureProviders.FICHIER_KEY))
            val source = AllDebridClient(factory, FixtureProviders.ALLDEBRID_KEY)
            test(large) { relay.run(source, SourceRef.AllDebrid(FixtureProviders.SAVED_LINK), "f", size.toLong(), RateLimiter(null), it) }
            assertEquals(emptyList<String>(), large.violations.toList())
            assertTrue(large.completedUploads.isEmpty())
        }
    }

    @Test
    fun dropMidUploadIsASafeFailure() = largeUpload(Fault.DROP_MID_UPLOAD) { _, run ->
        assertEquals(RelayResult.Failed(Failure.NETWORK), runBlocking { run(listener) })
        assertTrue(listener.events.none { it.startsWith("lastChunk") })
    }

    @Test
    fun dropAfterTheFullBodyIsSettledByTheReceipt() = runBlocking {
        fixture.fault = Fault.DROP_AFTER_UPLOAD
        assertTrue(run() is RelayResult.Received)
        assertEquals(1, uploads())
    }

    private fun uncertain(fault: Fault) = runBlocking {
        fixture.fault = fault
        val result = run() as RelayResult.Uncertain
        assertEquals(1, uploads())
        assertEquals(1, fixture.requests.count { it.url.encodedPath == "/end.pl" })
        result.failure
    }

    @Test
    fun htmlAnswerToTheUploadIsUncertain() = assertEquals(Failure.DESTINATION_REJECTED, uncertain(Fault.DESTINATION_HTML))

    @Test
    fun missingReceiptIsUncertain() = assertEquals(Failure.RECEIPT_MISSING, uncertain(Fault.MISSING_RECEIPT))

    @Test
    fun lateReceiptIsUncertain() = assertEquals(Failure.RECEIPT_MISSING, uncertain(Fault.LATE_RECEIPT))

    @Test
    fun wrongReceiptSizeIsUncertain() = assertEquals(Failure.RECEIPT_INVALID, uncertain(Fault.WRONG_RECEIPT_SIZE))

    private fun cancelWhile(
        fixture: FixtureProviders = this.fixture,
        blocked: suspend (CompletableDeferred<Unit>) -> Unit,
    ) = runBlocking {
        val started = CompletableDeferred<Unit>()
        val job = async(Dispatchers.Default) { blocked(started) }
        // Getting there may be slow; the cancel itself must not be.
        withTimeout(45_000) { started.await() }
        withTimeout(5_000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        // Library API, download, 1fichier API, upload.
        assertEquals(4, sockets.size)
        assertTrue(sockets.all { it.isClosed })
        assertTrue(fixture.completedUploads.isEmpty())
    }

    /** Completes [stalled] once no byte has moved for 100 ms. */
    private suspend fun stall(stalled: CompletableDeferred<Unit>, run: suspend (RelayListener) -> Unit) = coroutineScope {
        val moved = AtomicLong(-1)
        launch {
            var seen = -1L
            var quiet = 0
            while (quiet < 20) {
                delay(5)
                val now = moved.get()
                quiet = if (now >= 0 && now == seen) quiet + 1 else 0
                seen = now
            }
            stalled.complete(Unit)
        }
        run(object : RelayListener by listener {
            override fun onProgress(down: Long, up: Long) = moved.set(down + up)
        })
    }

    @Test
    fun cancellingAStalledSourceClosesBothConnections() {
        fixture.fault = Fault.STALLED_SOURCE
        cancelWhile { stalled ->
            stall(stalled) {
                relay.run(allDebrid, SourceRef.AllDebrid(FixtureProviders.SAVED_LINK), "f", SIZE.toLong(), RateLimiter(null), it)
            }
        }
    }

    @Test
    fun cancellingABlockedWriteClosesBothConnections() = largeUpload(Fault.STALLED_UPLOAD) { large, run ->
        cancelWhile(large) { stalled -> stall(stalled) { run(it) } }
    }

    @Test
    fun cancellingWhileTheRateLimiterWaitsClosesBothConnections() = cancelWhile { started ->
        run(limiter = RateLimiter(1, sleep = { started.complete(Unit); Thread.sleep(1) }))
    }

    /** Generated bytes, counted, never held. */
    private class Generated(private var left: Long) : Source {
        var pulled = 0L
        private val block = ByteArray(8192) { it.toByte() }
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (left == 0L) return -1
            val count = minOf(byteCount, left, block.size.toLong()).toInt()
            sink.write(block, 0, count)
            left -= count
            pulled += count
            return count.toLong()
        }
        override fun timeout() = Timeout.NONE
        override fun close() = Unit
    }

    private class Counting(private val source: Generated) : Sink {
        var written = 0L
        var maxAhead = 0L
        override fun write(source: Buffer, byteCount: Long) {
            written += byteCount
            maxAhead = maxOf(maxAhead, this.source.pulled - written)
            source.skip(byteCount)
        }
        override fun flush() = Unit
        override fun timeout() = Timeout.NONE
        override fun close() = Unit
    }

    @Test
    fun aLargeFileNeedsOnlyABoundedBuffer() {
        val size = 512L * 1024 * 1024 + 1
        val source = Generated(size)
        val counting = Counting(source)
        val sink = counting.buffer()
        FileBody(source.buffer(), size, RateLimiter(null), listener).writeTo(sink)
        sink.flush()
        assertEquals(size, counting.written)
        assertTrue("read ahead ${counting.maxAhead}", counting.maxAhead <= CHUNK_BYTES + 8192)
    }

    @Test
    fun overrunWithholdsTheLastChunk() {
        val source = Generated(CHUNK_BYTES * 2L + 1)
        val counting = Counting(source)
        val sink = counting.buffer()
        val body = FileBody(source.buffer(), CHUNK_BYTES * 2L, RateLimiter(null), listener)
        assertThrows(TransferException::class.java) { body.writeTo(sink) }
        sink.flush()
        assertEquals(CHUNK_BYTES.toLong(), counting.written)
        assertFalse(body.sentLast)
    }

    @Test
    fun rateLimiterPacesAndFollowsChanges() {
        var now = 0L
        val limiter = RateLimiter(1000, { now }, { now += it })
        limiter.acquire(500)
        assertEquals(500_000_000L, now)
        limiter.bytesPerSecond = 2000
        limiter.acquire(1000)
        assertEquals(1_000_000_000L, now)
        limiter.bytesPerSecond = null
        limiter.acquire(1_000_000)
        assertEquals(1_000_000_000L, now)
    }

    @Test
    fun anExpiredRefusedOrBrokenLinkIsASourceFailure() = runBlocking {
        for (code in listOf(401, 403, 404, 410, 500, 502)) {
            fixture.respond = { if (it.url.encodedPath.startsWith("/dl/")) MockResponse.Builder().code(code).build() else null }
            assertEquals("$code", RelayResult.Failed(Failure.SOURCE_FAILED), run(size = 9))
        }
        assertEquals(0, uploads())
    }

    @Test
    fun theLimiterDoesNotOverflowAfterALongGap() {
        var now = 0L
        val limiter = RateLimiter(10L shl 20, { now }, { throw AssertionError("waited") })
        now = 3_600_000_000_000
        limiter.acquire(CHUNK_BYTES)
    }

    @Test
    fun cancellingAfterTheLastChunkThrowsAndKeepsTheMark() {
        for (path in listOf("/upload.cgi", "/end.pl")) {
            val release = java.util.concurrent.CountDownLatch(1)
            val asked = CompletableDeferred<Unit>()
            fixture.respond = {
                if (it.url.encodedPath == path) {
                    asked.complete(Unit)
                    release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                }
                null
            }
            listener.events.clear()
            runBlocking {
                var returned = false
                val job = launch(Dispatchers.Default) {
                    run()
                    returned = true
                }
                withTimeout(45_000) { asked.await() }
                withTimeout(5_000) { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
                assertFalse("$path returned a result", returned)
            }
            release.countDown()
            assertTrue(path, listener.events.any { it.startsWith("lastChunk") })
        }
    }
}
