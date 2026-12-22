package roma.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ScrobbleQueueTest {
    private fun play(n: Int) = Scrobble("t$n", "a", null, n.toLong(), 200, "s.$n")

    @Test fun keepsWhatWasntDoneWith() {
        val file = kotlin.io.path.createTempFile().toFile()
        file.delete()
        val q = ScrobbleQueue(file)
        (1..60).forEach { q.add(play(it)) }
        val sent = ArrayList<Int>()
        // The first batch goes whole, the second stops after two.
        q.flush { batch ->
            sent += batch.size
            if (sent.size == 1) batch.size else 2
        }
        assertEquals(listOf(50, 10), sent)
        assertEquals((53..60).map { "s.$it" }, q.load().map { it.id })
    }

    @Test fun clearedPlaysDontComeBack() {
        val file = kotlin.io.path.createTempFile().toFile()
        file.delete()
        val q = ScrobbleQueue(file)
        (1..60).forEach { q.add(play(it)) }
        // Another server meanwhile: the batch being sent mustn't put the rest back.
        q.flush {
            q.clear()
            0
        }
        assertEquals(emptyList(), q.load())
        q.add(play(61))
        assertEquals(listOf("s.61"), q.load().map { it.id })
        // Nor may it take the new server's first play with it.
        q.flush { batch ->
            q.clear()
            q.add(play(62))
            batch.size - 1
        }
        q.flush { batch ->
            if (batch.single().id == "s.62") {
                q.clear()
                q.add(play(63))
            }
            if (batch.single().id == "s.63") 0 else 1
        }
        assertEquals(listOf("s.63"), q.load().map { it.id })
    }
}
