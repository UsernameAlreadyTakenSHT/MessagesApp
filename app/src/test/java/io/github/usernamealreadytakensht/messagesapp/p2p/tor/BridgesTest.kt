package io.github.usernamealreadytakensht.messagesapp.p2p.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BridgesTest {
    @Test
    fun `the bridges that come with the app are all lines it accepts as they are`() {
        for (line in Bridges.BUILT_IN_OBFS4 + Bridges.BUILT_IN_SNOWFLAKE) {
            assertEquals(listOf(line), Bridges.parse(line))
        }
        assertEquals(Bridges.OBFS4, Bridges.transport(Bridges.BUILT_IN_OBFS4.first()))
        assertEquals("https://1098762253.rsc.cdn77.org/", Bridges.argument(Bridges.BUILT_IN_SNOWFLAKE.first(), "url"))
        assertNull(Bridges.argument(Bridges.BUILT_IN_OBFS4.first(), "url"))
    }

    @Test
    fun `pasted lines are tidied, whatever surrounds them`() {
        val pasted = """

            Bridge obfs4   192.0.2.7:443  0123456789ABCDEF0123456789ABCDEF01234567   cert=abc+/def iat-mode=0
            192.0.2.8:9001
            [2001:db8::1]:443 0123456789abcdef0123456789abcdef01234567
            webtunnel [2001:db8::2]:443 0123456789ABCDEF0123456789ABCDEF01234567 url=https://example.org/path ver=0.0.1
        """.trimIndent()
        assertEquals(
            listOf(
                "obfs4 192.0.2.7:443 0123456789ABCDEF0123456789ABCDEF01234567 cert=abc+/def iat-mode=0",
                "192.0.2.8:9001",
                "[2001:db8::1]:443 0123456789abcdef0123456789abcdef01234567",
                "webtunnel [2001:db8::2]:443 0123456789ABCDEF0123456789ABCDEF01234567 url=https://example.org/path ver=0.0.1",
            ),
            Bridges.parse(pasted),
        )
        assertNull(Bridges.transport("192.0.2.8:9001"))
    }

    @Test
    fun `one line that is no bridge and nothing is taken`() {
        assertNull(Bridges.parse(""))
        assertNull(Bridges.parse("hello"))
        assertNull(Bridges.parse("192.0.2.8"))
        assertNull(Bridges.parse("192.0.2.8:0"))
        assertNull(Bridges.parse("192.0.2.8:70000"))
        // A transport there is no program for.
        assertNull(Bridges.parse("obfs3 192.0.2.8:443"))
        // Arguments only mean something to a transport.
        assertNull(Bridges.parse("192.0.2.8:443 cert=abc"))
        // Nothing that Tor would read as something else than a bridge.
        assertNull(Bridges.parse("obfs4 192.0.2.8:443 cert=abc#def"))
        assertNull(Bridges.parse("obfs4 192.0.2.8:443 cert=\"abc"))
        assertNull(Bridges.parse("obfs4 192.0.2.8:443 cert=abc\\"))
        assertNull(Bridges.parse("obfs4 192.0.2.8:443 SocksPort"))
        assertNull(Bridges.parse("192.0.2.8:9001\nSocksPort 0.0.0.0:9050"))
        assertNull(Bridges.parse(List(Bridges.MAX_LINES + 1) { "192.0.2.8:9001" }.joinToString("\n")))
        assertNotNull(Bridges.parse(List(Bridges.MAX_LINES) { "192.0.2.8:9001" }.joinToString("\n")))
    }

    @Test
    fun `Tor is told of the bridges whose transport runs, and where each one listens`() {
        val lines = Bridges.parse("obfs4 192.0.2.7:443 cert=abc\n192.0.2.8:9001\nsnowflake 192.0.2.3:80 url=https://example.org/")!!
        assertEquals(
            "UseBridges 1\n" +
                "ClientTransportPlugin obfs4 socks5 127.0.0.1:4001\n" +
                "Bridge obfs4 192.0.2.7:443 cert=abc\n" +
                "Bridge 192.0.2.8:9001\n",
            Bridges.torrc(lines, mapOf(Bridges.OBFS4 to 4001)),
        )
    }

    @Test
    fun `each choice has its lines`() {
        assertEquals(emptyList<String>(), Bridges.lines(Bridges.Mode.OFF, "192.0.2.8:9001"))
        assertEquals(Bridges.BUILT_IN_OBFS4, Bridges.lines(Bridges.Mode.OBFS4, null))
        assertEquals(Bridges.BUILT_IN_SNOWFLAKE, Bridges.lines(Bridges.Mode.SNOWFLAKE, null))
        assertEquals(listOf("192.0.2.8:9001"), Bridges.lines(Bridges.Mode.CUSTOM, "Bridge 192.0.2.8:9001"))
        assertEquals(emptyList<String>(), Bridges.lines(Bridges.Mode.CUSTOM, "nonsense"))
    }
}
