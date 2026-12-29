package app.toque.web

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/** Fils de travail tous pris par des connexions lentes : un Stop ne fait pas la queue derrière elles. */
class WebServerTest {
    private val limiter = RateLimiter()
    private val pairing = Pairing(limiter)
    private val hub = EventHub()
    private val router = ApiRouter(FakeBackend(), pairing, limiter, hub)
    private var server: WebServer? = null
    private val clients = ArrayList<Socket>()

    @After fun clean() {
        server?.stop()
        for (c in clients) try { c.close() } catch (_: Throwable) {}
    }

    private fun start(workers: Int, queue: Int): Int {
        val s = WebServer(router, hub, workers = workers, queue = queue) { _, e -> throw AssertionError(e) }
        s.start(0)
        server = s
        return s.port
    }

    private fun connect(port: Int): Socket = Socket().also {
        it.connect(InetSocketAddress("127.0.0.1", port), 2000)
        it.soTimeout = 3000
        clients += it
    }

    /** Envoie une requête et lit le statut. */
    private fun send(sock: Socket, port: Int, method: String, path: String, body: String? = null): Int {
        val b = body ?: ""
        val head = "$method $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n" +
            (if (body != null) "Content-Type: application/json\r\nContent-Length: ${b.toByteArray().size}\r\n" else "") + "\r\n"
        sock.getOutputStream().write((head + b).toByteArray())
        val r = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
        return r.readLine().split(" ")[1].toInt()
    }

    @Test fun aStopNeverWaitsBehindSlowConnections() {
        val port = start(workers = 2, queue = 24)
        connect(port); connect(port)                  // les deux fils de travail attendent un en-tête (10 s)
        Thread.sleep(150)
        val t0 = System.currentTimeMillis()
        // non appairé : 401, mais **servi** tout de suite, pas mis en file derrière les connexions lentes
        assertEquals(401, send(connect(port), port, "POST", "/api/control", "{\"action\":\"stop\"}"))
        assertTrue("servi sans attendre les connexions lentes", System.currentTimeMillis() - t0 < 1500)
    }

    @Test fun anOrdinaryRequestIsQueuedNotRefused() {
        val port = start(workers = 1, queue = 24)
        val slow = connect(port)                      // occupe le seul fil…
        Thread.sleep(150)
        val page = connect(port).apply { soTimeout = 15_000 }
        page.getOutputStream().write("GET /api/info HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n".toByteArray())
        Thread.sleep(150)
        slow.close()                                  // … puis le libère
        val r = BufferedReader(InputStreamReader(page.getInputStream(), Charsets.UTF_8))
        assertEquals("trié puis mis en file, pas refusé", 200, r.readLine().split(" ")[1].toInt())
    }

    @Test fun aSilentClientIsClosedByTheTriage() {
        val port = start(workers = 1, queue = 24)
        connect(port)
        Thread.sleep(150)
        val mute = connect(port)
        val t0 = System.currentTimeMillis()
        assertEquals("fermé, sans réponse", -1, mute.getInputStream().read())
        assertTrue(System.currentTimeMillis() - t0 < WebServer.TRIAGE_MS + 1500)
    }
}
