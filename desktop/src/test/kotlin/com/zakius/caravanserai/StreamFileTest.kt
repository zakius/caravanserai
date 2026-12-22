package com.zakius.caravanserai

import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamFileTest {
    private fun resource(name: String) = javaClass.getResource("/$name")!!.readBytes()

    private fun cached(id: String, bytes: ByteArray): StreamFile {
        StreamFile.dir.mkdirs()
        File(StreamFile.dir, id).writeBytes(bytes)
        File(StreamFile.dir, "$id.len").writeText("${bytes.size}")
        return StreamFile.of(id)
    }

    private fun packets(d: Demuxer) = generateSequence { d.next() }.map { it.timeUs to it.data.toList() }.toList()

    /** Serves [answer] on localhost as every song's stream while [test] runs. */
    private fun served(answer: (com.sun.net.httpserver.HttpExchange) -> Unit, test: () -> Unit) {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> ex.use(answer) }
        server.start()
        val before = StreamFile.urlOf
        StreamFile.urlOf = { "http://127.0.0.1:${server.address.port}/" }
        try {
            test()
        } finally {
            StreamFile.urlOf = before
            server.stop(0)
        }
    }

    @BeforeTest fun freshCache() {
        Store.cache = kotlin.io.path.createTempDirectory("stream-file").toFile()
        StreamFile.clear()
    }

    /** An ordinary .m4a holds the same packets at the same times as its fragmented copy. */
    @Test fun ordinaryM4aReadsAsFragmented() {
        val plain = demuxer(cached("plain", resource("tone.m4a")))!!
        val fragmented = demuxer(cached("fragmented", resource("tone-fragmented.m4a")))!!
        val expected = packets(fragmented)
        assertTrue(expected.size > 40)
        assertEquals(expected, packets(plain))
        plain.seek(500)
        val at = plain.next()!!.timeUs
        assertTrue(at in 450_000..500_000, "seek went to $at")
    }

    /** A connection lost in the middle of a packet, and still gone on the next try, costs nothing: reading goes on where it stopped. */
    @Test fun lostConnectionLosesNothing() {
        val song = resource("tone-fragmented.m4a")
        val expected = packets(demuxer(cached("whole", song))!!)
        var requests = 0
        var resumedFrom = 0
        served({ ex ->
            val from = ex.requestHeaders.getFirst("Range").removePrefix("bytes=").substringBefore('-').toInt()
            requests++
            resumedFrom = from
            ex.responseHeaders["Content-Range"] = "bytes $from-${song.size - 1}/${song.size}"
            ex.sendResponseHeaders(206, (song.size - from).toLong())
            // The first answer breaks off inside the fourth fragment's first packet, which starts at 3122.
            ex.responseBody.write(song, from, if (requests == 1) 3150 else song.size - from)
        }) {
            val url = StreamFile.urlOf
            var lookups = 0
            StreamFile.urlOf = { id ->
                lookups++
                if (lookups == 2) throw java.net.UnknownHostException()
                url(id)
            }
            assertEquals(expected, packets(demuxer(StreamFile.of("broken"))!!))
            assertEquals(3, lookups)
        }
        assertEquals(2, requests)
        assertEquals(3150, resumedFrom)
    }

    /** A download that the old server answers only after the cache was cleared leaves nothing behind. */
    @Test fun lateAnswerDoesNotRefillClearedCache() {
        served({ ex ->
            StreamFile.clear()
            ex.sendResponseHeaders(200, 100)
            ex.responseBody.write(ByteArray(100))
        }) {
            StreamFile.of("late").fill()
            assertFalse(File(StreamFile.dir, "late").exists())
        }
    }

    /** A server that transcodes knows no length and ignores Range: the first request already brings the whole song. */
    @Test fun transcodedSongDownloadsOnce() {
        var requests = 0
        served({ ex ->
            requests++
            ex.sendResponseHeaders(200, 0) // 0 means chunked, without a length
            ex.responseBody.write(ByteArray(50_000) { 7 })
        }) {
            val f = StreamFile.of("transcoded")
            f.fill(32 * 1024)
            assertTrue(f.complete)
            assertEquals(50_000, f.read(0, ByteArray(60_000), 0, 60_000))
        }
        assertEquals(1, requests)
    }

    /** A download ahead that broke off isn't a downloaded song. */
    @Test fun brokenDownloadIsNotTheWholeSong() {
        val player = QueuePlayer { SilentEngine }
        served({ ex ->
            ex.responseHeaders["Content-Range"] = "bytes 0-999/1000"
            ex.sendResponseHeaders(206, 1000)
            ex.responseBody.write(ByteArray(400))
        }) {
            assertTrue(runCatching { player.precache("cut", -1) }.isFailure)
            assertFalse(player.fullyCached("cut"))
        }
    }

    private object SilentEngine : QueuePlayer.Engine {
        override fun load(id: String?, atMs: Long, play: Boolean, gapless: Boolean) {}
        override fun seek(ms: Long) {}
        override fun play(on: Boolean) {}
        override fun positionMs() = 0L
        override val durationMs = -1L
        override var volume = 1f
    }

    /** A Subsonic error, which comes with HTTP 200, isn't kept as the song. */
    @Test fun errorAnswerIsNotTheSong() {
        served({ ex ->
            val error = """{"subsonic-response":{"status":"failed"}}""".toByteArray()
            ex.responseHeaders["Content-Type"] = "application/json"
            ex.sendResponseHeaders(200, error.size.toLong())
            ex.responseBody.write(error)
        }) {
            val f = StreamFile.of("refused")
            f.fill()
            assertFalse(f.complete)
            assertEquals(0L, f.have)
        }
    }

    /** Another server's song with the same id isn't played from the cache after [StreamFile.clear]. */
    @Test fun clearForgetsCompleteSongs() {
        assertTrue(cached("tr-1", ByteArray(10)).complete)
        StreamFile.clear()
        assertFalse(StreamFile.of("tr-1").complete)
        assertEquals(0L, StreamFile.of("tr-1").have)
        assertFalse(File(StreamFile.dir, "tr-1").exists())
    }
}
