package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RandomNameTest {
    @Test
    fun `a name is four capitalised words that fit and differ from one draw to the next`() {
        val names = List(200) { RandomName.next() }
        for (name in names) {
            val words = name.split(" ")
            assertEquals(4, words.size)
            assertTrue(words.all { it.first().isUpperCase() && it.lowercase() in RandomName.WORDS })
            assertTrue(name.length <= 40)
        }
        assertTrue(names.toSet().size > 190)
        assertEquals(RandomName.WORDS.size, RandomName.WORDS.toSet().size)
    }
}
