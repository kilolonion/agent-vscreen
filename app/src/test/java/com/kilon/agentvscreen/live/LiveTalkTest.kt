package com.kilon.agentvscreen.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is said in a session, and what becomes of it when the connection goes. */
class LiveTalkTest {
    private fun user(t: String) = Live.Line(Live.Who.USER, t)
    private fun model(t: String, id: String? = null, open: Boolean = false) = Live.Line(Live.Who.MODEL, t, id, open)
    private fun talk(vararg l: Live.Line) = l.fold(emptyList<Live.Line>()) { all, x -> Live.added(all, x) }

    @Test fun theSameWordsAfterOneInstructionAreShownOnce() {
        val l = talk(user("可以画画吗"), model("可以"), model("可以"), model("画好了"), model("可以"))
        assertEquals(listOf("可以画画吗", "可以", "画好了"), l.map { it.text })
        assertEquals("a new instruction may get the same answer", 5, Live.added(Live.added(l, user("再来")), model("可以")).size)
    }

    @Test fun aLineGrowsInPlaceAndIsNotSaidTwiceWhenItIsDone() {
        val l = talk(user("a"), model("剩", "c1", open = true), Live.Line(Live.Who.NOTE, "n"), model("剩余 154 GB", "c1", open = true), model("剩余 154 GB", "c1"))
        assertEquals(listOf("a", "剩余 154 GB", "n"), l.map { it.text })
        assertFalse(l[1].open)
        assertEquals("the announcement of the same words adds nothing", l, Live.added(l, model("剩余 154 GB")))
    }

    @Test fun aRepeatThatWasShownWhileItWasWrittenGoesAgain() {
        val l = talk(user("a"), model("好", "c1"), model("好", "c2", open = true), model("好", "c2"))
        assertEquals(listOf("a", "好"), l.map { it.text })
    }

    @Test fun onlyALostConnectionIsTakenUpAgain() {
        fun f(k: LiveFault.Kind, d: String? = null) = Live.returns(LiveFault(k, d))
        assertTrue(f(LiveFault.Kind.NETWORK)); assertTrue(f(LiveFault.Kind.MEDIA)); assertTrue(f(LiveFault.Kind.REJECTED, "session_expired")); assertTrue(Live.returns(null))
        for (k in listOf(LiveFault.Kind.BUSY_ACCOUNT, LiveFault.Kind.SAFETY, LiveFault.Kind.SIGN_IN, LiveFault.Kind.SCREEN, LiveFault.Kind.EXIT, LiveFault.Kind.NO_ACCESS)) assertFalse("$k", f(k))
    }

    @Test fun sessionsComeBackFromDiskAsTheyWere() {
        val all = listOf(LiveLog.Entry(5, "skydive", 63, true, listOf(user("打开设置"), model("好的\n完成")), "用量已到上限"), LiveLog.Entry(1, "skydive", 4, false, listOf(model("嗨"))))
        assertEquals(all, LiveLog.parse(LiveLog.write(all)))
        assertEquals("打开设置", all[0].title); assertEquals("好的\n完成", all[0].answer)
        assertTrue("one without words is nothing to show", LiveLog.parse("""[{"at":1,"lines":[]}]""").isEmpty())
    }
}
