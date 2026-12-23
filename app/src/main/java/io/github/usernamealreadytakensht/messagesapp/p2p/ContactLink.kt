package io.github.usernamealreadytakensht.messagesapp.p2p

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What a profile's QR code says: `messagesapp:<id>?n=<name>&o=<onion>`. The id is all that
 * matters; the name is only there to show something before the first connection, and the onion
 * address to know where to dial when the person is not nearby.
 */
data class ContactLink(val id: String, val name: String? = null, val onion: String? = null) {
    override fun toString(): String {
        val query = listOfNotNull(
            name?.takeIf { it.isNotBlank() }?.let { "n=${URLEncoder.encode(it, "UTF-8")}" },
            onion?.let { "o=$it" },
        )
        return if (query.isEmpty()) "$SCHEME:$id" else "$SCHEME:$id?${query.joinToString("&")}"
    }

    companion object {
        private const val SCHEME = "messagesapp"
        private const val MAX_NAME_LENGTH = 40

        /**
         * Reads a scanned link, or an id typed or pasted by hand, with or without spaces.
         * Returns null if there is no id in [text].
         */
        fun parse(text: String): ContactLink? {
            val trimmed = text.trim()
            if (trimmed.startsWith("$SCHEME:", ignoreCase = true)) {
                val body = trimmed.substring(SCHEME.length + 1)
                val id = body.substringBefore('?').lowercase()
                if (!Keys.isValidId(id)) return null
                val query = body.substringAfter('?', "").split('&')
                val name = query.firstOrNull { it.startsWith("n=") }
                    ?.let { decode(it.removePrefix("n=")) }
                    ?.trim()?.take(MAX_NAME_LENGTH)?.ifEmpty { null }
                val onion = query.firstOrNull { it.startsWith("o=") }
                    ?.removePrefix("o=")?.lowercase()?.takeIf(Onion::isValid)
                return ContactLink(id, name, onion)
            }
            val id = trimmed.filterNot(Char::isWhitespace).lowercase()
            return if (Keys.isValidId(id)) ContactLink(id) else null
        }

        private fun decode(text: String): String? = try {
            URLDecoder.decode(text, "UTF-8")
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
