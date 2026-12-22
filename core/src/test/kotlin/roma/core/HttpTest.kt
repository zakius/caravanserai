package roma.core

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HttpTest {
    private val text = "kimi no na wa ".repeat(10_000)
    private val sent = AtomicInteger()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            var body = (if (ex.requestURI.path == "/short") "hello" else text).toByteArray()
            if (ex.requestHeaders.getFirst("Accept-Encoding") == "gzip") {
                val packed = ByteArrayOutputStream()
                GZIPOutputStream(packed).use { it.write(body) }
                body = packed.toByteArray()
                ex.responseHeaders.add("Content-Encoding", "gzip")
            }
            sent.set(body.size)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        createContext("/empty") { ex ->
            ex.responseHeaders.add("Content-Encoding", "gzip")
            ex.sendResponseHeaders(204, -1)
            ex.close()
        }
        createContext("/length") { ex ->
            ex.responseHeaders.add("Content-Length", "8388608")
            ex.sendResponseHeaders(200, -1)
            ex.close()
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}/"

    @AfterTest fun stop() = server.stop(0)

    @Test fun asksForGzipAndUnpacksIt() {
        assertEquals(text, httpText(url))
        assertTrue(sent.get() in 1..text.length / 10, "sent ${sent.get()} bytes for ${text.length}")
    }

    @Test fun limitCountsUnpackedBytes() {
        assertFailsWith<ResponseTooLargeException> { httpCall(url, maxBytes = text.length - 1) }
        assertEquals(text, httpCall(url, maxBytes = text.length).second)
        assertEquals("hello", httpCall(url + "short", maxBytes = 5).second)
    }

    @Test fun answersWithoutABody() = runBlocking {
        assertEquals("", http(url + "empty").text())
        // Longer than the 4 MiB limit on a body, which a HEAD answer doesn't have.
        assertEquals("8388608", http(url + "length", method = "HEAD").header("Content-Length"))
    }
}
