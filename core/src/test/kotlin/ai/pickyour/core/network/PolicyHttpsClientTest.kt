package ai.pickyour.core.network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir

/**
 * Negative and positive transport checks against real local TLS servers (#89).
 * Certificates are generated per run with the JDK's keytool; nothing is committed or fetched.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PolicyHttpsClientTest {
    private val storePassword = UUID.randomUUID().toString().toCharArray()
    private lateinit var localhostIdentity: KeyStore
    private lateinit var otherNameIdentity: KeyStore
    private val servers = mutableListOf<HttpServer>()
    private val executors = mutableListOf<ExecutorService>()
    private val closeables = mutableListOf<AutoCloseable>()

    @BeforeAll fun generateIdentities(@TempDir directory: Path) {
        localhostIdentity = identity(directory, "localhost", "dns:localhost")
        otherNameIdentity = identity(directory, "other", "dns:not-localhost.example")
    }

    @AfterEach fun stopServers() {
        servers.forEach { it.stop(0) }
        closeables.forEach { runCatching { it.close() } }
        executors.forEach { it.shutdownNow() }
        servers.clear()
        closeables.clear()
        executors.clear()
    }

    private fun identity(directory: Path, alias: String, san: String): KeyStore {
        val file = directory.resolve("$alias.p12")
        val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
        val process = ProcessBuilder(
            keytool, "-genkeypair", "-alias", alias, "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA",
            "-dname", "CN=$alias", "-ext", "SAN=$san", "-validity", "2", "-storetype", "PKCS12",
            "-keystore", file.toString(), "-storepass", String(storePassword), "-keypass", String(storePassword),
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0, "keytool failed")
        return KeyStore.getInstance("PKCS12").apply { Files.newInputStream(file).use { load(it, storePassword) } }
    }

    /** Trust exactly the generated certificate: narrower than the system store, never a bypass. */
    private fun trusting(identity: KeyStore): KeyStore {
        val anchors = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        val alias = identity.aliases().nextElement()
        anchors.setCertificateEntry(alias, identity.getCertificate(alias))
        return anchors
    }

    /** A raw listener that runs [script] on each accepted socket, for servers HttpsServer cannot imitate. */
    private fun raw(socket: ServerSocket, script: (Socket) -> Unit): Int {
        val executor = Executors.newCachedThreadPool()
        executors += executor
        closeables += socket
        executor.execute {
            while (!socket.isClosed) {
                val accepted = try { socket.accept() } catch (_: IOException) { return@execute }
                executor.execute { accepted.use { runCatching { script(it) } } }
            }
        }
        return socket.localPort
    }

    private fun drip(output: OutputStream, bytes: ByteArray, everyMillis: Long) {
        for (byte in bytes) {
            output.write(byte.toInt())
            output.flush()
            Thread.sleep(everyMillis)
        }
    }

    private class Served(val port: Int, val hits: AtomicInteger)

    private fun https(identity: KeyStore, handler: (HttpExchange, Int) -> Unit): Served {
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(identity, storePassword) }
        val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        val server = HttpsServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.httpsConfigurator = HttpsConfigurator(context)
        return serve(server, handler)
    }

    private fun plain(handler: (HttpExchange, Int) -> Unit): Served =
        serve(HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0), handler)

    private fun serve(server: HttpServer, handler: (HttpExchange, Int) -> Unit): Served {
        val hits = AtomicInteger()
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use { handler(it, hits.incrementAndGet()) }
        }
        server.start()
        servers += server
        executors += executor
        return Served(server.address.port, hits)
    }

    private fun respond(exchange: HttpExchange, status: Int, body: ByteArray = ByteArray(0), location: String? = null) {
        location?.let { exchange.responseHeaders.add("Location", it) }
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) exchange.responseBody.write(body)
    }

    private fun client(
        vararg ports: Int,
        trust: KeyStore? = trusting(localhostIdentity),
        timeouts: TransportTimeouts = TransportTimeouts(2_000, 2_000, 5_000),
        maxBytes: Int = 1024,
        maxRedirects: Int = 3,
        crossOrigin: Boolean = false,
    ): PolicyHttpsClient {
        val endpoints = EndpointPolicy(ports.map { HttpsOrigin.of("localhost", it) }.toSet())
        return PolicyHttpsClient(endpoints, timeouts, maxBytes, maxRedirects, crossOrigin, trust, System::nanoTime)
    }

    @Test fun `trusted certificate for the requested name succeeds with a bounded body`() {
        val server = https(localhostIdentity) { exchange, _ -> respond(exchange, 200, """{"ok":true}""".toByteArray()) }
        val result = client(server.port).get("https://localhost:${server.port}/v1/builds?token=private") as TransportResult.Success
        assertEquals(200, result.response.status)
        assertEquals("application/json", result.response.contentType)
        assertArrayEquals("""{"ok":true}""".toByteArray(), result.response.body())
        assertFalse(result.toString().contains("private") || result.toString().contains("ok"))
    }

    @Test fun `an untrusted self-signed certificate fails closed under the platform trust store`() {
        val server = https(localhostIdentity) { exchange, _ -> respond(exchange, 200, "reached".toByteArray()) }
        val endpoints = EndpointPolicy(setOf(HttpsOrigin.of("localhost", server.port)))
        val result = PolicyHttpsClient(endpoints).get("https://localhost:${server.port}/")
        assertEquals(TransportResult.Failed(TransportFailure.TLS_REJECTED), result)
        assertEquals(0, server.hits.get())
    }

    @Test fun `a trusted certificate for another name fails hostname verification`() {
        val server = https(otherNameIdentity) { exchange, _ -> respond(exchange, 200, "reached".toByteArray()) }
        val result = client(server.port, trust = trusting(otherNameIdentity)).get("https://localhost:${server.port}/")
        assertEquals(TransportResult.Failed(TransportFailure.TLS_REJECTED), result)
        assertEquals(0, server.hits.get())
    }

    @Test fun `cleartext is refused before any connection is opened`() {
        val server = plain { exchange, _ -> respond(exchange, 200, "reached".toByteArray()) }
        val result = client(server.port).get("http://localhost:${server.port}/")
        assertEquals(TransportResult.Failed(TransportFailure.ENDPOINT_REJECTED, EndpointRejection.CLEARTEXT_OR_UNSUPPORTED_SCHEME), result)
        assertEquals(0, server.hits.get())
    }

    @Test fun `hostile urls never reach the network`() {
        val server = https(localhostIdentity) { exchange, _ -> respond(exchange, 200) }
        val port = server.port
        listOf(
            "https://user:secret@localhost:$port/", "https://localhost:$port@attacker.test/", "https://127.0.0.1:$port/",
            "https://localhost:$port/#frag", "https://localhost:${port + 1}/", "https://localhost:$port/a/../../b",
            "https://localhost:$port\\@attacker.test/", "file:///etc/hosts",
        ).forEach {
            val result = client(port).get(it) as TransportResult.Failed
            assertEquals(TransportFailure.ENDPOINT_REJECTED, result.failure, it)
            assertFalse(result.toString().contains("secret"))
        }
        assertEquals(0, server.hits.get())
    }

    @Test fun `same origin redirects are followed one hop at a time`() {
        val server = https(localhostIdentity) { exchange, _ ->
            when (exchange.requestURI.path) {
                "/start" -> respond(exchange, 302, location = "/middle")
                "/middle" -> respond(exchange, 308, location = "end?x=1")
                else -> respond(exchange, 200, exchange.requestURI.toString().toByteArray())
            }
        }
        val result = client(server.port).get("https://localhost:${server.port}/start") as TransportResult.Success
        assertEquals("/end?x=1", String(result.response.body()))
        assertEquals(3, server.hits.get())
    }

    @Test fun `redirect downgrade to cleartext is refused and the cleartext server is never contacted`() {
        val cleartext = plain { exchange, _ -> respond(exchange, 200, "leaked".toByteArray()) }
        val server = https(localhostIdentity) { exchange, _ -> respond(exchange, 302, location = "http://localhost:${cleartext.port}/") }
        val result = client(server.port, cleartext.port).get("https://localhost:${server.port}/")
        assertEquals(TransportResult.Failed(TransportFailure.REDIRECT_REFUSED, redirectRejection = RedirectRejection.DISALLOWED_TARGET), result)
        assertEquals(0, cleartext.hits.get())
    }

    @Test fun `redirects to unlisted or other allowlisted origins are refused`() {
        val other = https(localhostIdentity) { exchange, _ -> respond(exchange, 200, "other".toByteArray()) }
        val server = https(localhostIdentity) { exchange, _ ->
            respond(exchange, 302, location = if (exchange.requestURI.path == "/unlisted") "https://attacker.test/" else "https://localhost:${other.port}/")
        }
        assertEquals(RedirectRejection.DISALLOWED_TARGET,
            (client(server.port).get("https://localhost:${server.port}/unlisted") as TransportResult.Failed).redirectRejection)
        assertEquals(RedirectRejection.CROSS_ORIGIN,
            (client(server.port, other.port).get("https://localhost:${server.port}/cross") as TransportResult.Failed).redirectRejection)
        assertEquals(0, other.hits.get())
        val followed = client(server.port, other.port, crossOrigin = true).get("https://localhost:${server.port}/cross") as TransportResult.Success
        assertEquals("other", String(followed.response.body()))
    }

    @Test fun `every redirect hop is checked against the client's own allowlist`() {
        val other = https(localhostIdentity) { exchange, _ -> respond(exchange, 200, "other".toByteArray()) }
        val server = https(localhostIdentity) { exchange, _ -> respond(exchange, 302, location = "https://localhost:${other.port}/") }
        // Cross-origin hops are allowed, but the target is not on this client's allowlist.
        val result = client(server.port, crossOrigin = true).get("https://localhost:${server.port}/")
        assertEquals(TransportResult.Failed(TransportFailure.REDIRECT_REFUSED, redirectRejection = RedirectRejection.DISALLOWED_TARGET), result)
        assertEquals(0, other.hits.get())
    }

    @Test fun `redirect loops stop at the configured bound`() {
        val server = https(localhostIdentity) { exchange, hit -> respond(exchange, 302, location = "/loop/$hit") }
        val result = client(server.port, maxRedirects = 2).get("https://localhost:${server.port}/loop")
        assertEquals(TransportResult.Failed(TransportFailure.REDIRECT_REFUSED, redirectRejection = RedirectRejection.TOO_MANY_REDIRECTS), result)
        assertEquals(3, server.hits.get())
    }

    @Test fun `a stalled server times out instead of hanging`() {
        val server = https(localhostIdentity) { exchange, _ ->
            try { Thread.sleep(3_000) } catch (_: InterruptedException) { return@https }
            respond(exchange, 200)
        }
        val started = System.nanoTime()
        val result = client(server.port, timeouts = TransportTimeouts(1_000, 300, 1_000)).get("https://localhost:${server.port}/")
        assertEquals(TransportResult.Failed(TransportFailure.TIMEOUT), result)
        assertTrue(System.nanoTime() - started < 2_500_000_000L)
    }

    @Test fun `a server dripping header bytes cannot outlast the whole-request deadline`() {
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(localhostIdentity, storePassword) }
        val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        val listener = context.serverSocketFactory.createServerSocket(0, 50, InetAddress.getLoopbackAddress()) as SSLServerSocket
        val port = raw(listener) { socket ->
            socket.getInputStream().read(ByteArray(1024))
            val output = socket.getOutputStream()
            output.write("HTTP/1.1 200 OK\r\n".toByteArray())
            output.flush()
            // Each byte lands inside the 500 ms read timeout, so only the 1 s total can end this.
            drip(output, "X-Slow: ${"a".repeat(200)}\r\n".toByteArray(), 200)
        }
        val started = System.nanoTime()
        val result = client(port, timeouts = TransportTimeouts(1_000, 500, 1_000)).get("https://localhost:$port/")
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000
        assertEquals(TransportResult.Failed(TransportFailure.TIMEOUT), result)
        assertTrue(elapsedMillis < 1_600, "took $elapsedMillis ms on a 1,000 ms deadline")
    }

    @Test fun `a server dripping a tls handshake cannot outlast the whole-request deadline`() {
        val listener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port = raw(listener) { socket ->
            socket.getInputStream().read(ByteArray(1024))
            // A handshake record header that promises 16 KiB, then its body one byte at a time.
            val output = socket.getOutputStream()
            output.write(byteArrayOf(0x16, 0x03, 0x03, 0x40, 0x00))
            output.flush()
            drip(output, ByteArray(200), 200)
        }
        val started = System.nanoTime()
        val result = client(port, timeouts = TransportTimeouts(1_000, 500, 1_000)).get("https://localhost:$port/")
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000
        assertEquals(TransportResult.Failed(TransportFailure.TIMEOUT), result)
        assertTrue(elapsedMillis < 1_600, "took $elapsedMillis ms on a 1,000 ms deadline")
    }

    @Test fun `trust anchors must hold at least one certificate`() {
        val empty = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        val endpoints = EndpointPolicy(setOf(HttpsOrigin.of("localhost", 443)))
        assertThrows(IllegalArgumentException::class.java) {
            PolicyHttpsClient(endpoints, TransportTimeouts(), 1024, 3, false, empty, System::nanoTime)
        }
    }

    @Test fun `declared and streamed oversized responses are refused`() {
        val server = https(localhostIdentity) { exchange, _ ->
            if (exchange.requestURI.path == "/declared") {
                respond(exchange, 200, ByteArray(2048))
            } else {
                exchange.sendResponseHeaders(200, 0) // chunked: no declared length
                repeat(4) { exchange.responseBody.write(ByteArray(512)) }
            }
        }
        listOf("/declared", "/streamed").forEach {
            assertEquals(TransportResult.Failed(TransportFailure.RESPONSE_TOO_LARGE), client(server.port).get("https://localhost:${server.port}$it"), it)
        }
    }

    @Test fun `a fixed-length body cut short by a clean close fails like a truncated chunked body`() {
        val server = https(localhostIdentity) { exchange, _ ->
            exchange.sendResponseHeaders(200, 100) // declares 100 bytes
            exchange.responseBody.write(ByteArray(10))
            exchange.responseBody.flush()
            // Ending the exchange early closes the connection, so the client sees end of stream after 10 bytes.
            throw java.io.IOException("abort after short body")
        }
        assertEquals(TransportResult.Failed(TransportFailure.IO), client(server.port).get("https://localhost:${server.port}/"))
    }

    @Test fun `error statuses return a bounded body without exception text`() {
        val server = https(localhostIdentity) { exchange, _ -> respond(exchange, 503, "busy".toByteArray()) }
        val result = client(server.port).get("https://localhost:${server.port}/") as TransportResult.Success
        assertEquals(503, result.response.status)
        assertEquals("busy", String(result.response.body()))
    }

    @Test fun `timeouts and bounds are validated`() {
        listOf({ TransportTimeouts(0, 1, 1) }, { TransportTimeouts(1, 0, 1) }, { TransportTimeouts(10, 10, 5) },
            { TransportTimeouts(120_001, 1, 300_000) }, { TransportTimeouts(1, 1, 300_001) }).forEach {
            assertThrows(IllegalArgumentException::class.java) { it() }
        }
        val endpoints = EndpointPolicy(emptySet())
        listOf(0, (64 shl 20) + 1).forEach {
            assertThrows(IllegalArgumentException::class.java) { PolicyHttpsClient(endpoints, TransportTimeouts(), it) }
        }
    }
}
