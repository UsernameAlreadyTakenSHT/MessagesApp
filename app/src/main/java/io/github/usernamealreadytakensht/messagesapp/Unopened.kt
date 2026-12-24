package io.github.usernamealreadytakensht.messagesapp

/**
 * The app can be told to erase all it holds once it went unopened for too long: a phone that
 * was lost or taken then ends up holding nothing, without anyone doing anything.
 */
object Unopened {
    private const val DAY = 86_400_000L

    /** The times offered; 0 is never. */
    val CHOICES = listOf(0L, 7 * DAY, 14 * DAY, 30 * DAY, 90 * DAY)

    /**
     * Whether the time is up at [now] for an app last opened at [openedAt] and allowed
     * [allowedMs] unopened. Never when it is not known when it was opened, nor with a clock
     * that was set back to before that.
     */
    fun isDue(now: Long, openedAt: Long, allowedMs: Long): Boolean =
        allowedMs > 0 && openedAt > 0 && now - openedAt >= allowedMs
}
