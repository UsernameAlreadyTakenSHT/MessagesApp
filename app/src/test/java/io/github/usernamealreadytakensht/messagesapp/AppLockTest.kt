package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertArrayEquals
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
    private fun lock(phone: String = "this phone") = AppLock(settings, bound(phone), now = { time }, uptime = { time }, memoryKib = 64)

    @Test
    fun `a door has its own code, which opens that place and no other`() {
        val lock = lock()
        assertTrue(lock.setSecret(LockKind.PIN, "4821"))
        val master = lock.masterKey()!!
        assertTrue(lock.setDoor("attic", "7733"))
        assertEquals(setOf("attic"), lock.doors.value)
        lock.lock()

        // From the place everyone sees: the door's code leads elsewhere, and opens nothing here.
        val away = lock.open("7733") as AppLock.Attempt.Elsewhere
        assertEquals("attic", away.door)
        assertArrayEquals(master, away.master)
        assertTrue(lock.locked.value)
        assertEquals(AppLock.Attempt.Opened, lock.open("4821"))

        // From behind the door: its code opens, the usual one leads back out.
        lock.lock()
        val back = lock.open("4821", here = "attic") as AppLock.Attempt.Elsewhere
        assertEquals(null, back.door)
        assertTrue(lock.locked.value)
        assertEquals(AppLock.Attempt.Opened, lock.open("7733", here = "attic"))
        assertFalse(lock.locked.value)
    }

    @Test
    fun `a door opens what is stored after a restart, as the usual code does`() {
        val first = lock()
        assertTrue(first.setSecret(LockKind.PASSWORD, "correct horse"))
        val master = first.masterKey()!!
        assertTrue(first.setDoor("attic", "battery staple"))

        val later = lock()
        assertFalse(later.unsealed.value)
        assertEquals(AppLock.Attempt.Opened, later.open("battery staple", here = "attic"))
        assertTrue(later.unsealed.value)
        assertArrayEquals(master, later.masterKey())

        // And a run that starts elsewhere is given the key to go on with, without being opened.
        val other = lock()
        val away = other.open("battery staple") as AppLock.Attempt.Elsewhere
        assertFalse(other.unsealed.value)
        val next = lock()
        next.takeOver(away.master)
        assertTrue(next.unsealed.value)
        assertFalse(next.locked.value)
        assertArrayEquals(master, next.masterKey())
    }

    @Test
    fun `a door's code is none that already opens something, and outlives a change of PIN`() {
        val lock = lock()
        assertTrue(lock.setSecret(LockKind.PIN, "4821"))
        assertTrue(lock.setDuress("9999"))
        assertFalse(lock.setDoor("attic", "4821"))
        assertFalse(lock.setDoor("attic", "9999"))
        assertFalse(lock.setDoor("attic", "12"))
        assertTrue(lock.setDoor("attic", "7733"))
        assertFalse(lock.setDoor("cellar", "7733"))
        assertTrue(lock.setDoor("cellar", "5511"))
        // Nor can what opens a door become what opens the app, or what erases it.
        assertFalse(lock.setSecret(LockKind.PIN, "7733"))
        assertFalse(lock.setDuress("5511"))

        assertTrue(lock.setSecret(LockKind.PIN, "1357"))
        assertEquals(setOf("attic", "cellar"), lock.doors.value)
        lock.lock()
        assertEquals("cellar", (lock.open("5511") as AppLock.Attempt.Elsewhere).door)
        assertEquals(AppLock.Attempt.Wrong(0), lock.open("4821"))

        lock.open("1357")
        lock.removeDoor("cellar")
        lock.lock()
        assertEquals(AppLock.Attempt.Wrong(0), lock.open("5511"))
        assertEquals("attic", (lock.open("7733") as AppLock.Attempt.Elsewhere).door)
    }

    @Test
    fun `doors go with the lock they stand on, and with a code that can no longer be typed`() {
        val lock = lock()
        assertFalse(lock.setDoor("attic", "7733"))
        assertTrue(lock.setSecret(LockKind.PASSWORD, "correct horse"))
        assertTrue(lock.setDoor("attic", "battery staple"))
        assertTrue(lock.setDoor("cellar", "246810"))
        // Digits alone from now on: only the door that is digits stays.
        assertTrue(lock.setSecret(LockKind.PIN, "4821"))
        assertEquals(setOf("cellar"), lock.doors.value)

        lock.clear()
        assertEquals(emptySet<String>(), lock.doors.value)
        assertTrue(lock.setSecret(LockKind.PIN, "4821"))
        lock.lock()
        assertEquals(AppLock.Attempt.Wrong(0), lock.open("246810"))
    }

    @Test
    fun `the key is only handed over while the screens are open`() {
        val lock = lock()
        assertTrue(lock.setSecret(LockKind.PIN, "4821"))
        val master = lock.masterKey()!!
        assertArrayEquals(master, lock.handOver())
        lock.lock()
        assertEquals(null, lock.handOver())

        // A run that takes over is open, and reads what the other wrote.
        val next = lock()
        assertTrue(next.locked.value)
        next.takeOver(master)
        assertFalse(next.locked.value)
        assertArrayEquals(master, next.masterKey())
        // Nothing to take over with: it stays closed.
        val closed = lock()
        closed.takeOver(null)
        assertTrue(closed.locked.value)
    }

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
    fun `setting the clock ahead shortens no wait, and a phone that starts again waits anew`() {
        var clock = 1_000_000L
        var up = 5_000L
        var run = 1
        val lock = AppLock(settings, bound("this phone"), now = { clock }, uptime = { up }, boot = { run }, memoryKib = 64)
        lock.setSecret(LockKind.PIN, "4821")
        lock.lock()
        var wait = 0L
        while (wait == 0L) wait = (lock.open("0000") as AppLock.Attempt.Wrong).waitMs
        clock += 10 * 24 * 3_600_000L
        assertEquals(wait, lock.waitMs())
        assertEquals(AppLock.Attempt.TooSoon(wait), lock.open("4821"))
        up += wait / 2
        assertEquals(wait - wait / 2, lock.waitMs())
        // Started again: how long it was up before says nothing of the time that went by.
        run = 2
        up = 100L
        assertEquals(wait, lock.waitMs())
        up += wait
        assertEquals(0L, lock.waitMs())
        assertTrue(lock.open("4821") is AppLock.Attempt.Opened)
    }

    @Test
    fun `a master key that could only not be asked for is left as it is`() {
        val master = AppLock(settings, bound("this phone"), memoryKib = 64).masterKey()!!
        val kept = HashMap(saved)
        val busy = runCatching {
            AppLock(settings, bound("this phone"), reveal = { throw IllegalStateException("The Keystore cannot be asked") }, memoryKib = 64)
        }
        assertTrue(busy.exceptionOrNull() is IllegalStateException)
        assertEquals(kept, saved)
        assertArrayEquals(master, AppLock(settings, bound("this phone"), memoryKib = 64).masterKey())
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

    @Test
    fun `the duress code erases what the lock holds, and what was stored can never be read again`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "4821")
        val key = hex(lock.masterKey())
        // Not the one that opens, nor something that is not a PIN.
        assertFalse(lock.setDuress("4821"))
        assertFalse(lock.setDuress("12"))
        assertFalse(lock.duress.value)
        assertTrue(lock.setDuress("9999"))
        assertTrue(lock.duress.value)
        // The real one still opens, and the duress code is still there at the next run.
        lock.lock()
        assertEquals(AppLock.Attempt.Opened, lock.open("4821"))

        val later = lock()
        assertTrue(later.duress.value)
        assertEquals(AppLock.Attempt.Erase, later.open("9999"))
        assertTrue(saved.isEmpty())
        assertEquals(null, later.masterKey())

        // What comes next starts from nothing: no lock, and another master key.
        val after = lock()
        assertEquals(LockKind.NONE, after.kind.value)
        assertFalse(after.duress.value)
        assertFalse(key == hex(after.masterKey()))
    }

    @Test
    fun `the duress code works even while attempts must wait, and with the app already open`() {
        val lock = lock()
        lock.setSecret(LockKind.PASSWORD, "correct horse")
        assertTrue(lock.setDuress("battery staple"))
        lock.lock()
        repeat(AppLock.FREE_ATTEMPTS) { lock.open("nope nope") }
        assertEquals(AppLock.Attempt.TooSoon(30_000), lock.open("correct horse"))
        assertEquals(AppLock.Attempt.Erase, lock.open("battery staple"))
        assertTrue(saved.isEmpty())
        assertEquals(null, lock.masterKey())
    }

    @Test
    fun `a new PIN or another lock leaves no duress code behind`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "4821")
        lock.setDuress("9999")
        lock.setEraseAfter(10)
        lock.setSecret(LockKind.PIN, "1357")
        assertFalse(lock.duress.value)
        assertEquals(10, lock.eraseAfter.value)
        lock.lock()
        assertEquals(AppLock.Attempt.Wrong(0, 9), lock.open("9999"))
        assertEquals(AppLock.Attempt.Opened, lock.open("1357"))

        lock.setDuress("9999")
        lock.clearDuress()
        assertFalse(lock().duress.value)
        lock.setDuress("9999")
        lock.clear()
        assertFalse(lock.duress.value)
        assertEquals(0, lock.eraseAfter.value)
        assertFalse(lock().duress.value)
        assertEquals(0, lock().eraseAfter.value)
        // Without a PIN or password there is nothing to count.
        lock.setEraseAfter(5)
        assertEquals(0, lock.eraseAfter.value)
        assertFalse(lock.setDuress("9999"))
    }

    @Test
    fun `one wrong attempt too many erases, if asked, and the count is told on the way`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "4821")
        val key = hex(lock.masterKey())
        lock.setEraseAfter(7)
        assertEquals(null, lock.triesLeft())
        lock.lock()
        assertEquals(AppLock.Attempt.Wrong(0, 6), lock.open("0000"))
        assertEquals(6, lock().triesLeft())
        // The right one wipes the slate.
        assertEquals(AppLock.Attempt.Opened, lock.open("4821"))
        assertEquals(null, lock.triesLeft())
        lock.lock()
        repeat(4) { lock.open("0000") }
        assertEquals(AppLock.Attempt.Wrong(30_000, 2), lock.open("0000"))
        // What is tried too early is not tried, and does not count.
        assertEquals(AppLock.Attempt.TooSoon(30_000), lock.open("0000"))
        time += 30_000
        assertEquals(AppLock.Attempt.Wrong(60_000, 1), lock.open("0000"))
        time += 60_000
        assertEquals(key, hex(lock.masterKey()))
        assertEquals(AppLock.Attempt.Erase, lock().open("0000"))
        assertTrue(saved.isEmpty())
        assertFalse(key == hex(lock().masterKey()))
    }

    @Test
    fun `without being asked, wrong attempts never erase`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "4821")
        lock.lock()
        repeat(30) {
            assertTrue(lock.open("0000") is AppLock.Attempt.Wrong)
            time += AppLock.MAX_WAIT_MS
        }
        assertEquals(AppLock.Attempt.Opened, lock.open("4821"))
    }

    @Test
    fun `with a time allowed unused, the app locks after that long and not on leaving`() {
        val lock = lock()
        lock.setSecret(LockKind.PIN, "4821")
        lock.setAutoLock(60_000)
        assertEquals(60_000L, lock().autoLockMs.value)

        // Left and back within the time: still open.
        lock.onLeave()
        assertFalse(lock.locked.value)
        time += 59_000
        lock.onReturn()
        assertFalse(lock.locked.value)
        // Still unused a moment later: closed, on screen or not.
        time += 1_000
        lock.checkIdle()
        assertTrue(lock.locked.value)

        // Using it starts the count again.
        lock.open("4821")
        time += 50_000
        lock.used()
        time += 50_000
        lock.checkIdle()
        assertFalse(lock.locked.value)
        // Gone for longer: closed on the way back.
        lock.onLeave()
        time += 60_000
        lock.onReturn()
        assertTrue(lock.locked.value)

        // A visit to a screen of the app's own counts as using it.
        lock.open("4821")
        time += 50_000
        lock.expectReturn()
        lock.onLeave()
        time += 50_000
        lock.onReturn()
        assertFalse(lock.locked.value)

        // Back to locking on leaving.
        lock.setAutoLock(0)
        time += 3_600_000
        lock.checkIdle()
        assertFalse(lock.locked.value)
        lock.onLeave()
        assertTrue(lock.locked.value)
    }
}
