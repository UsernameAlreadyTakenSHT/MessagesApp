package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnopenedTest {
    private val day = 86_400_000L
    private val opened = 1_700_000_000_000L

    @Test
    fun `the time is up once the app went unopened for as long as allowed, not before`() {
        assertFalse(Unopened.isDue(opened + 7 * day - 1, opened, 7 * day))
        assertTrue(Unopened.isDue(opened + 7 * day, opened, 7 * day))
        assertTrue(Unopened.isDue(opened + 400 * day, opened, 7 * day))
    }

    @Test
    fun `nothing is ever due when it is off, when the opening is unknown or with the clock set back`() {
        assertFalse(Unopened.isDue(opened + 400 * day, opened, 0))
        assertFalse(Unopened.isDue(opened + 400 * day, 0, 7 * day))
        assertFalse(Unopened.isDue(opened - 400 * day, opened, 7 * day))
    }

    @Test
    fun `never is among the choices, and comes first`() {
        assertTrue(Unopened.CHOICES.first() == 0L)
        assertTrue(Unopened.CHOICES.drop(1).all { it >= 7 * day })
        // What applies before anyone chose is one of them: two years.
        assertTrue(Unopened.DEFAULT_MS in Unopened.CHOICES)
        assertTrue(Unopened.DEFAULT_MS == 730 * day)
    }
}
