package dev.ryuya.galaxybar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationIconMaskTest {
    @Test fun opaqueArtworkLosesItsDetails() {
        val artwork = IntArray(1024) { 0xff000000.toInt() or ((it % 8) * 0x101010) }
        assertTrue(NotificationIconMask.needsReplacement(artwork))
    }

    @Test fun properGlyphAndSolidMonochromeArePreserved() {
        val glyph = IntArray(1024) { if (it % 32 in 12..19) -1 else 0 }
        assertFalse(NotificationIconMask.needsReplacement(glyph))
        assertFalse(NotificationIconMask.needsReplacement(IntArray(1024) { -1 }))
    }

    @Test fun shortAcronymsAndLocalLabelsGiveReadableGlyphs() {
        assertEquals("NTE", NotificationIconMask.glyph("NTE: Neverness"))
        assertEquals("連", NotificationIconMask.glyph("連絡先"))
        assertEquals("G", NotificationIconMask.glyph("  Game Studio  "))
    }
}
