package tools.unredact.app.scrub

import android.graphics.Bitmap
import tools.unredact.app.core.Box
import tools.unredact.app.core.MetadataScanner
import tools.unredact.app.core.Office
import tools.unredact.app.core.Pdf
import tools.unredact.app.core.Pixelation
import tools.unredact.app.core.PrinterDots
import tools.unredact.app.core.Report
import tools.unredact.app.core.addCodeFindings
import tools.unredact.app.core.addFaceFindings
import tools.unredact.app.vision.DotDetector
import tools.unredact.app.vision.PixelationDetector

/** Pixel-level detectors, behind an interface so tests can run without native libraries. */
interface PixelDetectors {
    fun faces(bitmap: Bitmap): List<Box>
    fun codes(bitmap: Bitmap): List<Box>
}

class Analysis(val raw: ByteArray, val report: Report, val preview: Bitmap?)

class Outcome(val before: Report, val after: Report, val scrubbed: Scrubbed)

/** scan -> (user picks options) -> scrub -> re-scan the output to prove what's left. */
class Analyzer(private val detectors: PixelDetectors?, private val pdf: PdfSupport? = null) {

    fun analyze(raw: ByteArray, label: String): Analysis {
        if (Office.kind(raw) != null) return Analysis(raw, Office.scan(raw, label), null)
        if (Pdf.isPdf(raw)) {
            val report = Pdf.scan(raw, label)
            if (report.errors.any { it.startsWith("Encrypted") }) return Analysis(raw, report, null)
            val preview = try { pdf?.preview(raw)?.let { previewOf(it) } } catch (e: Exception) {
                report.errors += "Could not render the PDF: ${e.message}"; null
            }
            preview?.let { report.pixelWidth = it.width; detectPixels(report, it) }
            return Analysis(raw, report, preview)
        }
        val report = MetadataScanner.scan(raw, label)
        if (report.format == "unknown") return Analysis(raw, report, null)
        val bmp = try { Scrubber.decode(raw) } catch (e: Exception) {
            report.errors += "Could not decode pixels: ${e.message}"
            return Analysis(raw, report, null)
        }
        report.pixelWidth = bmp.width
        detectPixels(report, bmp)
        val preview = previewOf(bmp)
        if (preview !== bmp) bmp.recycle()
        return Analysis(raw, report, preview)
    }

    fun scrub(a: Analysis, opts: ScrubOptions): Outcome {
        if (a.report.format == "PDF") {
            val s = pdf?.scrub(a.raw, a.report, opts, detectors) ?: error("PDF scrubbing is not available")
            val after = Pdf.scan(s.bytes, "clean.${s.ext}")
            s.bitmap?.let { after.pixelWidth = it.width; detectPixels(after, it) }
            return Outcome(a.report, after, s)
        }
        if (a.report.format in setOf("DOCX", "XLSX", "PPTX")) {
            val clean = Office.sanitize(a.raw, a.report.label) ?: error("Could not clean this document")
            val after = Office.scan(clean.bytes, "clean.${clean.ext}")
            return Outcome(a.report, after, Scrubbed(clean.bytes, clean.ext, clean.mime, clean.notes, null))
        }
        val s = Scrubber.scrub(a.raw, a.report, opts)
        val after = MetadataScanner.scan(s.bytes, "clean.${s.ext}")
        s.bitmap?.let { after.pixelWidth = it.width; detectPixels(after, it) }
        return Outcome(a.report, after, s)
    }

    private fun detectPixels(report: Report, bmp: Bitmap) {
        try {
            val (dots, decoded) = DotDetector.analyze(bmp)
            report.printerDots = dots
            report.printerDotsDecoded = decoded
            PrinterDots.addFindings(report, dots, decoded)
        } catch (e: Throwable) { report.errors += "tracking-dot check failed: ${e.message}" }
        try { Pixelation.addFindings(report, PixelationDetector.detect(bmp)) }
        catch (e: Throwable) { report.errors += "pixelation check failed: ${e.message}" }
        val d = detectors ?: return
        try { addFaceFindings(report, d.faces(bmp)) } catch (e: Throwable) { report.errors += "face check failed: ${e.message}" }
        try { addCodeFindings(report, d.codes(bmp)) } catch (e: Throwable) { report.errors += "barcode check failed: ${e.message}" }
    }

    companion object {
        fun previewOf(bmp: Bitmap, maxSide: Int = 1600): Bitmap {
            val longSide = maxOf(bmp.width, bmp.height)
            if (longSide <= maxSide) return bmp
            val k = maxSide.toFloat() / longSide
            return Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true)
        }
    }
}
