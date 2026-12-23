package io.github.norbertque.pixeltone.playback

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class ShuffleTest {
    private fun unshuffled(queue: String, original: String) =
        unshuffledOrder(queue.toList(), original.toList()).joinToString("") { queue[it].toString() }

    @Test
    fun `the track that plays leads and every other one follows`() {
        for (seed in 0 until 50) {
            val order = shuffledOrder(10, first = 6, Random(seed))
            assertEquals(6, order.first())
            assertEquals((0 until 10).toList(), order.sorted())
        }
        assertEquals((0 until 10).toList(), shuffledOrder(10, first = -1, Random(1)).sorted())
        assertEquals(emptyList<Int>(), shuffledOrder(0, first = -1))
    }

    @Test
    fun `turning shuffle off brings the original order back`() {
        assertEquals("ABCDE", unshuffled("CEADB", original = "ABCDE"))
        // Gone since.
        assertEquals("ABE", unshuffled("EAB", original = "ABCDE"))
    }

    @Test
    fun `what was added keeps its place`() {
        // x: Play next while C played. y, z: added at the end of the queue.
        assertEquals("ABCxDEyz", unshuffled("CxEADByz", original = "ABCDE"))
        assertEquals("xABC", unshuffled("xCAB", original = "ABC"))
        assertEquals("xyz", unshuffled("xyz", original = ""))
    }

    @Test
    fun `a track can be in the queue twice`() {
        assertEquals("ABAC", unshuffled("ACBA", original = "ABAC"))
        assertEquals("ABC" + "A", unshuffled("CBAA", original = "ABC"))
    }
}
