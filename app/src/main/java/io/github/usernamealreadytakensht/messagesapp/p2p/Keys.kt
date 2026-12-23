package io.github.usernamealreadytakensht.messagesapp.p2p

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** The private half of a profile: it can sign, and nothing else leaves it. */
interface Signer {
    /** The public key, X.509-encoded. */
    val publicKey: ByteArray

    @Throws(GeneralSecurityException::class)
    fun sign(data: ByteArray): ByteArray
}

/** A [Signer] over a key the JVM can use directly, wherever that key is stored. */
class KeyPairSigner(private val privateKey: PrivateKey, override val publicKey: ByteArray) : Signer {
    override fun sign(data: ByteArray): ByteArray =
        Signature.getInstance(Keys.SIGNATURE_ALGORITHM).run {
            initSign(privateKey)
            update(data)
            sign()
        }
}

/** Identity keys: ECDSA over P-256, which every Android keystore can hold in hardware. */
object Keys {
    const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    const val CURVE = "secp256r1"

    /** Length of an id: 16 bytes of the key's hash, in hexadecimal. */
    const val ID_LENGTH = 32

    /** A device's id: the start of the SHA-256 of its public key. */
    fun fingerprint(publicKey: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(publicKey)
            .take(ID_LENGTH / 2)
            .joinToString("") { "%02x".format(it) }

    fun isValidId(id: String): Boolean = id.length == ID_LENGTH && id.all { it in "0123456789abcdef" }

    fun verify(publicKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean = try {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey))
        Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initVerify(key)
            update(data)
            verify(signature)
        }
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    /** A fresh key pair held in memory. The app keeps its own in the Android keystore instead. */
    fun generate(): Signer {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(CURVE)) }
            .generateKeyPair()
        return KeyPairSigner(pair.private, pair.public.encoded)
    }

    /**
     * What a signature covers: a [purpose] that keeps signatures made for one use from being
     * replayed in another, then each part with its length so that parts cannot run together.
     */
    fun statement(purpose: String, vararg parts: ByteArray): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeUTF(purpose)
            for (part in parts) {
                out.writeInt(part.size)
                out.write(part)
            }
        }
        return bytes.toByteArray()
    }

    fun encode(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)

    /** Decodes [text], or returns null if it is not base64. */
    fun decode(text: String): ByteArray? = try {
        Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }
}
