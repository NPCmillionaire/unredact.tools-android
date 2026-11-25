package tools.unredact.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tools.unredact.app.core.YuNet
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Plain JVM: the decoder must reproduce OpenCV FaceDetectorYN from the same raw tensors. */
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
