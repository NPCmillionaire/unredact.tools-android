package tools.unredact.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tools.unredact.app.core.Box
import tools.unredact.app.core.Fact
import tools.unredact.app.core.YuNet
import tools.unredact.app.scrub.Analyzer
import tools.unredact.app.scrub.PixelDetectors
import tools.unredact.app.scrub.ScrubOptions
import tools.unredact.app.vision.FaceDetector

/** The shipping FaceDetector (asset loading, Skia letterboxing, parallel tiles, TinyOnnx) on a real photo. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class FaceDetectorTest {
    private val detector by lazy { FaceDetector(ApplicationProvider.getApplicationContext()) }
    private fun crew() = fixture("crew_nasa_pd.jpg").let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    /** OpenCV's boxes (reference.json, in 640-letterbox space) scaled back to the 1280px original. */
    private val expected = listOf(
        YuNet.Det(268f, 346f, 106f, 142f, 0f), YuNet.Det(878f, 370f, 101f, 133f, 0f), YuNet.Det(571f, 169f, 97f, 133f, 0f),
    )

    private fun Box.det() = YuNet.Det(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), 0f)

    @Test fun findsTheThreeCrewFaces() {
        val t0 = System.nanoTime()
        val faces = detector.detect(crew())
        println("FaceDetector on 1280x1006: ${(System.nanoTime() - t0) / 1_000_000} ms, ${faces.size} faces")
        assertEquals("faces: $faces", 3, faces.size)
        for (e in expected) assertTrue("missed $e in $faces", faces.any { YuNet.iou(it.det(), e) > 0.7f })
    }

    @Test fun findsThemInALargePhotoToo() {
        val big = Bitmap.createScaledBitmap(crew(), 4000, 3144, true) // 12.6 MP, exercises the tiled path
        val t0 = System.nanoTime()
        val faces = detector.detect(big)
        println("FaceDetector on 4000x3144 (${YuNet.tiles(4000, 3144).size} tiles): ${(System.nanoTime() - t0) / 1_000_000} ms")
        val k = 4000f / 1280f
        for (e in expected) {
            val s = YuNet.Det(e.x * k, e.y * k, e.w * k, e.h * k, 0f)
            assertTrue("missed $s in $faces", faces.any { YuNet.iou(it.det(), s) > 0.6f })
        }
        assertEquals("duplicates survived NMS: $faces", 3, faces.size)
    }

    @Test fun blurredCopyHasNoFacesLeft() {
        val analyzer = Analyzer(object : PixelDetectors {
            override fun faces(bitmap: Bitmap) = detector.detect(bitmap)
            override fun codes(bitmap: Bitmap) = emptyList<Box>()
        })
        val a = analyzer.analyze(fixture("crew_nasa_pd.jpg"), "crew.jpg")
        assertEquals(3, a.report.faces.size)
        assertTrue(a.report.facts.containsKey(Fact.WHO))
        val o = analyzer.scrub(a, ScrubOptions(blurFaces = true))
        assertEquals("faces after blur: ${o.after.faces}", 0, o.after.faces.size)
    }
}
