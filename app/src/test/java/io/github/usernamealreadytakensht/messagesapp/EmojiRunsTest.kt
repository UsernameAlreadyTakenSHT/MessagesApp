package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertEquals
import org.junit.Test

class EmojiRunsTest {
    private fun found(text: String) = EmojiRuns.find(text).map { text.substring(it) }

    @Test
    fun `plain text has no emoji`() {
        assertEquals(emptyList<String>(), found("See you at 5, room #3 * maybe → ok ©"))
        assertEquals(emptyList<String>(), found(""))
    }

    @Test
    fun `emojis are found among words`() {
        assertEquals(listOf("\uD83D\uDE42", "\uD83C\uDF89"), found("hi \uD83D\uDE42 there \uD83C\uDF89"))
    }

    @Test
    fun `emojis that touch come as one stretch`() {
        assertEquals(listOf("\uD83D\uDE42\uD83D\uDE42\u2764\uFE0F"), found("a\uD83D\uDE42\uD83D\uDE42\u2764\uFE0Fb"))
    }

    @Test
    fun `a sequence is never cut`() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val flag = "\uD83C\uDDEB\uD83C\uDDF7"
        val wave = "\uD83D\uDC4B\uD83C\uDFFD"
        val scotland = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC73\uDB40\uDC63\uDB40\uDC74\uDB40\uDC7F"
        // A joiner takes what follows with it, here a sign that is plain text on its own.
        val pilot = "\uD83E\uDDD1\u200D\u2708\uFE0F"
        for (emoji in listOf(family, flag, wave, scotland, pilot)) {
            assertEquals(listOf(emoji), found("x $emoji y"))
        }
    }

    @Test
    fun `a digit is an emoji only as a keycap`() {
        assertEquals(listOf("1\uFE0F\u20E3"), found("12 1\uFE0F\u20E3 3"))
        assertEquals(listOf("#\u20E3"), found("#\u20E3"))
    }

    @Test
    fun `a sign is an emoji when asked to be drawn as one`() {
        assertEquals(emptyList<String>(), found("\u2194"))
        assertEquals(listOf("\u2194\uFE0F"), found("\u2194\uFE0F"))
        assertEquals(listOf("\u231A"), found("\u231A"))
    }

    @Test
    fun `what only OpenMoji has is found too`() {
        // One of its own emojis, on a private code point, alone and joined to a sign.
        assertEquals(listOf("\uE000"), found("a \uE000 b"))
        assertEquals(listOf("\uE0AC\u200D\u2640\uFE0F"), found("\uE0AC\u200D\u2640\uFE0F"))
        // A plain symbol it drew.
        assertEquals(listOf("\u2B21"), found("x\u2B21y"))
    }

    @Test
    fun `the ranges are indices into the text`() {
        assertEquals(listOf(3..4, 6..6), EmojiRuns.find("ab \uD83D\uDE42 \u2705 c"))
    }
}
