package io.github.usernamealreadytakensht.messagesapp

/**
 * Finds the emojis in a text, so that they can be drawn with the app's own emoji font while the
 * rest keeps the font of the phone.
 *
 * This is not the Unicode definition to the letter, only enough of it to tell the two apart:
 * a character taken for an emoji that the font does not have is drawn by the phone as before.
 */
object EmojiRuns {
    /**
     * The stretches of [text] made of emojis, as ranges of indices into it, in order. Emojis
     * that touch come as one range; a sequence (a flag, a family, a skin tone) is never cut.
     */
    fun find(text: String): List<IntRange> {
        val runs = ArrayList<IntRange>()
        var start = -1
        var joined = false
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            val size = Character.charCount(point)
            val next = if (index + size < text.length) text.codePointAt(index + size) else -1
            val inside = start >= 0 && (joined || isContinuation(point))
            if (inside || isEmoji(point, next)) {
                if (start < 0) start = index
            } else if (start >= 0) {
                runs += start until index
                start = -1
            }
            // What follows a joiner belongs to the same emoji, whatever it is.
            joined = start >= 0 && point == JOINER
            index += size
        }
        if (start >= 0) runs += start until text.length
        return runs
    }

    private fun isEmoji(point: Int, next: Int): Boolean = when {
        point in 0x1F000..0x1FAFF -> true
        point in 0x2600..0x27BF -> true
        point in ALWAYS_PICTURES -> true
        // Drawn as plain text unless asked otherwise: digits for keycaps, arrows, ©, ™…
        point < 0x3300 -> next == AS_PICTURE || (next == KEYCAP && isKeycapBase(point))
        else -> false
    }

    private fun isContinuation(point: Int) =
        point == AS_PICTURE || point == JOINER || point == KEYCAP || point in 0xE0020..0xE007F

    private fun isKeycapBase(point: Int) = point in '0'.code..'9'.code || point == '#'.code || point == '*'.code

    private const val JOINER = 0x200D

    /** Variation selector 16: the character before it is to be drawn as a picture. */
    private const val AS_PICTURE = 0xFE0F
    private const val KEYCAP = 0x20E3

    /** Outside the blocks above, the characters that are pictures without being asked. */
    private val ALWAYS_PICTURES = setOf(
        0x231A, 0x231B, 0x23E9, 0x23EA, 0x23EB, 0x23EC, 0x23F0, 0x23F3, 0x25FD, 0x25FE,
        0x2B1B, 0x2B1C, 0x2B50, 0x2B55,
    )
}
