package com.meetup.ragclient.domain.logic

private const val ZWJ = 0x200D
private const val VS15_TEXT = 0xFE0E
private const val VS16_EMOJI = 0xFE0F
private const val KEYCAP_COMBINING = 0x20E3
private const val BLACK_FLAG = 0x1F3F4
private const val CANCEL_TAG = 0xE007F

private val TEXT_DEFAULT_EMOJI_REQUIRING_VS16: Set<Int> = setOf(
    0x00A9, // ©
    0x00AE, // ®
    0x203C, // ‼
    0x2049, // ⁉
    0x2122, // ™
    0x2139, // ℹ
    0x24C2, // Ⓜ
    0x2934, // ⤴
    0x2935, // ⤵
    0x3030, // 〰
    0x303D, // 〽
    0x3297, // ㊗
    0x3299, // ㊙
)

private fun isSkinToneModifier(cp: Int): Boolean = cp in 0x1F3FB..0x1F3FF
private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF
private fun isTagChar(cp: Int): Boolean = cp in 0xE0020..0xE007E
private fun isKeycapBase(cp: Int): Boolean = cp in '0'.code..'9'.code || cp == '#'.code || cp == '*'.code

private fun isDefaultEmojiPresentation(cp: Int): Boolean = when (cp) {
    in 0x1F300..0x1F5FF -> true
    in 0x1F600..0x1F64F -> true
    in 0x1F680..0x1F6FF -> true
    in 0x1F7E0..0x1F7EB -> true
    0x1F7F0 -> true
    in 0x1F900..0x1F9FF -> true
    in 0x1FA00..0x1FAFF -> true
    0x1F004, 0x1F0CF, 0x1F18E -> true
    in 0x1F191..0x1F19A -> true
    0x1F201, 0x1F21A, 0x1F22F -> true
    in 0x1F232..0x1F23A -> true
    0x1F250, 0x1F251 -> true
    in 0x231A..0x231B -> true
    in 0x23E9..0x23F3 -> true
    in 0x23F8..0x23FA -> true
    0x25AA, 0x25AB, 0x25B6, 0x25C0 -> true
    in 0x25FB..0x25FE -> true
    in 0x2600..0x26FF -> true
    in 0x2700..0x27BF -> true
    0x2934, 0x2935 -> true
    in 0x2B05..0x2B07 -> true
    0x2B1B, 0x2B1C, 0x2B50, 0x2B55 -> true
    else -> false
}

private fun isEmojiAtomBaseRequiringVs16(cp: Int): Boolean =
    cp in TEXT_DEFAULT_EMOJI_REQUIRING_VS16 ||
        cp in 0x2194..0x21AA ||
        cp == 0x1F170 || cp == 0x1F171 || cp == 0x1F17E || cp == 0x1F17F || cp == 0x1F202

/**
 * Attempts to consume one standalone emoji atom (without ZWJ chaining) starting
 * at [startIndex] in [codePoints]. Returns the next index after the atom, or `-1`.
 */
private fun consumeEmojiAtom(codePoints: IntArray, startIndex: Int): Int {
    if (startIndex >= codePoints.size) return -1
    var i = startIndex
    val first = codePoints[i]

    // 1. Keycap sequence: [0-9#*] + optional VS-16 + U+20E3
    if (isKeycapBase(first)) {
        i++
        if (i < codePoints.size && codePoints[i] == VS16_EMOJI) i++
        return if (i < codePoints.size && codePoints[i] == KEYCAP_COMBINING) i + 1 else -1
    }

    // 2. Regional indicator flag pair: two consecutive U+1F1E6..U+1F1FF
    if (isRegionalIndicator(first)) {
        return if (i + 1 < codePoints.size && isRegionalIndicator(codePoints[i + 1])) i + 2 else -1
    }

    // 3. Tag sequence (e.g. subdivision flags): U+1F3F4 + tags + U+E007F
    if (first == BLACK_FLAG && i + 1 < codePoints.size && isTagChar(codePoints[i + 1])) {
        i++
        while (i < codePoints.size && isTagChar(codePoints[i])) i++
        return if (i < codePoints.size && codePoints[i] == CANCEL_TAG) i + 1 else -1
    }

    // 4. Text-default symbol explicitly promoted with VS-16
    if (isEmojiAtomBaseRequiringVs16(first)) {
        if (i + 1 < codePoints.size && codePoints[i + 1] == VS16_EMOJI) {
            return i + 2
        }
        return -1
    }

    // 5. Standard emoji code point + optional VS-16 + optional Fitzpatrick skin tone
    if (!isDefaultEmojiPresentation(first)) return -1
    i++
    if (i < codePoints.size && codePoints[i] == VS15_TEXT) return -1
    if (i < codePoints.size && codePoints[i] == VS16_EMOJI) i++
    if (i < codePoints.size && isSkinToneModifier(codePoints[i])) i++
    if (i < codePoints.size && codePoints[i] == VS15_TEXT) return -1
    return i
}

/**
 * Counts standalone emoji grapheme clusters (including ZWJ chains, skin-tone
 * modifiers, VS-16, flags, and keycaps) in [text], ignoring whitespace between
 * clusters. Returns `null` if [text] contains any non-emoji text or digits.
 */
fun countEmojiClusters(text: String): Int? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null

    val codePoints = trimmed.codePoints().toArray()
    var i = 0
    var count = 0

    while (i < codePoints.size) {
        if (Character.isWhitespace(codePoints[i])) {
            i++
            continue
        }
        var next = consumeEmojiAtom(codePoints, i)
        if (next < 0) return null

        while (next < codePoints.size && codePoints[next] == ZWJ) {
            val joined = consumeEmojiAtom(codePoints, next + 1)
            if (joined < 0) return null
            next = joined
        }
        count++
        i = next
    }

    return count.takeIf { it > 0 }
}

/**
 * Returns `true` when [text] consists strictly of 1..3 standalone emoji grapheme
 * clusters (including ZWJ, skin tones, and VS-16) and no non-emoji text or digits.
 */
fun isEmojiOnlyMessage(text: String): Boolean {
    val count = countEmojiClusters(text) ?: return false
    return count in 1..3
}
