package me.azraftaohid.miniclient.protocol

import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response

/**
 * Sends the request, and returns what [read] makes of the response.
 *
 * [read] runs on one of OkHttp's threads and may block. Cancelling the coroutine closes the connection,
 * which also ends a blocked read (`INV-24`). The response is always closed.
 */
internal suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

        // After a cancellation, the result is ignored.
        override fun onResponse(call: Call, response: Response) =
            continuation.resumeWith(runCatching { response.use(read) })
    })
}

/**
 * Like [await], but [read] can suspend, and it has always ended when this returns. So after a cancellation too, nothing
 * goes on writing what [read] was writing.
 */
internal suspend fun <T> Call.awaitToEnd(read: suspend (Response) -> T): T = coroutineScope {
    val reading = async(Dispatchers.IO) {
        try {
            execute().use { read(it) }
        } catch (e: IOException) {
            // A cancellation also closes the connection, and must not look like a lost one.
            ensureActive()
            throw e
        }
    }
    try {
        reading.await()
    } catch (e: CancellationException) {
        // This ends a blocked read. The scope waits until it has ended.
        this@awaitToEnd.cancel()
        throw e
    }
}
