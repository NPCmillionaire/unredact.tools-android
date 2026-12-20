package tools.unredact.app.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import tools.unredact.app.core.Box
import tools.unredact.app.core.Pixelation
import tools.unredact.app.core.PrinterDots
import tools.unredact.app.core.YuNet
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import zxingcpp.BarcodeReader
import kotlin.math.max
import kotlin.math.min

/** YuNet face detector (same model as the desktop tool), run by the pure-Kotlin [YuNet.Model]. */
class FaceDetector(context: Context) {
    private val model = YuNet.Model(context.assets.open("face_detection_yunet_2023mar.onnx").use { it.readBytes() })

    /** Tiles run in parallel; each worker letterboxes into its own 640x640 buffer. */
    fun detect(bitmap: Bitmap, minScore: Float = 0.85f): List<Box> {
        val tiles = YuNet.tiles(bitmap.width, bitmap.height)
        val threads = min(tiles.size, Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        val pool = Executors.newFixedThreadPool(threads)
        val all = try {
            tiles.map { t -> pool.submit(Callable { runTile(bitmap, t, minScore) }) }.flatMap { it.get() }
        } finally { pool.shutdown() }
        return YuNet.nms(all, 0.3f).map { d ->
            val x = max(0, d.x.toInt()); val y = max(0, d.y.toInt())
            Box(x, y, min(bitmap.width - x, d.w.toInt()), min(bitmap.height - y, d.h.toInt()), "face",
                "confidence %.2f".format(d.score))
        }.filter { it.w > 0 && it.h > 0 }
    }

    private fun runTile(bitmap: Bitmap, t: Triple<Int, Int, Int>, minScore: Float): List<YuNet.Det> {
        val (sx, sy, size) = t
        val n = YuNet.INPUT
        val tile = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        try {
            val scale = n.toFloat() / size
            val src = Rect(sx, sy, min(bitmap.width, sx + size), min(bitmap.height, sy + size))
            val dst = Rect(0, 0, (src.width() * scale).toInt(), (src.height() * scale).toInt())
            Canvas(tile).apply { drawColor(Color.BLACK); drawBitmap(bitmap, src, dst, Paint(Paint.FILTER_BITMAP_FLAG)) }
            val pixels = IntArray(n * n)
            tile.getPixels(pixels, 0, n, 0, 0, n, n)
            val plane = n * n
            val chw = FloatArray(3 * plane)
            for (i in 0 until plane) { // BGR planes, 0..255, like cv2.dnn.blobFromImage
                val p = pixels[i]
                chw[i] = (p and 0xFF).toFloat()
                chw[plane + i] = ((p shr 8) and 0xFF).toFloat()
                chw[2 * plane + i] = ((p shr 16) and 0xFF).toFloat()
            }
            return model.detect(chw, minScore).map { d -> YuNet.Det(sx + d.x / scale, sy + d.y / scale, d.w / scale, d.h / scale, d.score) }
        } finally { tile.recycle() }
    }
}

/** Printer tracking dots (pure Kotlin; see core/PrinterDots.kt). */
object DotDetector {
    fun analyze(bitmap: Bitmap): Pair<PrinterDots.Detected?, PrinterDots.Decoded?> {
        val w = bitmap.width
        val h = bitmap.height
        if (w.toLong() * h < 400_000) return null to null
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val detected = PrinterDots.detect(px, w, h) ?: return null to null
        return detected to PrinterDots.decode(px, w, h)
    }
}

/** Mosaic-pixelation detector (pure Kotlin; see core/Pixelation.kt). */
object PixelationDetector {
    fun detect(bitmap: Bitmap): List<Pixelation.Region> {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val gray = FloatArray(w * h) {
            val p = px[it]
            0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)
        }
        return Pixelation.detect(gray, w, h)
    }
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
