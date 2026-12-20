package tools.unredact.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tools.unredact.app.core.PrinterDots

/** Ports of unredact_tools/printerdots.py; the synthetic page is the same idea as the desktop tests. */
class PrinterDotsTest {

    @Test
    fun encodeThenDecodeRoundTrips() {
        val m = PrinterDots.encode(minute = 34, hour = 15, day = 10, month = 11, year = 2026, serial = "12345678")
        val dec = PrinterDots.decodeDocucolor(m)
        assertTrue(dec.parity, dec.valid)
        assertEquals("12345678", dec.serial)
        assertEquals("2026-11-10 15:34", dec.printed)
        assertTrue(dec.separatorOk)
    }

    @Test
    fun singleFlippedDotIsCorrected() {
        val m = PrinterDots.encode(5, 9, 2, 3, 2025, "00000042")
        m[3][5] = !m[3][5]
        val (fixed, note) = PrinterDots.correct(m)
        assertTrue(note, note.startsWith("corrected 1 dot"))
        val (badRows, badCols) = PrinterDots.checkParity(fixed)
        assertTrue(badRows.isEmpty() && badCols.isEmpty())
        assertEquals(PrinterDots.decodeDocucolor(m).serialRaw, PrinterDots.decodeDocucolor(fixed).serialRaw)
    }

    @Test
    fun cleanWhitePageHasNoDots() {
        val w = 1200
        val h = 900
        val px = IntArray(w * h) { -0x1 }
        assertNull(PrinterDots.detect(px, w, h))
        assertNull(PrinterDots.decode(px, w, h))
    }

    @Test
    fun syntheticPageIsDetectedDecodedAndRemoved() {
        val w = 1200
        val h = 900
        val px = IntArray(w * h) { -0x1 }
        val m = PrinterDots.encode(7, 13, 24, 6, 2024, "87654321")
        val spacing = 5
        for ((ox, oy) in listOf(100 to 100, 500 to 300, 300 to 600)) {
            for (r in 0 until PrinterDots.ROWS) for (c in 0 until PrinterDots.COLS) {
                if (!m[r][c]) continue
                val x0 = ox + c * spacing
                val y0 = oy + r * spacing
                for (y in y0 until y0 + 2) for (x in x0 until x0 + 2) px[y * w + x] = 0xFFFFFF00.toInt()
            }
        }
        val det = PrinterDots.detect(px, w, h)
        assertNotNull(det)
        assertEquals(spacing.toDouble(), det!!.spacingPx, 0.01)

        val dec = PrinterDots.decode(px, w, h)
        assertNotNull(dec)
        assertEquals("87654321", dec!!.serial)
        assertEquals("2024-06-24 13:07", dec.printed)
        assertTrue(dec.agree >= 2)

        val removed = PrinterDots.remove(px, w, h)
        assertTrue(removed >= 100)
        assertEquals(-0x1, px[100 * w + 100]) // first dot plus its 3x3 margin is now white
    }
}
