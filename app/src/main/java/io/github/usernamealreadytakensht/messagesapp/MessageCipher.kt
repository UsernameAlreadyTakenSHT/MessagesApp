package io.github.usernamealreadytakensht.messagesapp

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts what is kept on the device, one piece at a time, with AES-256-GCM.
 *
 * Each piece gets a random nonce, stored in front of it. With 96 random bits a nonce does not
 * come up twice before billions of pieces, far more than a phone will ever hold.
 */
class MessageCipher(key: ByteArray) {
    init {
        require(key.size == KEY_BYTES) { "The key must be $KEY_BYTES bytes" }
    }

    private val key = SecretKeySpec(key, "AES")
    private val random = SecureRandom()

    /**
     * Encrypts [text]. [context] is not stored: it says where the piece belongs, and the same
     * must be given to [open]. A piece moved elsewhere then no longer opens.
     */
    fun seal(text: String, context: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(context)
        return nonce + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
    }

    /** Decrypts what [seal] made; fails if it was altered, moved, or made with another key. */
    @Throws(GeneralSecurityException::class)
    fun open(sealed: ByteArray, context: ByteArray): String {
        if (sealed.size < NONCE_BYTES + TAG_BITS / 8) throw GeneralSecurityException("Too short")
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES))
        cipher.updateAAD(context)
        return String(cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES), Charsets.UTF_8)
    }

    companion object {
        const val KEY_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private const val ALGORITHM = "AES/GCM/NoPadding"
    }
}
