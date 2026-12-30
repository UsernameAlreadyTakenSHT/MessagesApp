package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileFileTest {
    // Light, so that the tests do not take the time a phone is made to take.
    private val light = 64

    @Test
    fun `the passphrase opens the file, and nothing else does`() {
        val profile = """{"name":"Été à Sète","contacts":"[]"}"""
        val file = ProfileFile.seal(profile, "correct horse", light)
        assertEquals(profile, ProfileFile.open(file, "correct horse"))
        assertNull(ProfileFile.open(file, "correct horsf"))
        assertNull(ProfileFile.open(file, ""))
    }

    @Test
    fun `a file that was changed, cut or made up opens to nothing`() {
        val file = ProfileFile.seal("""{"name":"Alice"}""", "correct horse", light)
        for (at in listOf(0, 22, 26, 34, file.size - 1)) {
            val changed = file.clone().also { it[at] = (it[at] + 1).toByte() }
            assertNull("changed at $at", ProfileFile.open(changed, "correct horse"))
        }
        assertNull(ProfileFile.open(file.copyOf(file.size - 5), "correct horse"))
        assertNull(ProfileFile.open(ByteArray(0), "correct horse"))
        assertNull(ProfileFile.open(ByteArray(4096), "correct horse"))
        assertNull(ProfileFile.open("not a profile".toByteArray(), "correct horse"))
    }

    @Test
    fun `a file that asks for more memory than a phone has is not tried`() {
        val file = ProfileFile.seal("""{"name":"Alice"}""", "correct horse", light)
        // Where the file says how much memory its passphrase is stretched with: a gigabyte.
        val greedy = file.clone()
        java.nio.ByteBuffer.wrap(greedy, "MessagesApp profile 1\n".length, Int.SIZE_BYTES).putInt(1_048_576)
        val before = System.nanoTime()
        assertNull(ProfileFile.open(greedy, "correct horse"))
        assertTrue("refused before any work is done", System.nanoTime() - before < 1_000_000_000L)
    }

    @Test
    fun `the file says neither what is in it nor how much`() {
        val short = ProfileFile.seal("""{"name":"A"}""", "correct horse", light)
        val longer = ProfileFile.seal("""{"name":"A","contacts":"${"x".repeat(900)}"}""", "correct horse", light)
        assertEquals(short.size, longer.size)
        assertFalse(String(short, Charsets.ISO_8859_1).contains("name"))
        // Sealed twice, the same profile makes two files with nothing in common past the header.
        val again = ProfileFile.seal("""{"name":"A"}""", "correct horse", light)
        assertFalse(short.copyOfRange(30, short.size).contentEquals(again.copyOfRange(30, again.size)))
    }
}
