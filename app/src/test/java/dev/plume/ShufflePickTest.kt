package dev.plume

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShufflePickTest {
    private val keepOrder: (List<String>) -> List<String> = { it }

    @Test fun aRoundShowsEveryItemOnce() {
        val all = listOf("a", "b", "c")
        var now: String? = null
        var round = emptyList<String>()
        val seen = mutableListOf<String>()
        repeat(3) {
            val (next, rest) = ShufflePick.next(all, round, now, keepOrder)
            seen += next!!
            now = next
            round = rest
        }
        assertEquals(all.toSet(), seen.toSet())
    }

    @Test fun aNewRoundNeverRepeatsTheOneShowing() {
        val (next, rest) = ShufflePick.next(listOf("a", "b"), emptyList(), "b", keepOrder)
        assertEquals("a", next)
        assertEquals(listOf("b"), rest)
    }

    @Test fun removedItemsLeaveTheRound() {
        val (next, _) = ShufflePick.next(listOf("a", "c"), listOf("b", "c"), "a", keepOrder)
        assertEquals("c", next)
    }

    @Test fun nothingToShowGivesNothing() {
        assertNull(ShufflePick.next(emptyList(), emptyList(), null, keepOrder).first)
    }

    @Test fun oneItemKeepsShowingIt() {
        assertEquals("a", ShufflePick.next(listOf("a"), emptyList(), "a", keepOrder).first)
    }
}
