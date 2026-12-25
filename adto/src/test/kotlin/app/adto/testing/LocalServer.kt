package app.adto.testing

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** An HTTP server on this computer. [respond] writes the answer; the server hangs up when it throws. */
internal class LocalServer(private val respond: (Received, OutputStream) -> Unit) : Closeable {
    class Received(val line: String, val headers: Map<String, String>, val body: String)

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val open = CopyOnWriteArrayList<Socket>()
    val url = "http://127.0.0.1:${socket.localPort}"
    val received = CopyOnWriteArrayList<Received>()

    /** Connections so far, also those that never sent a request. */
    val connections get() = open.size

    /** Those that are over. */
    val ended = CopyOnWriteArrayList<Socket>()

    init {
        thread(isDaemon = true) {
            try {
                while (true) socket.accept().also { open += it }.let { thread(isDaemon = true) { serve(it) } }
            } catch (_: SocketException) {
                // Closed.
            }
        }
    }

    private fun serve(connection: Socket) {
        try {
            val input = connection.getInputStream().buffered()
            while (true) {
                val request = read(input) ?: break
                received += request
                respond(request, connection.getOutputStream())
                connection.getOutputStream().flush()
            }
        } catch (_: Exception) {
            // The other side went away, or the test hangs up.
        }
        connection.close()
        ended += connection
    }

    private fun read(input: InputStream): Received? {
        fun line() = buildString {
            while (true) {
                val c = input.read()
                if (c < 0 || c == '\n'.code) break
                if (c != '\r'.code) append(c.toChar())
            }
        }
        val first = line().ifEmpty { return null }
        val headers = generateSequence { line().ifEmpty { null } }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
        var got = 0
        while (got < body.size) got += input.read(body, got, body.size - got).also { check(it > 0) }
        return Received(first, headers, body.toString(Charsets.UTF_8))
    }

    override fun close() {
        socket.close()
        open.forEach { it.close() }
    }

    companion object {
        fun OutputStream.answer(status: Int, body: ByteArray = ByteArray(0), vararg headers: String) {
            val head = listOf("HTTP/1.1 $status Status", "Content-Length: ${body.size}") + headers
            write(head.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())
            write(body)
        }
    }
}
