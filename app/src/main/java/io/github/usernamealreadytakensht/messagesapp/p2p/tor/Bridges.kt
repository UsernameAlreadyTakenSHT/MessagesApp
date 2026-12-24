package io.github.usernamealreadytakensht.messagesapp.p2p.tor

/**
 * Bridges: ways into Tor that are not on its public list, for networks where Tor is blocked
 * or where using it should not show. Most speak through a "pluggable transport", a program
 * that dresses the traffic up as something else.
 *
 * A bridge is one line, as Tor and its bridge distributors write them:
 * `[transport] address:port [fingerprint] [key=value …]`.
 */
object Bridges {
    enum class Mode { OFF, OBFS4, SNOWFLAKE, CUSTOM }

    const val OBFS4 = "obfs4"
    const val SNOWFLAKE = "snowflake"
    const val WEBTUNNEL = "webtunnel"
    const val MEEK = "meek_lite"

    /** The transports there is a program for. */
    val TRANSPORTS = setOf(OBFS4, SNOWFLAKE, WEBTUNNEL, MEEK)

    const val MAX_LINES = 20
    const val MAX_LINE_LENGTH = 2000

    /** The obfs4 bridges Tor Browser and Orbot come with. */
    val BUILT_IN_OBFS4 = listOf(
        "obfs4 37.218.245.14:38224 D9A82D2F9C2F65A18407B1D2B764F130847F8B5D cert=bjRaMrr1BRiAW8IE9U5z27fQaYgOhX1UCmOpg2pFpoMvo6ZgQMzLsaTzzQNTlm7hNcb+Sg iat-mode=0",
        "obfs4 209.148.46.65:443 74FAD13168806246602538555B5521A0383A1875 cert=ssH+9rP8dG2NLDN2XuFw63hIO/9MNNinLmxQDpVa+7kTOa9/m+tGWT1SmSYpQ9uTBGa6Hw iat-mode=0",
        "obfs4 146.57.248.225:22 10A6CD36A537FCE513A322361547444B393989F0 cert=K1gDtDAIcUfeLqbstggjIw2rtgIKqdIhUlHp82XRqNSq/mtAjp1BIC9vHKJ2FAEpGssTPw iat-mode=0",
        "obfs4 45.145.95.6:27015 C5B7CD6946FF10C5B3E89691A7D3F2C122D2117C cert=TD7PbUO0/0k6xYHMPW3vJxICfkMZNdkRrb63Zhl5j9dW3iRGiCx0A7mPhe5T2EDzQ35+Zw iat-mode=0",
        "obfs4 51.222.13.177:80 5EDAC3B810E12B01F6FD8050D2FD3E277B289A08 cert=2uplIpLQ0q9+0qMFrK5pkaYRDOe460LL9WHBvatgkuRr/SL31wBOEupaMMJ6koRE6Ld0ew iat-mode=0",
        "obfs4 212.83.43.95:443 BFE712113A72899AD685764B211FACD30FF52C31 cert=ayq0XzCwhpdysn5o0EyDUbmSOx3X/oTEbzDMvczHOdBJKlvIdHHLJGkZARtT4dcBFArPPg iat-mode=1",
        "obfs4 212.83.43.74:443 39562501228A4D5E27FCA4C0C81A01EE23AE3EE4 cert=PBwr+S8JTVZo6MPdHnkTwXJPILWADLqfMGoVvhZClMq/Urndyd42BwX9YFJHZnBB3H0XCw iat-mode=1",
    )

    private const val SNOWFLAKE_ARGS = "url=https://1098762253.rsc.cdn77.org/ fronts=app.datapacket.com,www.datapacket.com " +
        "ice=stun:stun.epygi.com:3478,stun:stun.uls.co.za:3478,stun:stun.voipgate.com:3478,stun:stun.mixvoip.com:3478," +
        "stun:stun.telnyx.com:3478,stun:stun.hot-chilli.net:3478,stun:stun.fitauto.ru:3478,stun:stun.m-online.net:3478 " +
        "utls-imitate=hellorandomizedalpn"

    /** The Snowflake bridges Tor Browser and Orbot come with. */
    val BUILT_IN_SNOWFLAKE = listOf(
        "snowflake 192.0.2.3:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 $SNOWFLAKE_ARGS",
        "snowflake 192.0.2.4:80 8838024498816A039FCBBAB14E6F40A0843051FA fingerprint=8838024498816A039FCBBAB14E6F40A0843051FA $SNOWFLAKE_ARGS",
    )

    private val ADDRESS = Regex("""(\d{1,3}(\.\d{1,3}){3}|\[[0-9A-Fa-f:.]{2,45}]):\d{1,5}""")
    private val FINGERPRINT = Regex("[0-9A-Fa-f]{40}")

    // Nothing that means something to Tor's own reading of its configuration.
    private val ARGUMENT = Regex("""[A-Za-z0-9_-]+=[!$-\[\]-~]+""")

    /** The lines to give Tor for [mode], [custom] being what the user wrote for [Mode.CUSTOM]. */
    fun lines(mode: Mode, custom: String?): List<String> = when (mode) {
        Mode.OFF -> emptyList()
        Mode.OBFS4 -> BUILT_IN_OBFS4
        Mode.SNOWFLAKE -> BUILT_IN_SNOWFLAKE
        Mode.CUSTOM -> custom?.let(::parse).orEmpty()
    }

    /**
     * Reads bridges as they are pasted, one per line, and returns them tidied. Null unless
     * every line is a bridge that can be used: one wrong line and Tor would not start at all.
     */
    fun parse(text: String): List<String>? {
        val lines = text.lines().map(String::trim).filter(String::isNotEmpty)
        if (lines.isEmpty() || lines.size > MAX_LINES) return null
        return lines.map { clean(it) ?: return null }
    }

    private fun clean(line: String): String? {
        if (line.length > MAX_LINE_LENGTH) return null
        var words = line.split(Regex("\\s+"))
        if (words.first().equals("Bridge", ignoreCase = true)) words = words.drop(1)
        val transport = words.firstOrNull()?.takeIf { it in TRANSPORTS }
        var rest = if (transport == null) words else words.drop(1)
        val address = rest.firstOrNull()?.takeIf(ADDRESS::matches) ?: return null
        if (address.substringAfterLast(':').toInt() !in 1..65535) return null
        rest = rest.drop(1)
        val fingerprint = rest.firstOrNull()?.takeIf(FINGERPRINT::matches)
        if (fingerprint != null) rest = rest.drop(1)
        // Only a transport takes arguments, and it is what reads them.
        if (rest.isNotEmpty() && transport == null) return null
        if (!rest.all(ARGUMENT::matches)) return null
        return (listOfNotNull(transport, address, fingerprint) + rest).joinToString(" ")
    }

    /** The transport the bridge on [line] speaks through, or null if it is a plain one. */
    fun transport(line: String): String? = line.substringBefore(' ').takeIf { it in TRANSPORTS }

    /** What [line] gives its transport under [name], if anything. */
    fun argument(line: String, name: String): String? =
        line.split(' ').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    /**
     * What to tell Tor so that it goes through [lines] alone, the program for each transport
     * listening on this device at the port [ports] gives. A bridge whose transport has no
     * program running is left out.
     */
    fun torrc(lines: List<String>, ports: Map<String, Int>): String = buildString {
        append("UseBridges 1\n")
        for ((transport, port) in ports.toSortedMap()) append("ClientTransportPlugin $transport socks5 127.0.0.1:$port\n")
        for (line in lines) {
            val transport = transport(line)
            if (transport == null || transport in ports) append("Bridge $line\n")
        }
    }
}
