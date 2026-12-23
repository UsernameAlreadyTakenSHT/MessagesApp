package io.github.usernamealreadytakensht.messagesapp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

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
 * Keeps the app's screens closed until the user proves who they are.
 *
 * The lock guards the screens, not the network side: messages keep arriving behind it, as they
 * do behind the phone's own lock. What is kept on the device is encrypted separately, see
 * [MessageCipher].
 *
 * A PIN or password is never stored. What is stored is the result of stretching it with
 * Argon2id, which makes every guess slow, then passing it through [bind], a function only this
 * phone can compute: someone with a copy of the app's files cannot try guesses elsewhere.
 * Guesses made here are slowed down too, more and more after the first few.
 *
 * There is no way around a forgotten PIN or password short of erasing the app's data.
 */
class AppLock(
    private val settings: LockSettings,
    private val bind: (ByteArray) -> ByteArray,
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
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        settings.write(mapOf(
            KEY_KIND to kind.name,
            KEY_SALT to encode(salt),
            KEY_VERIFIER to encode(verifier(secret, salt)),
            KEY_FAILURES to null,
            KEY_RETRY_AT to null,
        ))
        _kind.value = kind
        return true
    }

    /** Locks with whatever unlocks the phone from now on. */
    @Synchronized
    fun setSystem() {
        settings.write(mapOf(KEY_KIND to LockKind.SYSTEM.name, KEY_SALT to null, KEY_VERIFIER to null,
            KEY_FAILURES to null, KEY_RETRY_AT to null))
        _kind.value = LockKind.SYSTEM
    }

    /** No lock any more. */
    @Synchronized
    fun clear() {
        settings.write(mapOf(KEY_KIND to null, KEY_SALT to null, KEY_VERIFIER to null,
            KEY_FAILURES to null, KEY_RETRY_AT to null))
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
        if (salt != null && expected != null && MessageDigest.isEqual(verifier(secret, salt), expected)) {
            settings.write(mapOf(KEY_FAILURES to null, KEY_RETRY_AT to null))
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

    private fun verifier(secret: String, salt: ByteArray): ByteArray {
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
