package io.github.usernamealreadytakensht.messagesapp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What it takes to open the app. */
enum class LockKind {
    NONE,

    /** Digits chosen for this app. */
    PIN,

    /** A password chosen for this app. */
    PASSWORD,

    /** Whatever unlocks the phone: fingerprint, face, or its own PIN, pattern or password. */
    SYSTEM,
}

/** Where the lock keeps its settings. Writing null removes a value; a write is lasting at once. */
interface LockSettings {
    fun read(key: String): String?

    fun write(values: Map<String, String?>)
}

/**
 * Keeps the app closed until the user proves who they are, and holds the key everything the
 * app stores is encrypted under, the master key.
 *
 * With a PIN or a password the master key is itself kept encrypted under a key made from that
 * secret: after the app starts, until the secret is given once, nothing the app stores can be
 * read, by the app or by anyone, so no message can be received either. Once given, the master
 * key stays in memory for as long as the app runs: closing the screens again does not take it
 * away, and messages keep arriving behind them as they do behind the phone's own lock.
 *
 * With no lock, or with the phone's own, the master key is only protected by [protect], which
 * is this phone's doing: the app can always read what it stores.
 *
 * A PIN or password is never stored. It is stretched with Argon2id, which makes every guess
 * slow, then passed through [bind], a function only this phone can compute: someone with a
 * copy of the app's files cannot try guesses elsewhere. Guesses made here are slowed down too,
 * more and more after the first few. All the same a secret is only as good as it is hard to
 * guess: whoever can make this phone run [bind] at will gets through four digits quickly.
 *
 * There is no way around a forgotten PIN or password short of erasing the app's data.
 *
 * Two things make [open] say that everything is to be erased, if the user asked for them: a
 * second PIN or password, the duress code, given in place of the real one, and one wrong
 * attempt too many. The lock forgets its own keys on the spot, which alone leaves all that
 * the app stored unreadable; erasing the rest is for who called.
 *
 * Besides the PIN or password there can be others, each the door to one place of the app, see
 * [setDoor]: given on the lock screen, such a code opens that place and no other, and the
 * usual one never opens it. A door holds a copy of the master key under a key made from its
 * code, so that it opens after a restart like the usual one does. Doors have a salt of their
 * own and outlive a change of PIN or password. They are no secret to whoever reads the app's
 * files: only to whoever looks at its screens.
 */
class AppLock(
    private val settings: LockSettings,
    private val bind: (ByteArray) -> ByteArray,
    /** Encrypts with a key that never leaves this phone. */
    private val protect: (ByteArray) -> ByteArray = { it },
    /**
     * Undoes [protect]; null if what it protected is lost for good. It throws when it could
     * only not be asked: a master key is never replaced because of that.
     */
    private val reveal: (ByteArray) -> ByteArray? = { it },
    private val now: () -> Long = System::currentTimeMillis,
    /** A time that only goes forward, whatever the clock is set to: what idleness is measured with. */
    private val uptime: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Which run of the phone this is: [uptime] starts over with each. */
    private val boot: () -> Int = { 0 },
    private val memoryKib: Int = MEMORY_KIB,
) {
    private val _kind = MutableStateFlow(
        settings.read(KEY_KIND)?.let { saved -> LockKind.entries.firstOrNull { it.name == saved } } ?: LockKind.NONE
    )

    /** What the user chose. */
    val kind: StateFlow<LockKind> = _kind.asStateFlow()

    // A new process starts closed: nothing says who is holding the phone.
    private val _locked = MutableStateFlow(_kind.value != LockKind.NONE)

    /** Whether the screens are closed right now. */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** The master key, once it could be read; with a PIN or password, not before [open]. */
    private var master: ByteArray? =
        if (_kind.value == LockKind.PIN || _kind.value == LockKind.PASSWORD) null else readMaster(null) ?: newMaster(null)

    private val _unsealed = MutableStateFlow(master != null)

    /** Whether what the app stores can be read. Once true, stays so until the app stops. */
    val unsealed: StateFlow<Boolean> = _unsealed.asStateFlow()

    /** A copy of the master key, or null while what the app stores cannot be read. */
    @Synchronized
    fun masterKey(): ByteArray? = master?.copyOf()

    /** Reads the stored master key, which is under [key] if there is a PIN or password. */
    private fun readMaster(key: ByteArray?): ByteArray? = unwrap(settings.read(KEY_MASTER), key)

    /** Reads a master key written down by [record]. */
    private fun unwrap(stored: String?, key: ByteArray?): ByteArray? {
        val record = stored?.let(::decode)?.let(reveal) ?: return null
        val found = if (key == null) record else try {
            aes(Cipher.DECRYPT_MODE, key, record.copyOf(NONCE_BYTES)).doFinal(record, NONCE_BYTES, record.size - NONCE_BYTES)
        } catch (_: GeneralSecurityException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        return found.takeIf { it.size == MASTER_BYTES }
    }

    /** How [master] is written down: as it is, or under [key] if there is a PIN or password. */
    private fun record(master: ByteArray, key: ByteArray?): String {
        if (key == null) return encode(protect(master))
        val nonce = ByteArray(NONCE_BYTES).also { SecureRandom().nextBytes(it) }
        return encode(protect(nonce + aes(Cipher.ENCRYPT_MODE, key, nonce).doFinal(master)))
    }

    private fun aes(mode: Int, key: ByteArray, nonce: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding")
        .apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)) }

    /** There is no master key that can be read: what it protected is lost, a new one starts. */
    private fun newMaster(key: ByteArray?): ByteArray {
        val fresh = ByteArray(MASTER_BYTES).also { SecureRandom().nextBytes(it) }
        settings.write(mapOf(KEY_MASTER to record(fresh, key)))
        return fresh
    }

    private val _autoLockMs = MutableStateFlow(settings.read(KEY_AUTO_LOCK)?.toLongOrNull()?.coerceAtLeast(0) ?: 0L)

    /** How long the app may go unused before it locks by itself; 0 to lock when it is left. */
    val autoLockMs: StateFlow<Long> = _autoLockMs.asStateFlow()

    private val _eraseAfter = MutableStateFlow(settings.read(KEY_ERASE_AFTER)?.toIntOrNull()?.coerceAtLeast(0) ?: 0)

    /** How many wrong attempts in a row erase everything; 0 for never. */
    val eraseAfter: StateFlow<Int> = _eraseAfter.asStateFlow()

    private val _duress = MutableStateFlow(settings.read(KEY_DURESS) != null)

    /** Whether there is a duress code. */
    val duress: StateFlow<Boolean> = _duress.asStateFlow()

    fun setAutoLock(ms: Long) {
        settings.write(mapOf(KEY_AUTO_LOCK to ms.takeIf { it > 0 }?.toString()))
        _autoLockMs.value = ms.coerceAtLeast(0)
        used()
    }

    /** Has [tries] wrong attempts in a row erase everything; 0 for never. Only with a PIN or password. */
    @Synchronized
    fun setEraseAfter(tries: Int) {
        if (master == null || !hasSecret()) return
        settings.write(mapOf(KEY_ERASE_AFTER to tries.takeIf { it > 0 }?.toString()))
        _eraseAfter.value = tries.coerceAtLeast(0)
    }

    /**
     * Makes [secret] the duress code: given in place of the PIN or password, it erases
     * everything. False if it is not acceptable, or is the very one that opens.
     * Slow on purpose, like [open].
     */
    @Synchronized
    fun setDuress(secret: String): Boolean {
        if (master == null || !isAcceptable(_kind.value, secret)) return false
        val salt = settings.read(KEY_SALT)?.let(::decode) ?: return false
        val derived = derive(secret, salt)
        derived.key.fill(0)
        if (MessageDigest.isEqual(derived.verifier, settings.read(KEY_VERIFIER)?.let(::decode))) return false
        deriveDoor(secret)?.let { asDoor ->
            asDoor.key.fill(0)
            if (doorOf(asDoor) != null) return false
        }
        settings.write(mapOf(KEY_DURESS to encode(derived.duress)))
        _duress.value = true
        return true
    }

    @Synchronized
    fun clearDuress() {
        if (master == null) return
        settings.write(mapOf(KEY_DURESS to null))
        _duress.value = false
    }

    private fun hasSecret() = _kind.value == LockKind.PIN || _kind.value == LockKind.PASSWORD

    private fun doorNames(): List<String> = settings.read(KEY_DOORS)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()

    private val _doors = MutableStateFlow(doorNames().toSet())

    /** The places that have a door of their own, by the name each was given. */
    val doors: StateFlow<Set<String>> = _doors.asStateFlow()

    /** A door as it is written down: whether its code is digits alone, what tells it is the right one, the master key under it. */
    private class Door(val digits: Boolean, val verifier: ByteArray, val master: String)

    private fun door(name: String): Door? {
        val parts = settings.read(KEY_DOOR + name)?.split(':') ?: return null
        if (parts.size != 3) return null
        return Door(parts[0] == "1", decode(parts[1]) ?: return null, parts[2])
    }

    /** What [secret] gives as the code of a door, if there can be doors at all. */
    private fun deriveDoor(secret: String): Derived? {
        val salt = settings.read(KEY_DOOR_SALT)?.let(::decode) ?: return null
        val bound = bound(secret, salt)
        return Derived(hmac(bound, "MessagesApp lock: door check"), hmac(bound, "MessagesApp lock: door key"), ByteArray(0))
            .also { bound.fill(0) }
    }

    /** The door [derived] opens, if any. */
    private fun doorOf(derived: Derived?): String? =
        if (derived == null) null else doorNames().firstOrNull { name -> MessageDigest.isEqual(door(name)?.verifier, derived.verifier) }

    /**
     * Gives the place called [name] a door: [secret], of the same sort as the PIN or password,
     * then opens it and nothing else. False if it is not acceptable, or already opens
     * something: the app, another door, or the erasing. Slow on purpose, like [open].
     */
    @Synchronized
    fun setDoor(name: String, secret: String): Boolean {
        val master = master ?: return false
        if (!hasSecret() || !isAcceptable(_kind.value, secret) || name.isEmpty() || ',' in name) return false
        val usual = settings.read(KEY_SALT)?.let(::decode)?.let { derive(secret, it) } ?: return false
        usual.key.fill(0)
        if (MessageDigest.isEqual(usual.verifier, settings.read(KEY_VERIFIER)?.let(::decode))) return false
        if (MessageDigest.isEqual(usual.duress, settings.read(KEY_DURESS)?.let(::decode))) return false
        if (settings.read(KEY_DOOR_SALT) == null) {
            settings.write(mapOf(KEY_DOOR_SALT to encode(ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) })))
        }
        val derived = deriveDoor(secret) ?: return false
        val taken = doorOf(derived)
        if (taken != null && taken != name) {
            derived.key.fill(0)
            return false
        }
        val digits = if (secret.all { it in '0'..'9' }) "1" else "0"
        settings.write(mapOf(
            KEY_DOOR + name to "$digits:${encode(derived.verifier)}:${record(master, derived.key)}",
            KEY_DOORS to (doorNames() - name + name).joinToString(","),
        ))
        derived.key.fill(0)
        _doors.value = doorNames().toSet()
        return true
    }

    /** The place called [name] has no door any more. */
    @Synchronized
    fun removeDoor(name: String) {
        if (name !in doorNames()) return
        settings.write(mapOf(KEY_DOOR + name to null, KEY_DOORS to (doorNames() - name).joinToString(",").ifEmpty { null }))
        _doors.value = doorNames().toSet()
    }

    /** What removes every door, to be written with the rest of a change. */
    private fun noDoors(): Map<String, String?> =
        doorNames().associate { KEY_DOOR + it to null } + mapOf(KEY_DOORS to null, KEY_DOOR_SALT to null)

    /**
     * The master key, for the app to start again without asking who is there once more: only
     * while the screens are open. Null otherwise.
     */
    @Synchronized
    fun handOver(): ByteArray? = if (_locked.value) null else master?.copyOf()

    /**
     * The app starts again where another run of it left: with [master] as that run gave it by
     * [handOver] or [open], and the screens open. For a lock that needs no secret, [master]
     * is not needed either.
     */
    @Synchronized
    fun takeOver(master: ByteArray?) {
        if (this.master == null) {
            if (master == null || master.size != MASTER_BYTES) return
            this.master = master.copyOf()
            _unsealed.value = true
        }
        used()
        _locked.value = false
    }

    /** How many attempts are left before everything is erased; null if none was wrong, or nothing ever is. */
    fun triesLeft(): Int? {
        val limit = _eraseAfter.value
        val failures = settings.read(KEY_FAILURES)?.toIntOrNull() ?: 0
        return if (limit > 0 && failures > 0) (limit - failures).coerceAtLeast(1) else null
    }

    /** Forgets every key the lock holds: nothing the app stored can be read again, by anyone. */
    private fun forget() {
        settings.write(ALL_KEYS.associateWith { null } + noDoors())
        _doors.value = emptySet()
        master?.fill(0)
        master = null
    }

    /** The outcome of an attempt to open with a PIN or password. */
    sealed interface Attempt {
        data object Opened : Attempt

        /** Not the right one. The next attempt must wait [waitMs]; [left] more before everything is erased, if ever. */
        data class Wrong(val waitMs: Long, val left: Int? = null) : Attempt

        /**
         * The duress code was given, or one wrong attempt too many made: the lock forgot its
         * keys, and everything the app holds is to be erased.
         */
        data object Erase : Attempt

        /** Too early after wrong ones: nothing was tried. */
        data class TooSoon(val waitMs: Long) : Attempt

        /**
         * The right code, for another place than the one that is open: [door], or what has no
         * door when null. Nothing was opened here. [master] is for the app to start again
         * there, see [takeOver].
         */
        class Elsewhere(val door: String?, val master: ByteArray) : Attempt
    }

    /** Locks with a PIN or a password from now on. False if [secret] is not acceptable. */
    @Synchronized
    fun setSecret(kind: LockKind, secret: String): Boolean {
        if (!isAcceptable(kind, secret)) return false
        // Only someone who is in can change the lock.
        val master = master ?: return false
        // What already opens a door cannot open the app as well.
        deriveDoor(secret)?.let { asDoor ->
            asDoor.key.fill(0)
            if (doorOf(asDoor) != null) return false
        }
        // A door whose code cannot be typed where digits alone can is no door any more.
        if (kind == LockKind.PIN) doorNames().filter { door(it)?.digits != true }.forEach(::removeDoor)
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val derived = derive(secret, salt)
        settings.write(mapOf(
            KEY_KIND to kind.name,
            KEY_SALT to encode(salt),
            KEY_VERIFIER to encode(derived.verifier),
            KEY_MASTER to record(master, derived.key),
            KEY_FAILURES to null,
            KEY_RETRY_AT to null, KEY_RETRY_BOOT to null,
            // Made from the secret this one replaces: to be chosen again.
            KEY_DURESS to null,
        ))
        derived.key.fill(0)
        _kind.value = kind
        _duress.value = false
        return true
    }

    /** Locks with whatever unlocks the phone from now on. */
    @Synchronized
    fun setSystem() {
        val master = master ?: return
        settings.write(mapOf(KEY_KIND to LockKind.SYSTEM.name, KEY_SALT to null, KEY_VERIFIER to null,
            KEY_MASTER to record(master, null), KEY_FAILURES to null, KEY_RETRY_AT to null, KEY_RETRY_BOOT to null,
            KEY_DURESS to null, KEY_ERASE_AFTER to null) + noDoors())
        _doors.value = emptySet()
        _kind.value = LockKind.SYSTEM
        _duress.value = false
        _eraseAfter.value = 0
        used()
    }

    /** No lock any more. */
    @Synchronized
    fun clear() {
        val master = master ?: return
        settings.write(mapOf(KEY_KIND to null, KEY_SALT to null, KEY_VERIFIER to null,
            KEY_MASTER to record(master, null), KEY_FAILURES to null, KEY_RETRY_AT to null, KEY_RETRY_BOOT to null,
            KEY_DURESS to null, KEY_ERASE_AFTER to null) + noDoors())
        _doors.value = emptySet()
        _kind.value = LockKind.NONE
        _duress.value = false
        _eraseAfter.value = 0
        _locked.value = false
    }

    /** Closes the screens, if there is a lock. */
    fun lock() {
        if (_kind.value != LockKind.NONE) _locked.value = true
    }

    /** The phone vouched for the user. Only counts when that is the lock chosen. */
    fun openedBySystem() {
        if (_kind.value != LockKind.SYSTEM) return
        used()
        _locked.value = false
    }

    /**
     * How long before a PIN or password may be tried again; 0 if right away. Counted in time
     * that only goes forward: setting the clock ahead shortens nothing. A phone that started
     * again since, or a wait written down by the clock as earlier versions did, waits anew.
     */
    fun waitMs(): Long {
        val at = settings.read(KEY_RETRY_AT)?.toLongOrNull() ?: return 0L
        val wait = waitAfter(settings.read(KEY_FAILURES)?.toIntOrNull() ?: 0)
        val left = at - uptime()
        if (settings.read(KEY_RETRY_BOOT)?.toIntOrNull() != boot() || left > wait) {
            settings.write(mapOf(KEY_RETRY_AT to (uptime() + wait).toString(), KEY_RETRY_BOOT to boot().toString()))
            return wait
        }
        return left.coerceAtLeast(0L)
    }

    /** The wait that [failures] wrong attempts in a row call for. */
    private fun waitAfter(failures: Int): Long =
        if (failures < FREE_ATTEMPTS) 0L else (FIRST_WAIT_MS shl (failures - FREE_ATTEMPTS).coerceAtMost(20)).coerceAtMost(MAX_WAIT_MS)

    /**
     * Tries to open with [secret]. Slow on purpose: not to be called on the main thread.
     *
     * [here] is the door of the place that is open behind the screens, or null when that
     * place has none. The code of another place opens nothing here, see [Attempt.Elsewhere].
     */
    @Synchronized
    fun open(secret: String, here: String? = null): Attempt {
        val kind = _kind.value
        if (kind != LockKind.PIN && kind != LockKind.PASSWORD) return Attempt.Wrong(0)
        val waiting = waitMs()
        val salt = settings.read(KEY_SALT)?.let(::decode)
        val expected = settings.read(KEY_VERIFIER)?.let(::decode)
        val derived = salt?.let { derive(secret, it) }
        // Worked out whatever the rest says: how long an attempt takes tells nothing of it.
        val asDoor = deriveDoor(secret)
        // The duress code is taken at any time, even while attempts must wait: guessing it
        // gains nothing but the erasing.
        val duress = settings.read(KEY_DURESS)?.let(::decode)
        if (derived != null && duress != null && MessageDigest.isEqual(derived.duress, duress)) {
            derived.key.fill(0)
            forget()
            return Attempt.Erase
        }
        if (waiting > 0) {
            derived?.key?.fill(0)
            asDoor?.key?.fill(0)
            return Attempt.TooSoon(waiting)
        }
        if (derived != null && expected != null && MessageDigest.isEqual(derived.verifier, expected)) {
            asDoor?.key?.fill(0)
            settings.write(mapOf(KEY_FAILURES to null, KEY_RETRY_AT to null, KEY_RETRY_BOOT to null))
            val found = master ?: readMaster(derived.key) ?: newMaster(derived.key)
            derived.key.fill(0)
            // Behind a door, the usual code is the code of another place.
            if (here != null && here in doorNames()) return Attempt.Elsewhere(null, found.copyOf())
            return opened(found)
        }
        derived?.key?.fill(0)
        val name = doorOf(asDoor)
        val found = if (name == null || asDoor == null) null else master ?: unwrap(door(name)?.master, asDoor.key)
        asDoor?.key?.fill(0)
        if (name != null && found != null) {
            settings.write(mapOf(KEY_FAILURES to null, KEY_RETRY_AT to null, KEY_RETRY_BOOT to null))
            return if (name == here) opened(found) else Attempt.Elsewhere(name, found.copyOf())
        }
        val failures = (settings.read(KEY_FAILURES)?.toIntOrNull() ?: 0) + 1
        val limit = _eraseAfter.value
        if (limit > 0 && failures >= limit) {
            forget()
            return Attempt.Erase
        }
        val wait = waitAfter(failures)
        settings.write(
            mapOf(
                KEY_FAILURES to failures.toString(), KEY_RETRY_AT to (uptime() + wait).toString(),
                KEY_RETRY_BOOT to boot().toString(),
            )
        )
        return Attempt.Wrong(wait, if (limit > 0) limit - failures else null)
    }

    private fun opened(found: ByteArray): Attempt {
        if (master == null) {
            master = found
            _unsealed.value = true
        }
        used()
        _locked.value = false
        return Attempt.Opened
    }

    /** When the app was last used, on the clock of [uptime]. */
    @Volatile
    private var usedAt = uptime()

    /** The user is doing something with the app right now. */
    fun used() {
        usedAt = uptime()
    }

    /** Locks if the app went unused for longer than the user allows. Asked now and then, and on the way back. */
    fun checkIdle() {
        val allowed = _autoLockMs.value
        if (allowed > 0 && !_locked.value && uptime() - usedAt >= allowed) lock()
    }

    /** Until when leaving the screen does not lock, see [expectReturn]; 0 for no such time. */
    @Volatile
    private var graceUntil = 0L

    /**
     * The app is about to show a screen of its own that takes the place of the main one, like
     * the code scanner: coming back from it shortly does not ask to unlock again.
     */
    fun expectReturn() {
        graceUntil = now() + GRACE_MS
    }

    /** The main screen went out of sight. With a time allowed unused, that time decides alone. */
    fun onLeave() {
        if (_autoLockMs.value == 0L && now() >= graceUntil) lock()
    }

    /** The main screen is back in sight. */
    fun onReturn() {
        val expected = graceUntil != 0L && now() < graceUntil
        if (_autoLockMs.value == 0L) {
            if (graceUntil != 0L && !expected) lock()
        } else {
            // On a screen of the app's own, the app was in use.
            if (expected) used()
            checkIdle()
        }
        graceUntil = 0L
    }

    /**
     * What a PIN or password gives: [verifier] tells whether it is the right one, [key] opens
     * the master key, [duress] tells whether it is the duress code.
     */
    private class Derived(val verifier: ByteArray, val key: ByteArray, val duress: ByteArray)

    private fun derive(secret: String, salt: ByteArray): Derived {
        val bound = bound(secret, salt)
        // Unrelated values: what is stored must say nothing about the key.
        return Derived(
            hmac(bound, "MessagesApp lock: check"),
            hmac(bound, "MessagesApp lock: key"),
            hmac(bound, "MessagesApp lock: duress"),
        ).also { bound.fill(0) }
    }

    private fun hmac(key: ByteArray, purpose: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(purpose.toByteArray())

    private fun bound(secret: String, salt: ByteArray): ByteArray {
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(memoryKib)
            .withIterations(ITERATIONS)
            .withParallelism(1)
            .build()
        val stretched = ByteArray(32)
        Argon2BytesGenerator().apply { init(parameters) }.generateBytes(secret.toCharArray(), stretched)
        return bind(stretched).also { stretched.fill(0) }
    }

    companion object {
        const val MIN_PIN_LENGTH = 4
        const val MIN_PASSWORD_LENGTH = 6
        const val MAX_SECRET_LENGTH = 128

        /** Wrong attempts that cost nothing; from the next one on, the wait doubles each time. */
        const val FREE_ATTEMPTS = 5
        const val FIRST_WAIT_MS = 30_000L
        const val MAX_WAIT_MS = 3_600_000L
        const val GRACE_MS = 120_000L

        /** Argon2id with 19 MiB and 2 passes, as OWASP recommends at the least. */
        const val MEMORY_KIB = 19_456
        private const val ITERATIONS = 2
        private const val SALT_BYTES = 16

        private const val KEY_KIND = "lock_kind"
        private const val KEY_SALT = "lock_salt"
        private const val KEY_VERIFIER = "lock_verifier"
        private const val KEY_MASTER = "lock_master"
        private const val MASTER_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val KEY_FAILURES = "lock_failures"
        private const val KEY_RETRY_AT = "lock_retry_at"
        private const val KEY_RETRY_BOOT = "lock_retry_boot"
        private const val KEY_AUTO_LOCK = "lock_after_ms"
        private const val KEY_ERASE_AFTER = "lock_erase_after"
        private const val KEY_DURESS = "lock_duress"
        private const val KEY_DOORS = "lock_doors"
        private const val KEY_DOOR = "lock_door_"
        private const val KEY_DOOR_SALT = "lock_door_salt"
        private val ALL_KEYS = listOf(
            KEY_KIND, KEY_SALT, KEY_VERIFIER, KEY_MASTER, KEY_FAILURES, KEY_RETRY_AT, KEY_RETRY_BOOT, KEY_AUTO_LOCK, KEY_ERASE_AFTER,
            KEY_DURESS,
        )

        /** The times offered before the app locks by itself; 0 is when it is left. */
        val AUTO_LOCK_CHOICES = listOf(0L, 60_000L, 5 * 60_000L, 15 * 60_000L, 3_600_000L)

        /** The numbers of wrong attempts offered before everything is erased; 0 is never. */
        val ERASE_CHOICES = listOf(0, 5, 10, 20)

        fun isAcceptable(kind: LockKind, secret: String): Boolean = when (kind) {
            LockKind.PIN -> secret.length in MIN_PIN_LENGTH..MAX_SECRET_LENGTH && secret.all { it in '0'..'9' }
            LockKind.PASSWORD -> secret.length in MIN_PASSWORD_LENGTH..MAX_SECRET_LENGTH
            else -> false
        }

        private fun encode(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

        private fun decode(text: String) = try {
            Base64.getDecoder().decode(text)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
