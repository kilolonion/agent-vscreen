package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HelperOwnerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun owner(pid: Int, live: Set<Int>) =
        HelperOwner(dir = tmp.root, myPid = pid, alive = { it in live }, asRoot = { false })

    @Test fun aNewHelperReplacesTheOldOneForItsUser() {
        val live = setOf(100, 200)
        val old = owner(100, live)
        val new = owner(200, live)
        assertTrue(old.claim(0))
        assertFalse(old.replaced(0))
        assertTrue(new.claim(0))
        assertTrue(old.replaced(0))
        assertFalse(new.replaced(0))
        assertEquals(200, new.owner(0))
    }

    @Test fun otherUsersAndDeadOrMissingRecordsDoNotEndAHelper() {
        val a = owner(100, setOf(100, 300))
        assertTrue(a.claim(0))
        assertTrue(owner(300, setOf(100, 300)).claim(10))
        assertFalse(a.replaced(0))
        assertFalse(a.replaced(5)) // no record at all
        // A record naming a process that is gone is not a takeover.
        assertTrue(owner(999, emptySet()).claim(0))
        assertFalse(owner(100, setOf(100)).replaced(0))
    }

    @Test fun verdictForTheHelperOnThePort() {
        val live = setOf(100, 200, 300)
        owner(100, live).claim(0)
        owner(300, live).claim(10)
        val me = owner(200, live)
        // Judged before claiming: the old helper of my user still has its record and will end itself.
        assertEquals(HelperOwner.Verdict.WAIT_REPLACED, me.verdict(100, 0))
        me.claim(0)
        assertEquals(HelperOwner.Verdict.MINE, me.verdict(200, 0))
        assertEquals(HelperOwner.Verdict.OTHER_USER, me.verdict(300, 0))
        assertEquals(HelperOwner.Verdict.END_LEFTOVER, me.verdict(400, 0))
    }

    @Test fun dropOnlyRemovesItsOwnRecord() {
        val live = setOf(100, 200)
        owner(100, live).claim(0)
        owner(200, live).claim(0)
        owner(100, live).drop(0)
        assertEquals(200, owner(1, live).owner(0))
        owner(200, live).drop(0)
        assertNull(owner(1, live).owner(0))
    }

    @Test fun helperNamesAndListeningSocket() {
        assertTrue(HelperOwner.isHelper("com.example.app:vscreen\u0000", "com.example.app"))
        assertTrue(HelperOwner.isHelper("agent-vscreen:root\u0000com.example.app", "com.example.app"))
        assertFalse(HelperOwner.isHelper("com.example.app\u0000", "com.example.app"))
        assertFalse(HelperOwner.isHelper("com.other:vscreen", "com.example.app"))
        assertFalse(HelperOwner.isHelper(null, "com.example.app"))
        val table = """
              sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
               0: 0100007F:495D 00000000:0000 0A 00000000:00000000 00:00000000 00000000  2000        0 81234 1 0000000000000000 100 0 0 10 0
               1: 0100007F:495E 0100007F:9C40 01 00000000:00000000 00:00000000 00000000  2000        0 81299 1 0000000000000000 20 4 30 10 -1
        """.trimIndent()
        assertEquals(81234L, HelperOwner.listenInode(table, 18781))
        assertNull(HelperOwner.listenInode(table, 18782)) // connected, not listening
        assertNull(HelperOwner.listenInode(table, 18765))
    }
}
