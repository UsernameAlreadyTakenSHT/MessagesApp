package io.github.usernamealreadytakensht.messagesapp

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A profile on its way to another device: a file that only a passphrase opens.
 *
 * Unlike what the app stores, this file leaves the phone, and whoever finds it can try
 * passphrases for as long as they like. So the passphrase is stretched with Argon2id at a
 * cost well above the lock's, and what the file says is filled up to a round size.
 */
object ProfileFile {
    const val MIN_PASSPHRASE_LENGTH = 8
    const val MAX_PASSPHRASE_LENGTH = 256

    /** More than any profile weighs: a larger file is not one. */
    const val MAX_BYTES = 8 * 1024 * 1024

    /** Argon2id with 64 MiB and 3 passes. */
    const val MEMORY_KIB = 65_536
    private const val ITERATIONS = 3

    /** What a file may ask of the phone that opens it: twice what this version writes, and no more. */
    private const val MAX_MEMORY_KIB = 2 * MEMORY_KIB
    private const val MAX_ITERATIONS = 16

    private val MAGIC = "MessagesApp profile 1\n".toByteArray()
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val BLOCK_BYTES = 4096
    private const val AES_GCM = "AES/GCM/NoPadding"

    /** [profile] as a file that [passphrase] opens. */
    fun seal(profile: String, passphrase: String, memoryKib: Int = MEMORY_KIB): ByteArray {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use { out ->
            out.write(MAGIC)
            out.writeInt(memoryKib)
            out.writeInt(ITERATIONS)
            out.write(salt)
        }
        val said = profile.toByteArray(Charsets.UTF_8)
        // Its length, then itself, then nothing up to a round size.
        val padded = ByteBuffer.allocate((Int.SIZE_BYTES + said.size + BLOCK_BYTES - 1) / BLOCK_BYTES * BLOCK_BYTES)
            .putInt(said.size).put(said).array()
        val key = stretch(passphrase, salt, memoryKib, ITERATIONS)
        try {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(header.toByteArray())
            return header.toByteArray() + nonce + cipher.doFinal(padded)
        } finally {
            key.fill(0)
            padded.fill(0)
        }
    }

    /** What [seal] was given; null if [passphrase] is not the one, or [file] is not such a file. */
    fun open(file: ByteArray, passphrase: String): String? {
        val headerSize = MAGIC.size + 2 * Int.SIZE_BYTES + SALT_BYTES
        if (file.size <= headerSize + NONCE_BYTES || file.size > MAX_BYTES) return null
        if (!file.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        val fields = ByteBuffer.wrap(file, MAGIC.size, 2 * Int.SIZE_BYTES)
        val memoryKib = fields.getInt()
        val iterations = fields.getInt()
        // A file that asks for more than a phone can give is not tried: what it asks for is
        // read before anything proves the file is what it says.
        if (memoryKib !in 8..MAX_MEMORY_KIB || iterations !in 1..MAX_ITERATIONS) return null
        val salt = file.copyOfRange(headerSize - SALT_BYTES, headerSize)
        val key = try {
            stretch(passphrase, salt, memoryKib, iterations)
        } catch (_: OutOfMemoryError) {
            return null
        }
        try {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, file, headerSize, NONCE_BYTES))
            cipher.updateAAD(file, 0, headerSize)
            val padded = cipher.doFinal(file, headerSize + NONCE_BYTES, file.size - headerSize - NONCE_BYTES)
            if (padded.size < Int.SIZE_BYTES) return null
            val size = ByteBuffer.wrap(padded).getInt()
            if (size < 0 || size > padded.size - Int.SIZE_BYTES) return null
            return String(padded, Int.SIZE_BYTES, size, Charsets.UTF_8).also { padded.fill(0) }
        } catch (_: GeneralSecurityException) {
            return null
        } finally {
            key.fill(0)
        }
    }

    private fun stretch(passphrase: String, salt: ByteArray, memoryKib: Int, iterations: Int): ByteArray {
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(memoryKib)
            .withIterations(iterations)
            .withParallelism(1)
            .build()
        val key = ByteArray(32)
        Argon2BytesGenerator().apply { init(parameters) }.generateBytes(passphrase.toCharArray(), key)
        return key
    }
}
