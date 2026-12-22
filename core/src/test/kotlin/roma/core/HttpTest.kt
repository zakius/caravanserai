package roma.core

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HttpTest {
    private val text = "kimi no na wa ".repeat(10_000)
    private var sent = 0
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            var body = text.toByteArray()
            if (ex.requestHeaders.getFirst("Accept-Encoding") == "gzip") {
                val packed = ByteArrayOutputStream()
                GZIPOutputStream(packed).use { it.write(body) }
                body = packed.toByteArray()
                ex.responseHeaders.add("Content-Encoding", "gzip")
            }
            sent = body.size
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}/"

    @AfterTest fun stop() = server.stop(0)

    @Test fun asksForGzipAndUnpacksIt() {
        assertEquals(text, httpText(url))
        assert(sent < text.length / 10) { "sent $sent bytes for ${text.length}" }
    }

    @Test fun limitCountsUnpackedBytes() {
        assertFailsWith<ResponseTooLargeException> { httpCall(url, maxBytes = text.length - 1) }
        assertEquals(text, httpCall(url, maxBytes = text.length).second)
    }
}
