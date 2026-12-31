package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.VScreenTyping.TypeFact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PacedTest {
    private val typed = ArrayList<String>()
    private var pauses = 0
    private fun fact(field: String?, failed: Boolean = false) = TypeFact("", field, null, null, a11yFailed = failed)
    private fun Paced.go(fact: (String) -> TypeFact) = run({ it.field == null }, { pauses++ }) { piece, first -> fact(piece).also { if (!it.a11yFailed) typed += (if (first) ">" else "") + piece } }

    @Test fun pieceByPiece() {
        Paced(listOf("ab", "cd", "e")).go { fact("x") }
        assertEquals(listOf(">ab", "cd", "e"), typed); assertEquals(2, pauses)
    }

    /** It typed the first piece and said it had typed all of it. */
    @Test fun aBoxThatCannotBeReadGetsTheRestAtOnce() {
        Paced(listOf("ab", "cd", "ef", "g")).go { fact(null) }
        assertEquals(listOf(">ab", "cdefg"), typed)
    }

    /** The way through accessibility ended half-way: the other way goes on, it does not begin again. */
    @Test fun anotherWayGoesOnWhereTheFirstEnded() {
        val p = Paced(listOf("ab", "cd", "ef"))
        assertTrue(p.go { fact("x", failed = it == "cd") }.a11yFailed)
        p.go { fact("x") }
        assertEquals(listOf(">ab", "cd", "ef"), typed)
    }
}
