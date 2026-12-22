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

    /** Another server's song with the same id isn't played from the cache after [StreamFile.clear]. */
    @Test fun clearForgetsCompleteSongs() {
        assertTrue(cached("tr-1", ByteArray(10)).complete)
        StreamFile.clear()
        assertFalse(StreamFile.of("tr-1").complete)
        assertEquals(0L, StreamFile.of("tr-1").have)
        assertFalse(File(StreamFile.dir, "tr-1").exists())
    }
}
