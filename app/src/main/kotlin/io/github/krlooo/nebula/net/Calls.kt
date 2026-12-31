package io.github.krlooo.nebula.net

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.IOException

/** The calls of one operation, cancelled together. */
internal class Calls {
    private val calls = mutableListOf<Call>()

    @Volatile
    var cancelled = false
        private set

    @Synchronized
    fun track(call: Call): Call {
        calls += call
        if (cancelled) call.cancel()
        return call
    }

    @Synchronized
    fun cancel() {
        cancelled = true
        calls.forEach(Call::cancel)
    }
}

/**
 * Runs blocking OkHttp work on an IO thread. Cancelling the coroutine cancels every tracked call at once,
 * from the cancelling thread. IOExceptions come out as a bare [TransferException].
 */
internal suspend fun <T> cancellableIo(block: suspend (Calls) -> T): T = withContext(Dispatchers.IO) {
    val calls = Calls()
    val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            calls.cancel()
        }
    }
    try {
        block(calls)
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        throw TransferException(failureOf(e))
    } finally {
        watcher.cancel()
    }
}

/** OkHttp may wrap what an interceptor or Dns threw; only our own failure is kept. */
internal fun failureOf(e: IOException): Failure =
    (sequenceOf<Throwable>(e) + e.suppressed + generateSequence(e.cause) { it.cause })
        .filterIsInstance<TransferException>()
        .firstOrNull()?.failure ?: Failure.NETWORK
