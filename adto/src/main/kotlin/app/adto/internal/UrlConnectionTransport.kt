package app.adto.internal

import android.net.TrafficStats
import app.adto.core.AdtoDevice
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** The real network, through the client that Android has. Follows no redirect and keeps no cache. */
internal class UrlConnectionTransport(
    /** Daemons of our own, which end when idle. A connection that hangs must not hold one of the app's threads. */
    private val threads: ExecutorService = Executors.newCachedThreadPool(AdtoDevice.DaemonThreadFactory()),
) : HttpTransport {
    override suspend fun send(request: HttpRequest, permit: SendPermit?): HttpResponse? {
        val end = withTimeoutOrNull(request.timeoutMs) {
            suspendCancellableCoroutine { waiting ->
                val exchange = Exchange(request, permit, waiting)
                try {
                    threads.execute(exchange)
                } catch (e: Throwable) {
                    // The phone has no thread left.
                    waiting.resume(Result.failure(transportException(e)))
                }
                // Closing a connection can write to it, which Android forbids on the main thread.
                waiting.invokeOnCancellation { runCatching { threads.execute(exchange::stop) } }
            }
        }
        // Whatever became of the connection: the caller has nothing left to do.
        if (permit?.isRevoked == true) return null
        return (end ?: throw TransportException(TransportFailure.TIMEOUT)).getOrThrow()
    }

    private class Exchange(
        private val request: HttpRequest,
        private val permit: SendPermit?,
        private val waiting: CancellableContinuation<Result<HttpResponse?>>,
    ) : Runnable {
        private val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.timeoutMs)

        @Volatile
        private var connection: HttpURLConnection? = null

        override fun run() = waiting.resume(
            try {
                // An app that looks for sockets without a name must not find ours.
                TrafficStats.setThreadStatsTag(TRAFFIC_TAG)
                Result.success(exchange())
            } catch (e: Throwable) {
                Result.failure(transportException(e))
            } finally {
                TrafficStats.clearThreadStatsTag()
            },
        )

        /** Ends the wait for the network in [run]. */
        fun stop() {
            connection?.disconnect()
        }

        private fun exchange(): HttpResponse? {
            val connection = URL(request.url).openConnection() as HttpURLConnection
            this.connection = connection
            // Each is for one step only. The time for all of them is kept by `send`, which then calls `stop`.
            val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
            connection.connectTimeout = left
            connection.readTimeout = left
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = request.method
            for ((name, value) in request.headers) connection.setRequestProperty(name, value)
            // Android would ask for it by itself and unpack it; other systems do not.
            connection.setRequestProperty("Accept-Encoding", "gzip")
            // No setFixedLengthStreamingMode: with it, the text of a 401 is lost, and Android's `connect` sends the headers.
            connection.doOutput = request.body != null
            // The caller may have gone while this waited for its thread.
            if (!waiting.isActive || permit?.isRevoked == true) return null
            try {
                // This can take as long as the whole call, and sends nothing of the request yet.
                connection.connect()
                if (!waiting.isActive || permit != null && !permit.begin()) {
                    connection.disconnect()
                    return null
                }
                request.body?.let { body -> connection.outputStream.use { it.write(body) } }
                val status = connection.responseCode
                val headers = headersOf(connection)
                val stream = if (status >= 400) connection.errorStream else connection.inputStream
                return HttpResponse(status, headers, stream?.use { read(it, headers["content-encoding"]) } ?: ByteArray(0))
            } catch (e: Throwable) {
                // A broken connection must not be used again.
                connection.disconnect()
                throw e
            }
        }

        private fun headersOf(connection: HttpURLConnection): Map<String, String> = buildMap {
            // The status line is in there too, without a name.
            for ((name: String?, values) in connection.headerFields) {
                if (name != null) put(name.lowercase(Locale.ROOT), values.joinToString(", "))
            }
        }

        private fun read(stream: InputStream, encoding: String?): ByteArray {
            // The header of an empty answer can still say "gzip".
            val first = stream.read()
            if (first < 0) return ByteArray(0)
            val whole = SequenceInputStream(byteArrayOf(first.toByte()).inputStream(), stream)
            val plain = if (encoding.equals("gzip", ignoreCase = true)) GZIPInputStream(whole) else whole
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val count = plain.read(buffer)
                if (count < 0) return bytes.toByteArray()
                bytes.write(buffer, 0, count)
                // While bytes keep coming, `stop` may not get its turn to close the connection.
                if (!waiting.isActive) throw IOException("nobody waits for the answer any more")
                // No answer of the server is near this size.
                if (bytes.size() > MAX_ANSWER) throw IOException("the answer is too long")
            }
        }
    }

    private companion object {
        /** "AdTo" in ASCII. */
        const val TRAFFIC_TAG = 0x4164546F

        const val MAX_ANSWER = 8 * 1024 * 1024
    }
}
