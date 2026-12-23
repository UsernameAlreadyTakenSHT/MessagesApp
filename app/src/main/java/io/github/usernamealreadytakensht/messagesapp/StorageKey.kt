package io.github.usernamealreadytakensht.messagesapp

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The keys that protect what the app keeps on the device. They live in the Android Keystore,
 * which on most phones means inside a chip the system itself cannot read: they can be used on
 * this phone, by this app, and cannot be copied off it.
 */
object StorageKey {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val TAG = "StorageKey"
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val NONCE_BYTES = 12

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /**
     * Encrypts [data] with the Keystore key [alias], made on first use: what comes out can
     * only be read back on this phone, by this app.
     */
    fun wrap(alias: String, data: ByteArray): ByteArray {
        val key = keyStore().getKey(alias, null) as? SecretKey ?: run {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
        }
        val cipher = Cipher.getInstance(AES_GCM).apply { init(Cipher.ENCRYPT_MODE, key) }
        return cipher.iv + cipher.doFinal(data)
    }

    /** Undoes [wrap]; null if the key is gone or [wrapped] is not what it made. */
    fun unwrap(alias: String, wrapped: ByteArray): ByteArray? {
        if (wrapped.size <= NONCE_BYTES) return null
        return try {
            val key = keyStore().getKey(alias, null) as? SecretKey ?: throw GeneralSecurityException("No key")
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped, 0, NONCE_BYTES))
            cipher.doFinal(wrapped, NONCE_BYTES, wrapped.size - NONCE_BYTES)
        } catch (e: GeneralSecurityException) {
            Log.e(TAG, "What the key $alias protected cannot be recovered", e)
            null
        }
    }

    /**
     * The key what a profile stores is encrypted with. It is random, and kept in [prefs] under
     * [name] encrypted twice: under [master], which with a PIN or password cannot be had
     * before the user gives it, then by the Keystore key [alias], which erasing the profile
     * destroys. It is decrypted once per run: asking the Keystore for every single message
     * would be far too slow.
     *
     * If it cannot be recovered, what the profile stored cannot be read by anyone any more,
     * and a new key is made for what comes next.
     */
    fun forMessages(prefs: SharedPreferences, name: String, alias: String, master: ByteArray): ByteArray {
        fun keep(key: ByteArray) {
            val nonce = ByteArray(NONCE_BYTES).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(master, "AES"), GCMParameterSpec(128, nonce))
            val stored = wrap(alias, nonce + cipher.doFinal(key))
            prefs.edit().putString(name, Base64.encodeToString(stored, Base64.NO_WRAP)).commit()
        }

        val inner = prefs.getString(name, null)?.let { Base64.decode(it, Base64.NO_WRAP) }?.let { unwrap(alias, it) }
        if (inner != null && inner.size == MessageCipher.KEY_BYTES) {
            // Kept by a version that knew no master key: put under it now.
            keep(inner)
            return inner
        }
        if (inner != null) {
            try {
                val cipher = Cipher.getInstance(AES_GCM)
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(master, "AES"), GCMParameterSpec(128, inner, 0, NONCE_BYTES))
                return cipher.doFinal(inner, NONCE_BYTES, inner.size - NONCE_BYTES)
            } catch (e: GeneralSecurityException) {
                Log.e(TAG, "The key of what the profile stored cannot be recovered", e)
            }
        }
        return ByteArray(MessageCipher.KEY_BYTES).also { SecureRandom().nextBytes(it) }.also(::keep)
    }

    /** Erases the Keystore key [alias], and with it any hope of reading what it protected. */
    fun delete(alias: String) {
        try {
            keyStore().deleteEntry(alias)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot delete a key", e)
        }
    }

    /**
     * Passes [data] through a key that never leaves this phone. What comes out can only be
     * computed here: a copy of the app's files is of no use for guessing a PIN elsewhere.
     */
    fun bind(alias: String, data: ByteArray): ByteArray {
        val store = keyStore()
        val key = store.getKey(alias, null) as? SecretKey ?: run {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE).apply { init(spec) }.generateKey()
        }
        return Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(data)
    }
}
