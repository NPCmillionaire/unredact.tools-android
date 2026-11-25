package tools.unredact.app.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import tools.unredact.app.core.Box
import tools.unredact.app.core.YuNet
import zxingcpp.BarcodeReader
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/** YuNet face detector on ONNX Runtime (same model as the desktop tool). Runs fully on-device. */
class FaceDetector(context: Context) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        context.assets.open("face_detection_yunet_2023mar.onnx").use { it.readBytes() },
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) },
    )
    private val inputName = session.inputNames.first()

    fun detect(bitmap: Bitmap, minScore: Float = 0.85f): List<Box> {
        val all = mutableListOf<YuNet.Det>()
        val tile = Bitmap.createBitmap(YuNet.INPUT, YuNet.INPUT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tile)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val pixels = IntArray(YuNet.INPUT * YuNet.INPUT)
        val chw = FloatArray(3 * YuNet.INPUT * YuNet.INPUT)
        for ((sx, sy, size) in YuNet.tiles(bitmap.width, bitmap.height)) {
            canvas.drawColor(Color.BLACK)
            val scale = YuNet.INPUT.toFloat() / size
            val src = Rect(sx, sy, min(bitmap.width, sx + size), min(bitmap.height, sy + size))
            val dst = Rect(0, 0, (src.width() * scale).toInt(), (src.height() * scale).toInt())
            canvas.drawBitmap(bitmap, src, dst, paint)
            tile.getPixels(pixels, 0, YuNet.INPUT, 0, 0, YuNet.INPUT, YuNet.INPUT)
            val plane = YuNet.INPUT * YuNet.INPUT
            for (i in 0 until plane) { // BGR planes, 0..255, like cv2.dnn.blobFromImage
                val p = pixels[i]
                chw[i] = (p and 0xFF).toFloat()
                chw[plane + i] = ((p shr 8) and 0xFF).toFloat()
                chw[2 * plane + i] = ((p shr 16) and 0xFF).toFloat()
            }
            val dets = run(chw, minScore)
            for (d in dets) all += YuNet.Det(sx + d.x / scale, sy + d.y / scale, d.w / scale, d.h / scale, d.score)
        }
        tile.recycle()
        return YuNet.nms(all, 0.3f).map { d ->
            val x = max(0, d.x.toInt()); val y = max(0, d.y.toInt())
            Box(x, y, min(bitmap.width - x, d.w.toInt()), min(bitmap.height - y, d.h.toInt()), "face",
                "confidence %.2f".format(d.score))
        }.filter { it.w > 0 && it.h > 0 }
    }

    private fun run(chw: FloatArray, minScore: Float): List<YuNet.Det> {
        val shape = longArrayOf(1, 3, YuNet.INPUT.toLong(), YuNet.INPUT.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), shape).use { input ->
            session.run(mapOf(inputName to input)).use { out ->
                fun get(name: String): FloatArray {
                    val t = out.get(name).get() as OnnxTensor
                    val fb = t.floatBuffer
                    return FloatArray(fb.remaining()).also { fb.get(it) }
                }
                val s = YuNet.STRIDES
                return YuNet.decode(
                    s.associateWith { get("cls_$it") }, s.associateWith { get("obj_$it") },
                    s.associateWith { get("bbox_$it") }, minScore,
                )
            }
        }
    }

    override fun close() = session.close()
}

/** QR / barcode reader (zxing-cpp, Apache-2.0, no network). */
object CodeDetector {
    private val reader by lazy {
        BarcodeReader(BarcodeReader.Options().apply { tryHarder = true; tryRotate = true; tryInvert = true })
    }

    @Synchronized // one native reader, shared across the two analysis workers
    fun detect(bitmap: Bitmap): List<Box> {
        val bmp = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        return reader.read(bmp, Rect(0, 0, bmp.width, bmp.height), 0).mapNotNull { r ->
            val p = r.position
            val xs = listOf(p.topLeft.x, p.topRight.x, p.bottomLeft.x, p.bottomRight.x)
            val ys = listOf(p.topLeft.y, p.topRight.y, p.bottomLeft.y, p.bottomRight.y)
            val x0 = max(0, xs.min()); val y0 = max(0, ys.min())
            val text = r.text ?: return@mapNotNull null
            Box(x0, y0, xs.max() - x0 + 1, ys.max() - y0 + 1, r.format.name.replace('_', ' '), text)
        }
    }
}
