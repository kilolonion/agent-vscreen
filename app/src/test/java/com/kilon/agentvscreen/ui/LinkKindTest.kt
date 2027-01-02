package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.host.Ways
import com.kilon.agentvscreen.host.Ways.LinkKind
import com.kilon.agentvscreen.host.Ways.linkKind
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
        val hotspot = RemoteWay("hotspot", "https://10.0.1.1:18765", com.kilon.agentvscreen.core.Net.LAN)
        val wifi = RemoteWay("Wi-Fi", "https://10.0.0.2:18765", com.kilon.agentvscreen.core.Net.LAN)
        assertEquals(hotspot, chosenWay(listOf(hotspot, wifi), null))
        assertEquals(wifi, chosenWay(listOf(hotspot, wifi), wifi.base))
        assertEquals(null, chosenWay(listOf(hotspot), wifi.base))
    }

    /** The CLI refuses an answer that names another address: that is a device passing the question on to the phone. */
    @Test fun aProofHoldsForOneAddressAndTheListHasAHash() {
        assert(Ways.here("k", "n", "10.0.0.2") != Ways.here("k", "n", "10.0.0.3"))
        val t = Ways.text(listOf("https://10.0.0.2:18765" to "lan", "http://100.64.0.2:18765" to "tailscale"), "sha256//k=")
        assertEquals(listOf("https://10.0.0.2:18765 lan", "http://100.64.0.2:18765 tailscale"), t.lines().drop(1).filter { it.isNotEmpty() })
        assertEquals(t.lines()[0], "ways " + Ways.hash(t) + " sha256//k=")
        assertEquals(16, Ways.hash(t).length)
    }

    /** A computer that never asked while the phone was in a network still learns the address it had there. */
    @Test fun thePhoneRemembersItsLatestLocalAddresses() {
        assertEquals(listOf("b", "a"), Ways.recent(listOf("a"), listOf("b")))
        assertEquals("nothing new, nothing written", listOf("b", "a", "c"), Ways.recent(listOf("b", "a", "c"), listOf("a", "b")))
        assertEquals("one in use again is not the next to go", listOf("b", "a"), Ways.recent(listOf("a", "b"), listOf("b")))
        assertEquals(listOf("f", "a", "b", "c", "d"), Ways.recent(listOf("a", "b", "c", "d", "e"), listOf("f")))
    }
}
