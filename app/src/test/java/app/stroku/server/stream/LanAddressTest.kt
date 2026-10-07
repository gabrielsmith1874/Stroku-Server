package app.stroku.server.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class LanAddressTest {
    private fun ips(vararg s: String) = s.map { InetAddress.getByName(it) }

    @Test
    fun prefersPrivateLanOverVpnRange() {
        assertEquals("10.0.0.57", pickLanAddress(ips("100.79.62.26", "10.0.0.57")))
        assertEquals("192.168.1.5", pickLanAddress(ips("fe80::1", "192.168.1.5")))
        assertEquals("172.20.3.4", pickLanAddress(ips("172.20.3.4")))
    }

    @Test
    fun fallsBackToAnyIpv4AndSkipsLoopbackAndLinkLocal() {
        assertEquals("100.64.1.1", pickLanAddress(ips("127.0.0.1", "169.254.3.3", "100.64.1.1")))
        assertNull(pickLanAddress(ips("127.0.0.1", "::1")))
    }
}
