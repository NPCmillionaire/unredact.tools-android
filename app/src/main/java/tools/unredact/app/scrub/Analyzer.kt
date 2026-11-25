package tools.unredact.app.scrub

import android.graphics.Bitmap
import tools.unredact.app.core.Box
import tools.unredact.app.core.MetadataScanner
import tools.unredact.app.core.Report
import tools.unredact.app.core.addCodeFindings
import tools.unredact.app.core.addFaceFindings

/** Pixel-level detectors, behind an interface so tests can run without native libraries. */
interface PixelDetectors {
    fun faces(bitmap: Bitmap): List<Box>
    fun codes(bitmap: Bitmap): List<Box>
}

class Analysis(val raw: ByteArray, val report: Report, val preview: Bitmap?)

class Outcome(val before: Report, val after: Report, val scrubbed: Scrubbed)

/** scan -> (user picks options) -> scrub -> re-scan the output to prove what's left. */
class Analyzer(private val detectors: PixelDetectors?) {

    fun analyze(raw: ByteArray, label: String): Analysis {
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
        val s = Scrubber.scrub(a.raw, a.report, opts)
        val after = MetadataScanner.scan(s.bytes, "clean.${s.ext}")
        after.pixelWidth = s.bitmap.width
        detectPixels(after, s.bitmap)
        return Outcome(a.report, after, s)
    }

    private fun detectPixels(report: Report, bmp: Bitmap) {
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
