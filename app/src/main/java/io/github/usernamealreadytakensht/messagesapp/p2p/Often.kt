package io.github.usernamealreadytakensht.messagesapp.p2p

/** A clock nobody sets: for how long, never for when. In milliseconds. */
internal fun steadyMs(): Long = System.nanoTime() / 1_000_000

/**
 * How often one contact may ask for something that shows on the screen of this device: [most]
 * times in [windowMs]. What comes on top is as if it had never been said. Not thread-safe.
 */
internal class Often(private val most: Int, private val windowMs: Long, private val tick: () -> Long) {
    private val asked = HashMap<String, ArrayDeque<Long>>()

    fun allows(peerId: String): Boolean {
        val time = tick()
        val times = asked.getOrPut(peerId) { ArrayDeque() }
        while (times.isNotEmpty() && time - times.first() >= windowMs) times.removeFirst()
        if (times.size >= most) return false
        times.addLast(time)
        return true
    }

    companion object {
        const val MOST = 5
        const val WINDOW_MS = 60_000L
    }
}
