package tools.unredact.app

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tools.unredact.app.core.Pdf
import java.io.ByteArrayOutputStream

/** Port of the metadata parts of unredact_tools/pdf.py (PdfBox-Android instead of pypdf). */
class PdfTest {

    private fun makePdf(author: String = "Ada Lovelace"): ByteArray {
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle(612f, 792f)))
            doc.documentInformation = PDDocumentInformation().apply {
                this.author = author
                producer = "unit-test"
                subject = "secret subject"
            }
            val out = ByteArrayOutputStream()
            doc.save(out)
            return out.toByteArray()
        }
    }

    @Test
    fun findsDocumentMetadata() {
        val raw = makePdf()
        assertTrue(Pdf.isPdf(raw))
        val r = Pdf.scan(raw, "x.pdf")
        assertEquals("PDF", r.format)
        assertTrue(r.findings.any { it.title == "Author" && it.detail == "Ada Lovelace" })
        assertTrue(r.findings.any { it.title == "Subject" })
    }

    @Test
    fun stripMetadataRemovesInfoDict() {
        val clean = Pdf.stripMetadata(makePdf())
        val r = Pdf.scan(clean, "clean.pdf")
        assertTrue(r.findings.none { it.title == "Author" })
        assertTrue(r.findings.none { it.title == "Subject" })
    }

    @Test
    fun incrementalUpdateIsFlagged() {
        val once = makePdf()
        val twice = once + once // two %%EOF markers, like an appended revision
        val r = Pdf.scan(twice, "rev.pdf")
        assertTrue(r.findings.any { it.title.startsWith("Incrementally updated PDF") })
    }
}
