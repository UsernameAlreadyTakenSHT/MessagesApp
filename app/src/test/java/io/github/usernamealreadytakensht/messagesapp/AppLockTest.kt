package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class AppLockTest {
    private val saved = HashMap<String, String>()
    private val settings = object : LockSettings {
        override fun read(key: String) = saved[key]

        override fun write(values: Map<String, String?>) {
            for ((key, value) in values) if (value == null) saved.remove(key) else saved[key] = value
        }
    }
    private var time = 1_000_000L

    private fun bound(by: String): (ByteArray) -> ByteArray = { data ->
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(by.toByteArray(), "HmacSHA256")) }.doFinal(data)
    }

    /** The lock as a new run of the app finds it. Little memory, to keep the tests quick. */
    private fun lock(phone: String = "this phone") = AppLock(settings, bound(phone), now = { time }, memoryKib = 64)

    @Test
    fun `without a lock the app is open, and stays so`() {
        val lock = lock()
        assertEquals(LockKind.NONE, lock.kind.value)
        assertFalse(lock.locked.value)
        lock.lock()
        lock.onLeave()
        assertFalse(lock.locked.value)
    }

    @Test
    fun `a PIN opens the app, a wrong one does not, and a new run starts closed`() {
        val lock = lock()
        assertTrue(lock.setSecret(LockKind.PIN, "4821"))
        assertFalse(lock.locked.value)
        lock.lock()
        assertTrue(lock.locked.value)
        assertEquals(AppLock.Attempt.Wrong(0), lock.open("4822"))
        assertTrue(lock.locked.value)
        assertEquals(AppLock.Attempt.Opened, lock.open("4821"))
        assertFalse(lock.locked.value)

        val later = lock()
        assertEquals(LockKind.PIN, later.kind.value)
        assertTrue(later.locked.value)
        assertEquals(AppLock.Attempt.Opened, later.open("4821"))
    }

    @Test
    fun `a password works the same, with any characters`() {
        val lock = lock()
        assertTrue(lock.setSecret(LockKind.PASSWORD, "pâté de 🦆 maison"))
        lock.lock()
        assertEquals(AppLock.Attempt.Wrong(0), lock.open("pâté de 🦆 maiso"))
        assertEquals(AppLock.Attempt.Opened, lock.open("pâté de 🦆 maison"))
    }

    @Test
    fun `what is too short or not a PIN is not taken`() {
        val lock = lock()
        assertFalse(lock.setSecret(LockKind.PIN, "123"))
        assertFalse(lock.setSecret(LockKind.PIN, "12a4"))
        assertFalse(lock.setSecret(LockKind.PASSWORD, "court"))
        assertFalse(lock.setSecret(LockKind.SYSTEM, "123456"))
        assertFalse(lock.setSecret(LockKind.PASSWORD, "x".repeat(129)))
        assertEquals(LockKind.NONE, lock.kind.value)
        assertEquals(setOf("lock_master"), saved.keys)
    }

    @Test
    fun `neither the PIN nor anything simple made from it is stored`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "271828")
        for (value in saved.values) assertFalse(value.contains("271828"))
        // Twice the same PIN does not store twice the same thing.
        val first = saved.toMap()
        assertTrue(lock.setSecret(LockKind.PIN, "271828"))
        assertFalse(first["lock_verifier"] == saved["lock_verifier"])
        assertFalse(first["lock_master"] == saved["lock_master"])
    }

    @Test
    fun `the stored files are of no use on another phone`() {
        lock().setSecret(LockKind.PIN, "4821")
        // The same files, read where the phone's own key is not: even the right PIN fails.
        val elsewhere = lock(phone = "another phone")
        assertTrue(elsewhere.open("4821") is AppLock.Attempt.Wrong)
        assertEquals(AppLock.Attempt.Opened, lock().open("4821"))
    }

    @Test
    fun `wrong attempts are free at first, then cost a wait that doubles`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "4821")
        lock.lock()
        repeat(AppLock.FREE_ATTEMPTS - 1) { assertEquals(AppLock.Attempt.Wrong(0), lock.open("0000")) }
        assertEquals(AppLock.Attempt.Wrong(30_000), lock.open("0000"))
        // Meanwhile nothing is tried, not even the right one, and a new run changes nothing.
        assertEquals(AppLock.Attempt.TooSoon(30_000), lock.open("4821"))
        time += 29_000
        assertEquals(AppLock.Attempt.TooSoon(1_000), lock().open("4821"))
        assertTrue(lock.locked.value)
        time += 1_000
        assertEquals(AppLock.Attempt.Wrong(60_000), lock.open("0000"))
        time += 60_000
        assertEquals(AppLock.Attempt.Wrong(120_000), lock.open("0000"))
        time += 120_000
        assertEquals(AppLock.Attempt.Opened, lock.open("4821"))

        // The right one wipes the slate.
        lock.lock()
        assertEquals(AppLock.Attempt.Wrong(0), lock.open("0000"))
    }

    @Test
    fun `the wait never grows past an hour, even with the clock set far ahead and back`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "4821")
        lock.lock()
        repeat(40) {
            lock.open("0000")
            time += AppLock.MAX_WAIT_MS
        }
        assertEquals(AppLock.Attempt.Wrong(AppLock.MAX_WAIT_MS), lock.open("0000"))
        time -= 10 * 24 * 3_600_000L
        assertEquals(AppLock.MAX_WAIT_MS, lock.waitMs())
    }

    @Test
    fun `the phone's own lock opens only when it is the one chosen`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "4821")
        lock.lock()
        lock.openedBySystem()
        assertTrue(lock.locked.value)

        lock.open("4821")
        lock.setSystem()
        assertEquals(LockKind.SYSTEM, lock().kind.value)
        lock.lock()
        assertTrue(lock.open("4821") is AppLock.Attempt.Wrong)
        assertTrue(lock.locked.value)
        lock.openedBySystem()
        assertFalse(lock.locked.value)
    }

    @Test
    fun `removing the lock leaves nothing behind`() {
        val lock = lock()
        lock.setSecret(LockKind.PASSWORD, "un mot de passe")
        lock.lock()
        lock.open("faux")
        lock.open("un mot de passe")
        lock.clear()
        // Only the master key is left, which the app needs whatever the lock.
        assertEquals(setOf("lock_master"), saved.keys)
        assertFalse(lock().locked.value)
    }

    @Test
    fun `leaving the screen locks, except for a short visit to a screen of the app's own`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "4821")
        lock.onLeave()
        assertTrue(lock.locked.value)
        lock.open("4821")

        // To the scanner and back within the time allowed: still open.
        lock.expectReturn()
        lock.onLeave()
        time += 20_000
        lock.onReturn()
        assertFalse(lock.locked.value)
        // The allowance was for that one visit.
        lock.onLeave()
        assertTrue(lock.locked.value)
        lock.open("4821")

        // Gone for longer: closed on the way back.
        lock.expectReturn()
        lock.onLeave()
        time += AppLock.GRACE_MS
        lock.onReturn()
        assertTrue(lock.locked.value)
    }

    private fun hex(bytes: ByteArray?) = bytes?.joinToString("") { "%02x".format(it) }

    @Test
    fun `without a lock the master key is there at once, the same at every run`() {
        val first = lock()
        assertTrue(first.unsealed.value)
        val key = first.masterKey()!!
        assertEquals(32, key.size)
        val later = lock()
        assertTrue(later.unsealed.value)
        assertEquals(hex(key), hex(later.masterKey()))
    }

    @Test
    fun `with a PIN the master key cannot be had before the PIN is given, then stays`() {
        val lock = lock()
        val key = hex(lock.masterKey())
        assertTrue(lock.setSecret(LockKind.PIN, "4821"))
        // Still there for this run: the user is in.
        assertEquals(key, hex(lock.masterKey()))

        val later = lock()
        assertFalse(later.unsealed.value)
        assertEquals(null, later.masterKey())
        assertEquals(AppLock.Attempt.Wrong(0), later.open("4822"))
        assertFalse(later.unsealed.value)
        assertEquals(null, later.masterKey())
        assertEquals(AppLock.Attempt.Opened, later.open("4821"))
        assertTrue(later.unsealed.value)
        assertEquals(key, hex(later.masterKey()))
        // Closing the screens does not take the key away: messages keep arriving.
        later.lock()
        assertTrue(later.locked.value)
        assertTrue(later.unsealed.value)
        assertEquals(key, hex(later.masterKey()))
    }

    @Test
    fun `with a PIN what is stored gives the master key away to no one, not even this phone`() {
        val lock = lock()
        val key = lock.masterKey()!!
        val open = java.util.Base64.getDecoder().decode(saved.getValue("lock_master"))
        assertEquals(hex(key), hex(open))

        assertTrue(lock.setSecret(LockKind.PASSWORD, "correct horse"))
        val sealed = java.util.Base64.getDecoder().decode(saved.getValue("lock_master"))
        assertEquals(12 + 32 + 16, sealed.size)
        assertFalse(hex(sealed)!!.contains(hex(key)!!))
        // Nothing stored is the key that opens it, nor leads to it without the password.
        for (value in saved.values) assertFalse(value.contains(java.util.Base64.getEncoder().encodeToString(key)))
        assertEquals(null, lock("another phone").also { it.open("correct horse") }.masterKey())
    }

    @Test
    fun `changing or removing the lock keeps the same master key`() {
        val lock = lock()
        val key = hex(lock.masterKey())
        assertTrue(lock.setSecret(LockKind.PIN, "4821"))
        assertTrue(lock.setSecret(LockKind.PASSWORD, "correct horse"))
        val withPassword = lock()
        assertEquals(AppLock.Attempt.Wrong(0), withPassword.open("4821"))
        assertEquals(AppLock.Attempt.Opened, withPassword.open("correct horse"))
        assertEquals(key, hex(withPassword.masterKey()))

        withPassword.setSystem()
        val withSystem = lock()
        assertTrue(withSystem.locked.value)
        assertEquals(key, hex(withSystem.masterKey()))

        withSystem.openedBySystem()
        withSystem.clear()
        assertEquals(key, hex(lock().masterKey()))
    }

    @Test
    fun `a lock cannot be set or removed by someone who is not in`() {
        lock().setSecret(LockKind.PIN, "4821")
        val later = lock()
        assertFalse(later.setSecret(LockKind.PIN, "0000"))
        later.clear()
        later.setSystem()
        assertEquals(LockKind.PIN, lock().kind.value)
        assertEquals(AppLock.Attempt.Opened, lock().open("4821"))
    }

    @Test
    fun `a master key that can no longer be read is replaced, not left missing`() {
        val lock = lock()
        val key = hex(lock.masterKey())
        saved["lock_master"] = "not what was stored"
        val later = lock()
        assertTrue(later.unsealed.value)
        assertEquals(32, later.masterKey()!!.size)
        assertFalse(key == hex(later.masterKey()))
    }
}
