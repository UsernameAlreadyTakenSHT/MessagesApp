package io.github.usernamealreadytakensht.messagesapp.p2p

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What a profile's QR code says: `messagesapp:<id>?n=<name>`. The id is all that matters; the
 * name is only there to show something before the first connection.
 */
data class ContactLink(val id: String, val name: String? = null) {
    override fun toString(): String =
        if (name.isNullOrBlank()) "$SCHEME:$id" else "$SCHEME:$id?n=${URLEncoder.encode(name, "UTF-8")}"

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
                val name = body.substringAfter('?', "").split('&')
                    .firstOrNull { it.startsWith("n=") }
                    ?.let { decode(it.removePrefix("n=")) }
                    ?.trim()?.take(MAX_NAME_LENGTH)?.ifEmpty { null }
                return ContactLink(id, name)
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
