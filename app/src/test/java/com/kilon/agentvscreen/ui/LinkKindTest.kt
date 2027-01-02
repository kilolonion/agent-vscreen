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
}
