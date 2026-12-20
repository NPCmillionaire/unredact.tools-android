package tools.unredact.app.scrub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import tools.unredact.app.core.Box
import tools.unredact.app.core.PrinterDots
import tools.unredact.app.core.Report
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sqrt

/** PDFs need Android's renderer, so they get their own path through the analyzer. */
interface PdfSupport {
    fun preview(raw: ByteArray): Bitmap?
    fun scrub(raw: ByteArray, before: Report, opts: ScrubOptions, detectors: PixelDetectors?): Scrubbed
}

/**
 * Raster scrub for PDFs: render every page, apply the redactions to page 1 (the page the
 * UI showed), then rebuild the document as one JPEG per page with no metadata at all.
 * Text, annotations, attachments, JavaScript and earlier revisions cannot survive it.
 */
class PdfRaster(private val ctx: Context) : PdfSupport {
    private val dpi = 200f

    override fun preview(raw: ByteArray): Bitmap? = withRenderer(raw) { renderer ->
        if (renderer.pageCount == 0) return@withRenderer null
        renderer.openPage(0).use { page -> renderPage(page, maxSide = 1600) }
    }

    override fun scrub(raw: ByteArray, before: Report, opts: ScrubOptions, detectors: PixelDetectors?): Scrubbed {
        val notes = mutableListOf<String>()
        val pages = ArrayList<Triple<Int, Int, ByteArray>>()
        var first: Bitmap? = null
        withRenderer(raw) { renderer ->
            for (i in 0 until renderer.pageCount) {
                renderer.openPage(i).use { page ->
                    val bmp = renderPage(page, maxSide = 0) ?: return@use
                    if (i == 0) {
                        redact(bmp, before, opts, notes)
                        first = bmp
                    } else if (opts.removeDots) {
                        removeDots(bmp)
                    }
                    val out = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    pages += Triple(page.width, page.height, out.toByteArray())
                    if (i != 0) bmp.recycle()
                }
            }
        }
        PDDocument().use { doc ->
            for ((pw, ph, jpeg) in pages) {
                val page = PDPage(PDRectangle(pw.toFloat(), ph.toFloat()))
                doc.addPage(page)
                val img = JPEGFactory.createFromByteArray(doc, jpeg)
                PDPageContentStream(doc, page).use { cs -> cs.drawImage(img, 0f, 0f, pw.toFloat(), ph.toFloat()) }
            }
            val out = ByteArrayOutputStream()
            doc.save(out)
            notes += "rebuilt ${pages.size} page(s) from pixels at ${dpi.toInt()} dpi"
            if (opts.regions.isNotEmpty() || opts.redactCodes || opts.redactPixelated || opts.blurFaces)
                notes += "face/code/mosaic/manual redactions were applied to page 1 only"
            return Scrubbed(out.toByteArray(), "pdf", "application/pdf", notes,
                first ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        }
    }

    /** Render one page. maxSide 0 means the full 200 dpi (capped by memory). */
    private fun renderPage(page: PdfRenderer.Page, maxSide: Int): Bitmap? {
        val pw = page.width
        val ph = page.height
        if (pw <= 0 || ph <= 0) return null
        var scale = dpi / 72f
        val px = pw.toLong() * ph
        if (px * (scale * scale).toLong() > MAX_PIXELS) scale = sqrt(MAX_PIXELS.toDouble() / px).toFloat()
        if (maxSide > 0) scale = minOf(scale, maxSide.toFloat() / maxOf(pw, ph), 3f)
        val w = (pw * scale).toInt().coerceAtLeast(1)
        val h = (ph * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bmp
    }

    private fun <T> withRenderer(raw: ByteArray, block: (PdfRenderer) -> T): T {
        val tmp = File.createTempFile("unredact-in", ".pdf", ctx.cacheDir)
        try {
            tmp.writeBytes(raw)
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer -> return block(renderer) }
            }
        } finally {
            tmp.delete()
        }
    }

    private fun redact(bmp: Bitmap, before: Report, opts: ScrubOptions, notes: MutableList<String>) {
        val k = if (before.pixelWidth > 0 && before.pixelWidth != bmp.width) bmp.width.toFloat() / before.pixelWidth else 1f
        fun Box.scaled() = if (k == 1f) this else Box((x * k).toInt(), (y * k).toInt(), (w * k).toInt(), (h * k).toInt(), label, detail)
        val black = ArrayList<Box>()
        if (opts.redactCodes) black += before.codes.map { it.scaled() }
        if (opts.redactPixelated) black += before.pixelated.map { it.scaled() }
        black += opts.regions
        if (black.isNotEmpty()) Scrubber.redactBoxes(bmp, black)
        if (opts.blurFaces && before.faces.isNotEmpty()) Scrubber.blurFaces(bmp, before.faces.map { it.scaled() })
        if (opts.removeDots && before.printerDots != null) removeDots(bmp)
    }

    private fun removeDots(bmp: Bitmap) {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val n = PrinterDots.remove(px, bmp.width, bmp.height)
        if (n > 0) bmp.setPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
    }

    private companion object {
        const val MAX_PIXELS = 12_000_000L
    }
}
