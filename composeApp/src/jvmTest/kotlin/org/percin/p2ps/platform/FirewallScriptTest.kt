package org.percin.p2ps.platform

import java.util.Base64
import kotlin.test.*

/** Yalnızca metni denetler; güvenlik duvarına dokunmaz. */
class FirewallScriptTest {
    @Test
    fun scriptIsCarriedOnTheCommandLine() {
        val launcher = firewallLauncher()
        val encoded = launcher.substringAfter("'-EncodedCommand','").substringBefore("'")
        assertEquals(firewallScript(), Base64.getDecoder().decode(encoded).toString(Charsets.UTF_16LE))
        assertFalse("-File'" in launcher || ".ps1" in launcher || '"' in launcher)
        assertTrue(launcher.length < 8_000, "${launcher.length}")
    }

    @Test
    fun rulesStayLimitedToLocalSubnet() {
        val adds = firewallScript().lines().filter { " add rule " in it }
        assertEquals(listOf("name=P2PS_TCP_LAN", "name=P2PS_UDP_LAN"), adds.map { l -> l.split(' ').first { it.startsWith("name=") } })
        assertTrue(adds.all { "remoteip=localsubnet" in it })
    }
}
