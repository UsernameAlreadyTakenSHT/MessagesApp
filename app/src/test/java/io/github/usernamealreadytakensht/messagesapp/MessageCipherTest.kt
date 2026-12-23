package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException

class MessageCipherTest {
    private val cipher = MessageCipher(ByteArray(32) { it.toByte() })
    private val context = "peer\nid\n1".toByteArray()

    private fun refused(block: () -> Unit) = runCatching(block).exceptionOrNull() is GeneralSecurityException

    @Test
    fun `what is sealed opens again, whatever it holds`() {
        for (text in listOf("", "bonjour", "é€😀 ça va ?", "x".repeat(100_000))) {
            assertEquals(text, cipher.open(cipher.seal(text, context), context))
        }
    }

    @Test
    fun `the same text never seals twice the same way, and does not show`() {
        val text = "le même texte, assez long pour se voir"
        val sealed = List(50) { cipher.seal(text, context).toList() }
        assertEquals(50, sealed.toSet().size)
        assertFalse(String(sealed[0].toByteArray(), Charsets.ISO_8859_1).contains("texte"))
        assertEquals(12 + text.toByteArray().size + 16, sealed[0].size)
    }

    @Test
    fun `altered, moved elsewhere or opened with another key, it is refused`() {
        val sealed = cipher.seal("secret", context)
        for (i in sealed.indices) {
            val altered = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertTrue("byte $i", refused { cipher.open(altered, context) })
        }
        assertTrue(refused { cipher.open(sealed, "peer\nid\n0".toByteArray()) })
        assertTrue(refused { cipher.open(sealed.copyOf(sealed.size - 1), context) })
        assertTrue(refused { cipher.open(ByteArray(5), context) })
        assertTrue(refused { MessageCipher(ByteArray(32) { 9 }).open(sealed, context) })
    }

    @Test
    fun `a key of the wrong size is not taken`() {
        assertTrue(runCatching { MessageCipher(ByteArray(16)) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `what is sealed filled up opens again, and only shows a rough length`() {
        for (text in listOf("", "a", "é€😀", "x".repeat(255), "x".repeat(256), "x".repeat(257), "end\u0000\u0000", "mark\u0080")) {
            assertEquals(text, cipher.openPadded(cipher.sealPadded(text, context, 256), context))
        }
        val sizes = (0..255).map { cipher.sealPadded("x".repeat(it), context, 256).size }.toSet()
        assertEquals(setOf(12 + 256 + 16), sizes)
        assertEquals(12 + 512 + 16, cipher.sealPadded("x".repeat(256), context, 256).size)
    }

    @Test
    fun `filled up, it is still refused once altered, and is not mistaken for the plain kind`() {
        val sealed = cipher.sealPadded("secret", context, 64)
        for (i in sealed.indices) {
            val altered = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertTrue("byte $i", refused { cipher.openPadded(altered, context) })
        }
        assertTrue(refused { cipher.openPadded(sealed, "other".toByteArray()) })
        // Zeros alone, with no mark, are not a text that was filled up.
        assertTrue(refused { cipher.openPadded(cipher.seal("\u0000\u0000", context), context) })
    }
}
