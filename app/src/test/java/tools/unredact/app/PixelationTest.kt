package tools.unredact.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tools.unredact.app.core.Pixelation

/** Port of the pixelation part of unredact_tools/vision.py. */
class PixelationTest {

    private fun mosaic(w: Int, h: Int, block: Int): FloatArray {
        val g = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y / block
            val j = x / block
            g[y * w + x] = (40 + (i * 7 + j * 11) % 160).toFloat()
        }
        return g
    }

    @Test
    fun findsRegularMosaic() {
        val w = 256
        val h = 256
        val regions = Pixelation.detect(mosaic(w, h, 16), w, h)
        assertTrue(regions.isNotEmpty())
        assertTrue(regions.all { it.blocks == 16 })
        assertTrue(regions.sumOf { it.w * it.h } > w * h / 2)
    }

    @Test
    fun smoothGradientIsNotAPixelatedRegion() {
        val w = 256
        val h = 256
        val g = FloatArray(w * h) { ((it % w) * 0.1 + (it / w) * 0.1).toFloat() }
        assertEquals(emptyList<Pixelation.Region>(), Pixelation.detect(g, w, h))
    }
}
