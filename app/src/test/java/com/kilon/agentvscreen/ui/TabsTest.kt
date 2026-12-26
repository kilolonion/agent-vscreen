package com.kilon.agentvscreen.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TabsTest {
    @Test fun realtimeControlIsFourthAndSettingsStaysLast() {
        assertEquals(listOf(0, TAB_CONNECT, TAB_RECORDS, TAB_LIVE, TAB_SETTINGS), tabsShown(live = true))
        assertEquals(listOf(0, TAB_CONNECT, TAB_RECORDS, TAB_SETTINGS), tabsShown(live = false))
    }
}
