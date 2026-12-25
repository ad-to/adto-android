package app.adto.internal

import android.net.TrafficStats
import app.adto.testing.FakeTransport.Companion.httpDate
import app.adto.testing.Harness
import app.adto.testing.LocalServer
import app.adto.testing.LocalServer.Companion.answer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real transport against a server on this computer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UrlConnectionTransportTest {
    private val transport = UrlConnectionTransport()
    private var server: LocalServer? = null

    @After
    fun close() {
        server?.close()
    }

    private fun serve(respond: (LocalServer.Received, OutputStream) -> Unit) = LocalServer(respond).also { server = it }

    private fun request(url: String, body: String? = null, timeoutMs: Long = 10_000, headers: List<Pair<String, String>> = emptyList()) =
        HttpRequest(if (body == null) "GET" else "POST", url, headers, body?.toByteArray(), timeoutMs)

    private fun send(request: HttpRequest, permit: SendPermit? = null) = runBlocking { transport.send(request, permit) }

    private fun failure(request: HttpRequest) = runCatching { send(request) }.exceptionOrNull() as TransportException

    private fun waitFor(what: String, done: () -> Boolean) {
        val giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!done()) {
            assertTrue(what, System.nanoTime() < giveUp)
            Thread.sleep(5)
        }
    }

    @Test
    fun `sends the request as it is and returns the answer`() {
        val server = serve { _, out -> out.answer(201, "{\"é\":1}".toByteArray(), "X-Request-Id: r-1", "X-Two: a", "X-Two: b") }
        val permit = SendPermit()
        val answer = send(
            request("${server.url}/api/v1/links?a=b%20c", body = "{\"slug\":\"é\"}", headers = listOf("User-Agent" to "adto", "Authorization" to "Bearer k")),
            permit,
        )!!
        val received = server.received.single()
        assertEquals("POST /api/v1/links?a=b%20c HTTP/1.1", received.line)
        assertEquals("{\"slug\":\"é\"}", received.body)
        assertEquals("adto", received.headers["user-agent"])
        assertEquals("Bearer k", received.headers["authorization"])
        assertEquals(201, answer.status)
        assertEquals("{\"é\":1}", answer.text())
        assertEquals("r-1", answer.headers["x-request-id"])
        assertEquals(setOf("a", "b"), answer.headers["x-two"]?.split(", ")?.toSet())
        assertTrue("the permit is used up", !permit.isOpen && !permit.begin())
    }

    @Test
    fun `an opt-out while the phone still connects stops the request`() {
        // Its queue of new connections is full, so a new one waits, as on a bad network.
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val address = InetSocketAddress("127.0.0.1", server.localPort)
            val fillers = generateSequence {
                Socket().takeIf { socket -> runCatching { socket.connect(address, 300) }.onFailure { socket.close() }.isSuccess }
            }.take(100).toList()
            assertTrue("the queue is never full", fillers.size < 100)
            val permits = listOf(SendPermit(), SendPermit())
            val requests = listOf(request("http://127.0.0.1:${server.localPort}/get"), request("http://127.0.0.1:${server.localPort}/post", body = "{}"))
            val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val calls = requests.zip(permits) { request, permit -> background.async { transport.send(request, permit) } }
            Thread.sleep(300)
            assertTrue("still connecting", permits.all { it.isOpen } && calls.none { it.isCompleted })

            permits.forEach { it.revoke() }
            // Only now the network lets them through.
            fillers.forEach { it.close() }
            val received = CopyOnWriteArrayList<String>()
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        server.accept().use { connection ->
                            connection.soTimeout = 2000
                            runCatching { connection.getInputStream().bufferedReader().readLine() }.getOrNull()?.let { received += it }
                        }
                    }
                }
            }
            runBlocking { withTimeout(10_000) { calls.forEach { assertNull(it.await()) } } }
            assertEquals(emptyList<String>(), received)
        }
    }

    @Test
    fun `a connection that was kept for the next request is closed when an opt-out stops that one`() {
        val before = ProxySelector.getDefault()
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            val rest = CoroutineScope(Dispatchers.IO).async {
                server.accept().use { connection ->
                    connection.soTimeout = 3000
                    val reader = connection.getInputStream().bufferedReader()
                    generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.count()
                    connection.getOutputStream().answer(200)
                    // The end of the connection, or what still came over it.
                    runCatching { reader.readLine() }
                }
            }
            val url = "http://127.0.0.1:${server.localPort}/"
            assertEquals(200, send(request(url))?.status)
            val permit = SendPermit()
            // Asked inside `connect`.
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI): List<Proxy> = listOf(Proxy.NO_PROXY).also { permit.revoke() }
                override fun connectFailed(uri: URI, address: SocketAddress, e: IOException) = Unit
            })
            try {
                assertNull(send(request(url), permit))
            } finally {
                ProxySelector.setDefault(before)
            }
            assertEquals(Result.success(null), runBlocking { withTimeout(10_000) { rest.await() } })
        }
    }

    @Test
    fun `an opt-out before the time is up is no error`() {
        val permit = SendPermit()
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val slow = Executors.newSingleThreadExecutor().apply { execute { Thread.sleep(400) } }
        val call = CoroutineScope(Dispatchers.Default).async {
            UrlConnectionTransport(slow).send(request("http://127.0.0.1:${server.localPort}/", timeoutMs = 200), permit)
        }
        permit.revoke()
        assertNull(runBlocking { withTimeout(5000) { call.await() } })
        slow.shutdown()
        server.close()
    }

    @Test
    fun `connecting sends nothing of the request, also of one without a body`() {
        for (method in listOf("GET", "POST")) {
            ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
                val connection = URL("http://127.0.0.1:${server.localPort}/").openConnection() as HttpURLConnection
                connection.requestMethod = method
                connection.setRequestProperty("Accept-Encoding", "gzip")
                connection.doOutput = method == "POST"
                connection.connect()
                server.accept().use {
                    it.soTimeout = 300
                    assertThrows(SocketTimeoutException::class.java) { it.getInputStream().read() }
                }
                connection.disconnect()
            }
        }
    }

    @Test
    fun `stops at an answer that is far too long`() {
        // Small on its way, 9 MB unpacked.
        val packed = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { zip -> repeat(9) { zip.write(ByteArray(1024 * 1024)) } }
        }.toByteArray()
        val server = serve { _, out -> out.answer(200, packed, "Content-Encoding: gzip") }
        assertEquals(TransportFailure.CONNECTION, failure(request("${server.url}/")).kind)
    }

    @Test
    fun `its sockets carry the SDK's tag, and the thread is given back without it`() {
        val server = serve { _, out -> out.answer(200) }
        val tags = CopyOnWriteArrayList<Int>()
        val own = Executors.newSingleThreadExecutor()
        val before = ProxySelector.getDefault()
        // Asked by the client on the thread that then opens the socket.
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> = listOf(Proxy.NO_PROXY).also { tags += TrafficStats.getThreadStatsTag() }
            override fun connectFailed(uri: URI, address: SocketAddress, e: IOException) = Unit
        })
        try {
            assertEquals(200, runBlocking { UrlConnectionTransport(own).send(request("${server.url}/"), null) }?.status)
        } finally {
            ProxySelector.setDefault(before)
        }
        assertEquals(listOf(0x4164546F), tags)
        assertEquals(-1, own.submit<Int> { TrafficStats.getThreadStatsTag() }.get())
        own.shutdown()
    }

    @Test
    fun `an answer with an error keeps its text`() {
        val server = serve { request, out ->
            val status = request.line.split('/', ' ')[2].toInt()
            if (status == 599) out.answer(500) else out.answer(status, "why $status".toByteArray())
        }
        for (status in listOf(400, 401, 403, 404, 429, 500, 503)) {
            assertEquals("why $status", send(request("${server.url}/$status", body = "{}"))?.text())
        }
        val empty = send(request("${server.url}/599"))!!
        assertEquals(500, empty.status)
        assertEquals("", empty.text())
    }

    @Test
    fun `unpacks gzip, also of an error, and takes an empty answer that says gzip`() {
        val text = "0123456789".repeat(10_000)
        val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()
        val server = serve { request, out ->
            when {
                "/empty" in request.line -> out.answer(200, ByteArray(0), "Content-Encoding: gzip")
                "/error" in request.line -> out.answer(400, packed, "Content-Encoding: gzip")
                else -> out.answer(200, packed, "Content-Encoding: GZIP")
            }
        }
        assertArrayEquals(text.toByteArray(), send(request("${server.url}/"))?.body)
        assertEquals("gzip", server.received.single().headers["accept-encoding"])
        assertEquals(text, send(request("${server.url}/error"))?.text())
        assertEquals("", send(request("${server.url}/empty"))?.text())
    }

    @Test
    fun `does not follow a redirect`() {
        val server = serve { request, out ->
            if ("/from" in request.line) out.answer(302, "moved".toByteArray(), "Location: /to") else out.answer(200)
        }
        val answer = send(request("${server.url}/from"))!!
        assertEquals(302, answer.status)
        assertEquals("/to", answer.headers["location"])
        assertEquals(1, server.received.size)
    }

    @Test
    fun `a revoked permit stops the request before anything leaves the phone`() {
        val server = serve { _, out -> out.answer(200) }
        val permit = SendPermit().apply { revoke() }
        assertNull(send(request("${server.url}/", body = "{}"), permit))
        assertEquals(0, server.connections)
        assertEquals("the next one goes", 200, send(request("${server.url}/"))?.status)
    }

    @Test
    fun `the time limit is for the whole call`() {
        val release = CountDownLatch(1)
        val server = serve { request, out ->
            if ("/drip" in request.line) {
                // Each byte is in time for a limit on one read alone.
                // So long that Java does not try to read the rest before it closes.
                out.write("HTTP/1.1 200 OK\r\nContent-Length: 10000000\r\n\r\n".toByteArray())
                repeat(1000) {
                    out.write('x'.code)
                    out.flush()
                    Thread.sleep(50)
                }
            } else {
                release.await()
            }
        }
        for (path in listOf("/silent", "/drip")) {
            val began = System.nanoTime()
            val error = failure(request("${server.url}$path", timeoutMs = 300))
            val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
            assertEquals(path, TransportFailure.TIMEOUT, error.kind)
            assertTrue("$path took $tookMs ms", tookMs in 250..2000)
        }
        release.countDown()
        waitFor("the connections are closed") { server.ended.size == 2 }
    }

    @Test
    fun `a cancelled request closes its connection, and its caller does not wait`() {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = serve { _, out ->
            arrived.countDown()
            // Until the client is gone: then writing fails.
            while (release.count > 0) {
                out.write("HTTP/1.1 200 OK\r\n".toByteArray())
                out.flush()
                Thread.sleep(20)
            }
        }
        runBlocking {
            val call = CoroutineScope(SupervisorJob() + Dispatchers.Default).async { transport.send(request("${server.url}/"), null) }
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            withTimeout(2000) { call.cancelAndJoin() }
        }
        waitFor("the connection is closed") { server.ended.size == 1 }
        release.countDown()
    }

    @Test
    fun `a request cancelled before its turn is never sent, and leaves its permit alone`() {
        val server = serve { _, out -> out.answer(200) }
        val one = Executors.newSingleThreadExecutor()
        val busy = CountDownLatch(1)
        one.execute { busy.await() }
        val permit = SendPermit()
        runBlocking {
            val call = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).async { UrlConnectionTransport(one).send(request("${server.url}/"), permit) }
            call.cancelAndJoin()
        }
        busy.countDown()
        one.shutdown()
        assertTrue(one.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(0, server.connections)
        assertTrue(permit.isOpen)
    }

    @Test
    fun `says why there was no answer`() {
        val nobody = ServerSocket(0).use { it.localPort }
        assertEquals("nobody there", TransportFailure.CONNECTION, failure(request("http://127.0.0.1:$nobody/")).kind)
        val rude = serve { request, out ->
            if ("/half" in request.line) {
                out.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\na\r\nabc".toByteArray())
                out.flush()
            }
            error("hang up")
        }
        assertEquals("no answer", TransportFailure.CONNECTION, failure(request("${rude.url}/none")).kind)
        assertEquals("half an answer", TransportFailure.CONNECTION, failure(request("${rude.url}/half")).kind)
        ServerSocket(0).use { plain ->
            thread(isDaemon = true) {
                plain.accept().getOutputStream().apply { write("no TLS here\r\n\r\n".toByteArray()) }.flush()
            }
            assertEquals("no TLS", TransportFailure.TLS, failure(request("https://127.0.0.1:${plain.localPort}/")).kind)
        }
    }

    @Test
    fun `whatever breaks is a transport error, and does not repeat the key`() {
        val error = failure(request("http://127.0.0.1:1/", headers = listOf("Authorization" to "Bearer secret\nkey")))
        assertEquals("no connection, or it broke", error.message)
        assertEquals(TransportFailure.CONNECTION, failure(request("nonsense")).kind)
        val noThreads = UrlConnectionTransport(Executors.newCachedThreadPool { throw OutOfMemoryError("unable to create native thread") })
        val full = runBlocking { runCatching { noThreads.send(request("http://127.0.0.1:1/"), null) } }.exceptionOrNull()
        assertEquals(TransportFailure.CONNECTION, (full as TransportException).kind)
    }

    @Test
    fun `a phone with a wrong clock corrects it from the text and the date of a 401`() {
        val threeHours = 3 * 3_600_000L
        val harness = Harness()
        val serverNow = harness.clock.wallMs() + threeHours
        val server = serve { request, out ->
            val signedAt = request.headers.getValue("x-adto-timestamp").toLong() * 1000
            val date = arrayOf("Date: ${httpDate(serverNow)}", "X-Request-Id: r-1")
            if (abs(signedAt - serverNow) > 30 * 60_000) {
                out.answer(401, """{"error":{"code":"stale_timestamp","message":"old"}}""".toByteArray(), *date)
            } else {
                out.answer(200, """{"ok":true}""".toByteArray(), *date)
            }
        }
        harness.start(Harness.config().baseUrl(server.url).build())
        // The line of the harness runs when the test says so; this one runs by itself.
        val core = harness.onLine { it }
        val line = object : Line {
            override fun post(failed: (Throwable) -> Unit, command: (Core) -> Unit) = command(core)
            override suspend fun <T> run(block: (Core) -> T) = block(core)
        }
        val client = ApiClient(line, core.config, transport, AndroidClock, SDK_IDENTITY)
        val answer = runBlocking { client.ask(ApiRequest("POST", "/api/v1/links", "Failed", body = { mapOf("slug" to "x") })) }
        assertEquals(200, answer.status)
        assertEquals(2, server.received.size)
        assertEquals(server.received[0].body, server.received[1].body)
        assertEquals(threeHours, core.serverClock.offsetMs)
    }
}
