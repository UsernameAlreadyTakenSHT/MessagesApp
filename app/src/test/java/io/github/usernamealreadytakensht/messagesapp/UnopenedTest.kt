package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertEquals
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
    fun `a clock set forward or back is told from time that went by`() {
        val hour = 3_600_000L
        // An hour went by, and the clock says so, to within what clocks are corrected by.
        assertEquals(0L, Unopened.moved(opened + hour, 5 * hour, opened, 4 * hour))
        assertEquals(0L, Unopened.moved(opened + hour + 20_000, 5 * hour, opened, 4 * hour))
        // An hour went by and the clock says three years, or says it is three years earlier.
        assertEquals(1095 * day, Unopened.moved(opened + hour + 1095 * day, 5 * hour, opened, 4 * hour))
        assertEquals(-1095 * day, Unopened.moved(opened + hour - 1095 * day, 5 * hour, opened, 4 * hour))
        // The phone started again in between: nothing can be said.
        assertEquals(0L, Unopened.moved(opened + 1095 * day, hour, opened, 4 * hour))
        // Moved along with the clock, the opening is as long ago as it really was.
        val moved = Unopened.moved(opened + hour + 1095 * day, 5 * hour, opened, 4 * hour)
        assertFalse(Unopened.isDue(opened + hour + 1095 * day, opened + moved, 7 * day))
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
