package com.kilon.agentvscreen.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkKindTest {
    /** Seen on a phone with Android 17: wlan0 joined a Wi-Fi, wlan2 is its own hotspot, and both are listed as Wi-Fi. */
    @Test fun theOwnHotspotIsNotTakenForTheWifi() {
        assertEquals(LinkKind.WIFI, linkKind("wlan0", listed = true, served = false, wifi = true))
        assertEquals(LinkKind.HOTSPOT, linkKind("wlan2", listed = true, served = true, wifi = true))
        // Older Android does not list a network the phone hands out.
        assertEquals(LinkKind.HOTSPOT, linkKind("swlan0", listed = false, served = false, wifi = false))
    }

    @Test fun cableAndUsbAreNamedByTheirInterface() {
        assertEquals(LinkKind.WIRED, linkKind("eth0", listed = true, served = false, wifi = false))
        assertEquals(LinkKind.USB, linkKind("rndis0", listed = true, served = true, wifi = false))
        assertEquals(LinkKind.USB, linkKind("usb0", listed = false, served = false, wifi = false))
    }

    /** Reported: Wi-Fi was chosen and the setup message named the hotspot, the first of the list. */
    @Test fun aChosenAddressIsNeverSwappedForAnother() {
        val hotspot = RemoteWay("hotspot", "http://10.0.1.1:18765", com.kilon.agentvscreen.core.Net.LAN)
        val wifi = RemoteWay("Wi-Fi", "http://10.0.0.2:18765", com.kilon.agentvscreen.core.Net.LAN)
        assertEquals(hotspot, chosenWay(listOf(hotspot, wifi), null))
        assertEquals(wifi, chosenWay(listOf(hotspot, wifi), wifi.base))
        assertEquals(null, chosenWay(listOf(hotspot), wifi.base))
    }
}
