package io.github.usernamealreadytakensht.messagesapp

/**
 * The app can be told to erase all it holds once it went unopened for too long: a phone that
 * was lost or taken then ends up holding nothing, without anyone doing anything.
 */
object Unopened {
    private const val DAY = 86_400_000L

    /** The times offered; 0 is never. */
    val CHOICES = listOf(0L, 7 * DAY, 14 * DAY, 30 * DAY, 90 * DAY, 180 * DAY, 365 * DAY, 2 * 365 * DAY)

    /** What applies until the user chooses: long enough that only a phone given up on gets there. */
    const val DEFAULT_MS = 2 * 365 * DAY

    /**
     * Whether the time is up at [now] for an app last opened at [openedAt] and allowed
     * [allowedMs] unopened. Never when it is not known when it was opened, nor with a clock
     * that was set back to before that.
     */
    fun isDue(now: Long, openedAt: Long, allowedMs: Long): Boolean =
        allowedMs > 0 && openedAt > 0 && now - openedAt >= allowedMs

    /**
     * By how much the clock was set forward, or back if negative, between two looks at it in
     * the same run of the phone: what it says went by, [wall] since [seenWall], less what
     * really did, [elapsed] since [seenElapsed]. Zero for the little a clock is corrected by
     * all the time. A clock that is wrong for a while must not pass for years without anyone
     * opening the app: when the app was last opened moves along with it.
     */
    fun moved(wall: Long, elapsed: Long, seenWall: Long, seenElapsed: Long): Long {
        if (elapsed < seenElapsed) return 0L
        val moved = (wall - seenWall) - (elapsed - seenElapsed)
        return if (moved in -CLOCK_SLACK_MS..CLOCK_SLACK_MS) 0L else moved
    }

    private const val CLOCK_SLACK_MS = 60_000L
}
