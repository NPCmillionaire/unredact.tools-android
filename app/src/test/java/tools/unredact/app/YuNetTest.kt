package tools.unredact.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tools.unredact.app.core.YuNet
import java.io.File
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import java.nio.ByteOrder

/** Plain JVM: the pure-Kotlin forward pass and decoder must reproduce OpenCV on the same input. */
class YuNetTest {
    private fun tensor(name: String): FloatArray {
        val b = ByteBuffer.wrap(fixture("yunet/$name.bin")).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(b.remaining()).also { b.get(it) }
    }

    private fun reference(): List<DoubleArray> =
        Regex("""\[\s*([-\d.e]+),\s*([-\d.e]+),\s*([-\d.e]+),\s*([-\d.e]+),\s*([-\d.e]+)\s*]""")
            .findAll(String(fixture("yunet/reference.json")))
            .map { m -> DoubleArray(5) { m.groupValues[it + 1].toDouble() } }.toList()

    @Test fun matchesOpenCv() {
        val s = YuNet.STRIDES
        val dets = YuNet.decode(
            s.associateWith { tensor("cls_$it") }, s.associateWith { tensor("obj_$it") }, s.associateWith { tensor("bbox_$it") },
        )
        val ref = reference()
        assertEquals("face count vs OpenCV: got $dets", ref.size, dets.size)
        for (r in ref) {
            val rd = YuNet.Det(r[0].toFloat(), r[1].toFloat(), r[2].toFloat(), r[3].toFloat(), r[4].toFloat())
            val best = dets.maxBy { YuNet.iou(it, rd) }
            assertTrue("no match for OpenCV box ${r.toList()}: best $best", YuNet.iou(best, rd) > 0.95f)
            assertEquals(r[4], best.score.toDouble(), 0.01)
        }
    }

    private val model by lazy { YuNet.Model(File("src/main/assets/face_detection_yunet_2023mar.onnx").readBytes()) }

    /** The exact 640x640 BGR canvas OpenCV saw, as planar floats 0..255. */
    private fun input(): FloatArray {
        val img = ImageIO.read(fixture("yunet/input.png").inputStream())
        val n = YuNet.INPUT * YuNet.INPUT
        val chw = FloatArray(3 * n)
        for (y in 0 until YuNet.INPUT) for (x in 0 until YuNet.INPUT) {
            val p = img.getRGB(x, y); val i = y * YuNet.INPUT + x
            chw[i] = (p and 0xFF).toFloat(); chw[n + i] = ((p shr 8) and 0xFF).toFloat(); chw[2 * n + i] = ((p shr 16) and 0xFF).toFloat()
        }
        return chw
    }

    @Test fun forwardPassMatchesOpenCvTensors() {
        val chw = input()
        var out = model.forward(chw)
        val ms = (1..8).minOf { val t0 = System.nanoTime(); out = model.forward(chw); (System.nanoTime() - t0) / 1_000_000 }
        println("TinyOnnx YuNet forward, best of 8: $ms ms")
        for (name in YuNet.OUTPUTS) {
            val ref = tensor(name); val got = out.getValue(name)
            assertEquals("$name length", ref.size, got.size)
            var worst = 0f
            for (i in ref.indices) worst = maxOf(worst, kotlin.math.abs(ref[i] - got[i]) / (1f + kotlin.math.abs(ref[i])))
            assertTrue("$name differs from OpenCV by $worst", worst < 1e-3f)
        }
    }

    @Test fun endToEndFindsTheSameFaces() {
        val dets = model.detect(input())
        val ref = reference()
        assertEquals(ref.size, dets.size)
        for (r in ref) {
            val rd = YuNet.Det(r[0].toFloat(), r[1].toFloat(), r[2].toFloat(), r[3].toFloat(), r[4].toFloat())
            assertTrue(dets.any { YuNet.iou(it, rd) > 0.95f && kotlin.math.abs(it.score - rd.score) < 0.01f })
        }
    }

    @Test fun rejectsUnsupportedModels() {
        assertTrue(runCatching { YuNet.Model(ByteArray(16) { 0x42 }) }.isFailure)
    }

    @Test fun nmsKeepsBestOfOverlaps() {
        val a = YuNet.Det(0f, 0f, 10f, 10f, 0.9f)
        val b = YuNet.Det(1f, 1f, 10f, 10f, 0.95f)
        val c = YuNet.Det(50f, 50f, 10f, 10f, 0.9f)
        assertEquals(listOf(b, c), YuNet.nms(listOf(a, b, c), 0.3f))
    }

    @Test fun tilesCoverLargePhotos() {
        assertEquals(1, YuNet.tiles(640, 480).size)
        val t = YuNet.tiles(4000, 3000)
        assertTrue(t.size > 1)
        // every pixel column/row is covered by some tile
        assertTrue(t.any { (x, _, sz) -> x + sz >= 4000 })
        assertTrue(t.any { (_, y, sz) -> y + sz >= 3000 })
    }
}
