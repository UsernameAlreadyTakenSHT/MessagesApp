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

/**
 * The keys that protect what the app keeps on the device. They live in the Android Keystore,
 * which on most phones means inside a chip the system itself cannot read: they can be used on
 * this phone, by this app, and cannot be copied off it.
 */
object StorageKey {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val TAG = "StorageKey"

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /**
     * The key the conversations of a profile are encrypted with. It is random, kept in
     * [prefs] under [name] encrypted by the Keystore key [alias], and decrypted once per run:
     * asking the Keystore for every single message would be far too slow.
     *
     * If the Keystore key is gone the old conversations cannot be read by anyone any more, and
     * a new key is made for what comes next.
     */
    fun forMessages(prefs: SharedPreferences, name: String, alias: String): ByteArray {
        val wrapped = prefs.getString(name, null)?.let { Base64.decode(it, Base64.NO_WRAP) }
        if (wrapped != null && wrapped.size > 12) {
            try {
                val key = keyStore().getKey(alias, null) as? SecretKey ?: throw GeneralSecurityException("No key")
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped, 0, 12))
                return cipher.doFinal(wrapped, 12, wrapped.size - 12)
            } catch (e: GeneralSecurityException) {
                Log.e(TAG, "The key of the stored conversations cannot be recovered", e)
            }
        }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
        val fresh = ByteArray(MessageCipher.KEY_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val stored = cipher.iv + cipher.doFinal(fresh)
        prefs.edit().putString(name, Base64.encodeToString(stored, Base64.NO_WRAP)).commit()
        return fresh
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
