package io.github.krlooo.nebula.transfer

import io.github.krlooo.nebula.net.Calls
import io.github.krlooo.nebula.net.Failure
import io.github.krlooo.nebula.net.HttpClientFactory
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.net.TransferException
import io.github.krlooo.nebula.net.cancellableIo
import io.github.krlooo.nebula.net.failureOf
import io.github.krlooo.nebula.provider.LibrarySource
import io.github.krlooo.nebula.provider.OneFichierClient
import io.github.krlooo.nebula.provider.Receipt
import io.github.krlooo.nebula.provider.SourceRef
import io.github.krlooo.nebula.provider.UploadTarget
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.BufferedSource
import java.io.EOFException
import java.io.IOException
import java.net.ProtocolException

/** A throw from any callback aborts the attempt and comes out of [Relay.run]; throw no IOException. */
interface RelayListener {
    /** Persist the target. Nothing has been uploaded yet. */
    suspend fun onTarget(target: UploadTarget)

    /**
     * Persist AWAITING_RECEIPT. Runs on an IO thread, before the last file bytes reach the socket.
     * Once it has returned, the destination may hold the whole file, whatever happens next.
     */
    fun onLastChunk()

    /** File bytes received from the source and handed to the destination. IO thread. */
    fun onProgress(down: Long, up: Long)
}

sealed interface RelayResult {
    /** [RelayListener.onLastChunk] never completed: the destination cannot have the file. */
    data class Failed(val failure: Failure) : RelayResult

    /** The destination may have the file and gave no valid receipt. Never upload again blindly. */
    data class Uncertain(val failure: Failure) : RelayResult

    class Received(val receipt: Receipt) : RelayResult
}

internal const val CHUNK_BYTES = 64 * 1024

internal class FileBody(
    private val source: BufferedSource,
    private val size: Long,
    private val limiter: RateLimiter,
    private val listener: RelayListener,
    private val cancelled: () -> Boolean = { false },
) : RequestBody() {
    /** True once [RelayListener.onLastChunk] has returned. */
    var sentLast = false
        private set
    var failure: Failure? = null
        private set
    var listenerError: Throwable? = null
        private set

    override fun contentType() = "application/octet-stream".toMediaType()

    override fun contentLength() = size

    override fun isOneShot() = true

    override fun writeTo(sink: BufferedSink) {
        val buffer = ByteArray(CHUNK_BYTES)
        var done = 0L
        while (done < size) {
            val count = minOf(size - done, CHUNK_BYTES.toLong()).toInt()
            limiter.acquire(count, cancelled)
            val last = done + count == size
            // The source must be at its end before the last chunk is released.
            val extra = fromSource {
                var filled = 0
                while (filled < count) {
                    val read = source.read(buffer, filled, count - filled)
                    if (read == -1) throw EOFException()
                    filled += read
                }
                last && !source.exhausted()
            }
            if (extra) fail(Failure.OVERRUN)
            tell { listener.onProgress(done + count, done) }
            if (last) {
                tell { listener.onLastChunk() }
                sentLast = true
            }
            sink.write(buffer, 0, count)
            sink.flush()
            done += count
            tell { listener.onProgress(done, done) }
        }
    }

    private fun <T> fromSource(read: () -> T): T = try {
        read()
    } catch (e: IOException) {
        // OkHttp reports a body cut short of its Content-Length as ProtocolException.
        fail(if (e is EOFException || e is ProtocolException) Failure.TRUNCATED else Failure.NETWORK)
    }

    private fun fail(reason: Failure): Nothing {
        failure = reason
        throw TransferException(reason)
    }

    private fun tell(callback: () -> Unit) {
        try {
            callback()
        } catch (e: Throwable) {
            listenerError = e
            throw IOException("listener")
        }
    }
}

/** One attempt from a library to 1fichier, without keeping the file. */
class Relay(private val factory: HttpClientFactory, private val destination: OneFichierClient) {
    /**
     * [size] is the size the user reviewed. Cancelling the coroutine closes both connections and throws;
     * whether the outcome is then uncertain depends on [RelayListener.onLastChunk] having run.
     */
    suspend fun run(
        source: LibrarySource,
        ref: SourceRef,
        name: String,
        size: Long,
        limiter: RateLimiter,
        listener: RelayListener,
    ): RelayResult {
        require(size > 0)
        var upload: Pair<UploadTarget, FileBody>? = null
        val failure = try {
            val url = source.resolve(ref).url
            cancellableIo { calls ->
                open(calls, ref.provider, url, size).use { response ->
                    val target = destination.uploadTarget()
                    listener.onTarget(target)
                    val body = FileBody(response.body.source(), size, limiter, listener) { calls.cancelled }
                    upload = target to body
                    upload(calls, target, name, body)
                }
            }
        } catch (e: TransferException) {
            e.failure
        }
        // From here on the body, not the way out of the block above, says what may have arrived.
        val (target, body) = upload?.takeIf { it.second.sentLast }
            ?: return RelayResult.Failed(failure ?: Failure.DESTINATION_REJECTED)
        body.listenerError?.let { throw it }
        // Whatever the upload answered, ask once: only the receipt decides.
        return try {
            RelayResult.Received(destination.receipt(target, size))
        } catch (e: TransferException) {
            RelayResult.Uncertain(failure ?: e.failure)
        }
    }

    /** Null when 1fichier answered with its documented success. */
    private suspend fun upload(calls: Calls, target: UploadTarget, name: String, body: FileBody): Failure? {
        val failure = try {
            calls.track(destination.uploadCall(target, name, body)).execute().use { response ->
                if (body.sentLast && destination.accepted(target, response)) null else Failure.DESTINATION_REJECTED
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            body.failure ?: failureOf(e)
        }
        body.listenerError?.let { throw it }
        return failure
    }

    /** Opens the signed link and checks, before anything is uploaded, that it is the reviewed file. */
    private fun open(calls: Calls, provider: Provider, link: HttpUrl, size: Long): Response {
        // No authorize step: this client has no credential to leak.
        val client = factory.client({ factory.policy.download(provider, it) })
        var url = link
        for (redirects in 0..MAX_REDIRECTS) {
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
            val response = calls.track(client.newCall(request)).execute()
            if (response.code in 300..399) {
                val next = response.header("Location")?.let(url::resolve)
                response.close()
                if (next == null || next.scheme != url.scheme || next.host != url.host || next.port != url.port) break
                url = next
                continue
            }
            val length = response.header("Content-Length")?.toLongOrNull()
            val problem = when {
                // An expired or refused link, or a broken server: a new start asks for a fresh one.
                response.code in LINK_GONE || response.code >= 500 -> Failure.SOURCE_FAILED
                response.code != 200 || response.header("Content-Encoding") != null || length == null -> Failure.UNSUPPORTED_SOURCE
                length != size -> Failure.SIZE_CHANGED
                else -> return response
            }
            response.close()
            throw TransferException(problem)
        }
        throw TransferException(Failure.REDIRECT_REJECTED)
    }
}

private const val MAX_REDIRECTS = 3
private val LINK_GONE = setOf(401, 403, 404, 410)
