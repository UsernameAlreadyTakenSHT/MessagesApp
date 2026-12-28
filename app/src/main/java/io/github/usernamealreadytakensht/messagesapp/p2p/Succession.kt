package io.github.usernamealreadytakensht.messagesapp.p2p

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec

/**
 * A profile that moves to another device gets another key there: the key of a profile never
 * leaves the device that made it. What ties the two is a pair of signatures.
 *
 * The device being left makes a key for the occasion and signs that whoever holds it says
 * what comes next: that is the ticket, and it travels in the file with the profile. The
 * device that takes the profile signs, with the key of the ticket, that its own key is what
 * comes next, and then forgets the key of the ticket. Shown together, the two signatures
 * prove to anyone who knew the old key that the new one comes after it.
 *
 * A profile that moves again keeps what it showed before: a chain, one step per move.
 */
object Succession {
    /** How many moves a chain holds. Past that the oldest is dropped, with whoever never heard of the ones since. */
    const val MAX_STEPS = 4

    private const val GRANT = "MessagesApp move, grant"
    private const val CLAIM = "MessagesApp move, claim"

    /**
     * What the device being left puts in the file: its key, the key made for the occasion and
     * its secret half, and its signature that the holder of that key names what comes next.
     */
    @Throws(GeneralSecurityException::class)
    fun ticket(signer: Signer): JSONObject {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(Keys.CURVE)) }.generateKeyPair()
        val via = pair.public.encoded
        return JSONObject()
            .put("key", Keys.encode(signer.publicKey))
            .put("via", Keys.encode(via))
            .put("grant", Keys.encode(signer.sign(Keys.statement(GRANT, signer.publicKey, via))))
            .put("secret", Keys.encode(pair.private.encoded))
    }

    /**
     * Uses a [ticket] for the key [newKey], and returns the step to show from then on; null if
     * the ticket cannot be read. The secret half of the ticket's key is not in what is returned.
     */
    fun claim(ticket: JSONObject, newKey: ByteArray): JSONObject? {
        val oldKey = Keys.decode(ticket.optString("key")) ?: return null
        val secret = Keys.decode(ticket.optString("secret")) ?: return null
        val signature = try {
            val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(secret))
            Signature.getInstance(Keys.SIGNATURE_ALGORITHM).run {
                initSign(key)
                update(Keys.statement(CLAIM, oldKey, newKey))
                sign()
            }
        } catch (_: GeneralSecurityException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        } finally {
            secret.fill(0)
        }
        val step = JSONObject()
            .put("key", ticket.optString("key"))
            .put("via", ticket.optString("via"))
            .put("grant", ticket.optString("grant"))
            .put("claim", Keys.encode(signature))
        // A ticket someone else made up, or that was damaged, proves nothing.
        return step.takeIf { verify(JSONArray().put(it), newKey).isNotEmpty() }
    }

    /**
     * The ids the holder of [key] proves it comes after with [chain], oldest first; none if
     * any step of it does not hold.
     */
    fun verify(chain: JSONArray, key: ByteArray): List<String> {
        if (chain.length() == 0 || chain.length() > MAX_STEPS) return emptyList()
        val ids = ArrayList<String>()
        try {
            for (i in 0 until chain.length()) {
                val step = chain.getJSONObject(i)
                val old = Keys.decode(step.getString("key")) ?: return emptyList()
                val via = Keys.decode(step.getString("via")) ?: return emptyList()
                val grant = Keys.decode(step.getString("grant")) ?: return emptyList()
                val claim = Keys.decode(step.getString("claim")) ?: return emptyList()
                // Each step leads to the key of the next, and the last to the key that shows them.
                val next = if (i + 1 < chain.length()) {
                    Keys.decode(chain.getJSONObject(i + 1).getString("key")) ?: return emptyList()
                } else {
                    key
                }
                if (!Keys.verify(old, Keys.statement(GRANT, old, via), grant)) return emptyList()
                if (!Keys.verify(via, Keys.statement(CLAIM, old, next), claim)) return emptyList()
                ids += Keys.fingerprint(old)
            }
        } catch (_: JSONException) {
            return emptyList()
        }
        return ids
    }

    /** [chain] with one more [step], the oldest dropped if that makes too many. */
    fun extend(chain: JSONArray?, step: JSONObject): JSONArray {
        val steps = ArrayList<JSONObject>()
        if (chain != null) for (i in 0 until chain.length()) chain.optJSONObject(i)?.let { steps += it }
        steps += step
        return JSONArray().also { all -> steps.takeLast(MAX_STEPS).forEach { all.put(it) } }
    }
}
