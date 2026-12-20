package tools.unredact.app

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tools.unredact.app.core.Box
import tools.unredact.app.core.Severity
import tools.unredact.app.scrub.Analyzer
import tools.unredact.app.scrub.PixelDetectors
import tools.unredact.app.scrub.ScrubOptions
import tools.unredact.app.scrub.Scrubber

/** Real Skia decode/encode on the JVM via Robolectric native graphics. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ScrubberTest {

    private val noDetectors = Analyzer(null)

    @Test fun everyFixtureScrubsToZeroLeaks() {
        for (name in listOf("leaky.jpg", "ai.png", "exif.webp", "appended.jpg", "rotated.jpg", "clean.jpg")) {
            val a = noDetectors.analyze(fixture(name), name)
            val o = noDetectors.scrub(a, ScrubOptions())
            assertTrue("$name: nothing to compare", a.report.findings.isNotEmpty())
            assertEquals("$name leaks after scrub: ${o.after.sorted().filter { it.severity != Severity.INFO }}", 0, o.after.leakCount)
            assertTrue("$name: output is not an image (${o.after.errors})", o.after.format != "unknown")
            // Leave outputs for an independent check with the desktop scanner (see README).
            java.io.File("build/scrubbed").apply { mkdirs() }.resolve("$name.clean.${o.scrubbed.ext}").writeBytes(o.scrubbed.bytes)
        }
    }

    @Test fun formatsAreKept() {
        assertEquals("PNG", noDetectors.scrub(noDetectors.analyze(fixture("ai.png"), "a"), ScrubOptions()).after.format)
        assertEquals("WEBP", noDetectors.scrub(noDetectors.analyze(fixture("exif.webp"), "w"), ScrubOptions()).after.format)
        assertEquals("JPEG", noDetectors.scrub(noDetectors.analyze(fixture("leaky.jpg"), "j"), ScrubOptions()).after.format)
    }

    @Test fun rotationIsBakedIntoPixels() {
        // Stored 40x20 with the left half red, orientation 6 (rotate 90 CW) -> displayed 20x40 with red on top.
        val o = noDetectors.scrub(noDetectors.analyze(fixture("rotated.jpg"), "r"), ScrubOptions())
        assertEquals(20, o.after.width)
        assertEquals(40, o.after.height)
        assertEquals(1, o.after.orientation)
        val top = o.scrubbed.bitmap!!.getPixel(10, 5)
        val bottom = o.scrubbed.bitmap.getPixel(10, 35)
        assertTrue("top should be red, was ${Integer.toHexString(top)}", Color.red(top) > 200 && Color.blue(top) < 60)
        assertTrue("bottom should be blue, was ${Integer.toHexString(bottom)}", Color.blue(bottom) > 200 && Color.red(bottom) < 60)
    }

    @Test fun manualRegionsAreSolidBlack() {
        val a = noDetectors.analyze(fixture("clean.jpg"), "c")
        val o = noDetectors.scrub(a, ScrubOptions(regions = listOf(Box(10, 10, 20, 10))))
        val px = o.scrubbed.bitmap!!.getPixel(20, 15)
        assertTrue("expected black, got ${Integer.toHexString(px)}", Color.red(px) < 20 && Color.green(px) < 20 && Color.blue(px) < 20)
        assertTrue(o.scrubbed.notes.any { "region" in it })
    }

    @Test fun detectedFacesAndCodesAreRedactedAndRechecked() {
        // Fake detectors: "find" a face and a QR on the input, and nothing on an output whose pixels were changed there.
        val fake = object : PixelDetectors {
            override fun faces(bitmap: Bitmap) =
                if (Color.green(bitmap.getPixel(40, 20)) > 150) listOf(Box(32, 12, 16, 16, "face")) else emptyList()
            override fun codes(bitmap: Bitmap) =
                if (Color.green(bitmap.getPixel(8, 8)) > 150) listOf(Box(2, 2, 12, 12, "QR CODE", "mailto:jane@example.com")) else emptyList()
        }
        val an = Analyzer(fake)
        val a = an.analyze(fixture("clean.jpg"), "c")
        assertEquals(1, a.report.faces.size)
        assertTrue(a.report.findings.any { it.title == "QR CODE decodes to" && it.severity == Severity.HIGH })
        val kept = an.scrub(a, ScrubOptions())
        assertEquals("faces + code remain when not chosen", 2, kept.after.leakCount)
        val o = an.scrub(a, ScrubOptions(blurFaces = true, redactCodes = true))
        assertEquals(o.after.sorted().toString(), 0, o.after.codes.size)
        assertTrue(o.scrubbed.notes.containsAll(listOf("blurred 1 face(s)", "blacked out 1 QR/barcode(s)")))
    }

    @Test fun blurDestroysDetail() {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (x in 0 until 64) for (y in 0 until 64) bmp.setPixel(x, y, if ((x / 2 + y / 2) % 2 == 0) Color.WHITE else Color.BLACK)
        Scrubber.blurFaces(bmp, listOf(Box(16, 16, 32, 32)), java.util.Random(1))
        // A 2px checkerboard averages to mid-grey once collapsed to 8x8.
        val c = bmp.getPixel(32, 32)
        assertTrue("expected grey, got ${Integer.toHexString(c)}", Color.red(c) in 70..190)
    }
}
