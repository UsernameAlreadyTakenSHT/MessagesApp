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
 */
class AppLock(
    private val settings: LockSettings,
    private val bind: (ByteArray) -> ByteArray,
    /** Encrypts with a key that never leaves this phone. */
    private val protect: (ByteArray) -> ByteArray = { it },
    /** Undoes [protect]; null if it cannot. */
    private val reveal: (ByteArray) -> ByteArray? = { it },
    private val now: () -> Long = System::currentTimeMillis,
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
    private fun readMaster(key: ByteArray?): ByteArray? {
        val record = settings.read(KEY_MASTER)?.let(::decode)?.let(reveal) ?: return null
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

    /** The outcome of an attempt to open with a PIN or password. */
    sealed interface Attempt {
        data object Opened : Attempt

        /** Not the right one. The next attempt must wait [waitMs]. */
        data class Wrong(val waitMs: Long) : Attempt

        /** Too early after wrong ones: nothing was tried. */
        data class TooSoon(val waitMs: Long) : Attempt
    }

    /** Locks with a PIN or a password from now on. False if [secret] is not acceptable. */
    @Synchronized
    fun setSecret(kind: LockKind, secret: String): Boolean {
        if (!isAcceptable(kind, secret)) return false
        // Only someone who is in can change the lock.
        val master = master ?: return false
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val derived = derive(secret, salt)
        settings.write(mapOf(
            KEY_KIND to kind.name,
            KEY_SALT to encode(salt),
            KEY_VERIFIER to encode(derived.verifier),
            KEY_MASTER to record(master, derived.key),
            KEY_FAILURES to null,
            KEY_RETRY_AT to null,
        ))
        derived.key.fill(0)
        _kind.value = kind
        return true
    }

    /** Locks with whatever unlocks the phone from now on. */
    @Synchronized
    fun setSystem() {
        val master = master ?: return
        settings.write(mapOf(KEY_KIND to LockKind.SYSTEM.name, KEY_SALT to null, KEY_VERIFIER to null,
            KEY_MASTER to record(master, null), KEY_FAILURES to null, KEY_RETRY_AT to null))
        _kind.value = LockKind.SYSTEM
    }

    /** No lock any more. */
    @Synchronized
    fun clear() {
        val master = master ?: return
        settings.write(mapOf(KEY_KIND to null, KEY_SALT to null, KEY_VERIFIER to null,
            KEY_MASTER to record(master, null), KEY_FAILURES to null, KEY_RETRY_AT to null))
        _kind.value = LockKind.NONE
        _locked.value = false
    }

    /** Closes the screens, if there is a lock. */
    fun lock() {
        if (_kind.value != LockKind.NONE) _locked.value = true
    }

    /** The phone vouched for the user. Only counts when that is the lock chosen. */
    fun openedBySystem() {
        if (_kind.value == LockKind.SYSTEM) _locked.value = false
    }

    /** How long before a PIN or password may be tried again; 0 if right away. */
    fun waitMs(): Long =
        ((settings.read(KEY_RETRY_AT)?.toLongOrNull() ?: 0L) - now()).coerceIn(0L, MAX_WAIT_MS)

    /** Tries to open with [secret]. Slow on purpose: not to be called on the main thread. */
    @Synchronized
    fun open(secret: String): Attempt {
        val kind = _kind.value
        if (kind != LockKind.PIN && kind != LockKind.PASSWORD) return Attempt.Wrong(0)
        waitMs().let { if (it > 0) return Attempt.TooSoon(it) }
        val salt = settings.read(KEY_SALT)?.let(::decode)
        val expected = settings.read(KEY_VERIFIER)?.let(::decode)
        val derived = salt?.let { derive(secret, it) }
        if (derived != null && expected != null && MessageDigest.isEqual(derived.verifier, expected)) {
            settings.write(mapOf(KEY_FAILURES to null, KEY_RETRY_AT to null))
            if (master == null) {
                master = readMaster(derived.key) ?: newMaster(derived.key)
                _unsealed.value = true
            }
            derived.key.fill(0)
            _locked.value = false
            return Attempt.Opened
        }
        val failures = (settings.read(KEY_FAILURES)?.toIntOrNull() ?: 0) + 1
        val wait = if (failures < FREE_ATTEMPTS) {
            0L
        } else {
            (FIRST_WAIT_MS shl (failures - FREE_ATTEMPTS).coerceAtMost(20)).coerceAtMost(MAX_WAIT_MS)
        }
        settings.write(mapOf(KEY_FAILURES to failures.toString(), KEY_RETRY_AT to (now() + wait).toString()))
        return Attempt.Wrong(wait)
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

    /** The main screen went out of sight. */
    fun onLeave() {
        if (now() >= graceUntil) lock()
    }

    /** The main screen is back in sight. */
    fun onReturn() {
        if (graceUntil == 0L) return
        if (now() >= graceUntil) lock()
        graceUntil = 0L
    }

    /** What a PIN or password gives: [verifier] tells whether it is the right one, [key] opens the master key. */
    private class Derived(val verifier: ByteArray, val key: ByteArray)

    private fun derive(secret: String, salt: ByteArray): Derived {
        val bound = bound(secret, salt)
        // Two unrelated values: the verifier is stored, and must say nothing about the key.
        return Derived(hmac(bound, "MessagesApp lock: check"), hmac(bound, "MessagesApp lock: key")).also { bound.fill(0) }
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
