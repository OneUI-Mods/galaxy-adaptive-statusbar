package dev.ryuya.galaxybar

import java.util.Locale

internal object NotificationIconMask {
    const val SAMPLE_SIZE = 32

    /** Opaque launcher artwork would lose its details when tinted as a notification glyph. */
    fun needsReplacement(pixels: IntArray): Boolean {
        require(pixels.size == SAMPLE_SIZE * SAMPLE_SIZE)
        var opaque = 0
        var opaqueCenter = 0
        val colors = HashSet<Int>()
        for (i in pixels.indices) {
            val pixel = pixels[i]
            if (pixel ushr 24 < 224) continue
            opaque++
            val row = i / SAMPLE_SIZE
            val column = i % SAMPLE_SIZE
            if (row in 8..23 && column in 8..23) opaqueCenter++
            if (colors.size < 4) colors.add(pixel and 0x00F0F0F0)
        }
        return opaque * 100 >= pixels.size * 72 && opaqueCenter >= 240 && colors.size >= 4
    }

    fun glyph(label: CharSequence): String? {
        val name = label.toString().trim()
        val firstWord = name.takeWhile { it.isLetterOrDigit() }
        if (firstWord.length in 2..3 && firstWord.all { it in 'A'..'Z' }) return firstWord
        var index = 0
        while (index < name.length) {
            val codePoint = name.codePointAt(index)
            if (Character.isLetterOrDigit(codePoint)) {
                return String(Character.toChars(codePoint)).uppercase(Locale.ROOT)
            }
            index += Character.charCount(codePoint)
        }
        return null
    }
}
