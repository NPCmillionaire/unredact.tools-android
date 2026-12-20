package tools.unredact.app.core

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import com.tom_roush.pdfbox.pdmodel.common.PDNameTreeNode
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionJavaScript
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * PDF scanning and metadata stripping. Port of the metadata/attachment/annotation
 * parts of unredact_tools/pdf.py, using PdfBox-Android instead of pypdf.
 *
 * Not ported yet: hidden text under redaction boxes, per-page visual checks and
 * "revision" object-level recovery. The raster scrub in scrub/PdfRaster.kt rebuilds
 * every page from pixels, which removes all of that regardless.
 */
object Pdf {
    fun isPdf(raw: ByteArray): Boolean =
        raw.size >= 5 && raw[0] == '%'.code.toByte() && raw[1] == 'P'.code.toByte() &&
            raw[2] == 'D'.code.toByte() && raw[3] == 'F'.code.toByte() && raw[4] == '-'.code.toByte()

    fun scan(raw: ByteArray, label: String, report: Report = Report(label)): Report {
        report.format = "PDF"
        val doc = try {
            PDDocument.load(ByteArrayInputStream(raw))
        } catch (_: InvalidPasswordException) {
            report.errors += "Encrypted PDF: a password is required before it can be read"
            return report
        } catch (e: Exception) {
            report.errors += "Not a readable PDF: ${e.message}"
            return report
        }
        doc.use { d ->
            try {
                scanDoc(d, raw, report)
            } catch (e: Exception) {
                report.errors += "PDF scan stopped: ${e.message}"
            }
        }
        return report
    }

    private fun scanDoc(doc: PDDocument, raw: ByteArray, report: Report) {
        report.add(Severity.INFO, Category.STRUCTURE, "PDF document, ${doc.numberOfPages} page(s)", "", "file")
        if (doc.isEncrypted) report.add(Severity.MEDIUM, Category.STRUCTURE, "PDF is encrypted",
            "Opened without a password, but permissions or an owner password are set", "file")

        val info = doc.documentInformation
        fun meta(label: String, value: String?, sev: Severity, cat: Category, src: String = "PDF info") {
            if (value.isNullOrBlank()) return
            report.add(sev, cat, label, value, src)
            if (cat == Category.IDENTITY || cat == Category.LOCATION || cat == Category.DEVICE)
                cat.toFact()?.let { report.fact(it, "$label: $value") }
            scanStrings(report, value, src)
        }
        meta("Author", info.author, Severity.HIGH, Category.IDENTITY)
        meta("Creator", info.creator, Severity.LOW, Category.SOFTWARE)
        meta("Producer", info.producer, Severity.LOW, Category.SOFTWARE)
        meta("Title", info.title, Severity.LOW, Category.HIDDEN)
        meta("Subject", info.subject, Severity.MEDIUM, Category.HIDDEN)
        meta("Keywords", info.keywords, Severity.LOW, Category.HIDDEN)
        info.creationDate?.let { report.add(Severity.LOW, Category.TIME, "Created", it.time.toString(), "PDF info") }
        info.modificationDate?.let { report.add(Severity.LOW, Category.TIME, "Modified", it.time.toString(), "PDF info") }

        // XMP packet (often carries the same fields plus edit history and tool identity)
        try {
            doc.documentCatalog.metadata?.exportXMPMetadata()?.use { input ->
                val packet = input.readBytes()
                if (packet.isNotEmpty()) scanXmp(report, String(packet, Charsets.UTF_8), "PDF XMP")
            }
        } catch (_: Exception) { /* malformed XMP */ }

        // Embedded files / attachments (a whole other document can hide inside)
        try {
            walkEmbedded(doc.documentCatalog.names?.embeddedFiles, report)
        } catch (_: Exception) { /* unreadable name tree */ }

        // JavaScript, in the name tree and in the open action
        try {
            walkJs(doc.documentCatalog.names?.javaScript, report)
        } catch (_: Exception) { /* unreadable name tree */ }
        (doc.documentCatalog.openAction as? PDActionJavaScript)?.action?.let {
            report.add(Severity.MEDIUM, Category.SOFTWARE, "Embedded JavaScript (open action)", it.take(200), "PDF action")
        }

        // Annotations: notes, file attachments, unapplied redactions, form fields
        try {
            for (page in doc.pages) for (ann in page.annotations) {
                val sub = ann.subtype ?: "annotation"
                val cos = ann.cosObject
                val contents = cos.getString(COSName.CONTENTS)
                when (sub) {
                    "Link", "Popup", "Widget" -> {
                        if (sub == "Widget") {
                            val name = cos.getString(COSName.T)
                            val value = cos.getString(COSName.V)
                            if (!name.isNullOrBlank()) report.add(Severity.MEDIUM, Category.HIDDEN,
                                "Form field '$name'", value ?: "(empty)", "PDF form")
                        }
                    }
                    "Redact" -> report.add(Severity.HIGH, Category.HIDDEN,
                        "PDF redaction annotation - the text under it may still be in the file",
                        contents?.take(200) ?: "marked for redaction, not necessarily applied", "PDF annotation")
                    "FileAttachment" -> {
                        val fs = cos.getDictionaryObject(COSName.getPDFName("FS")) as? com.tom_roush.pdfbox.cos.COSDictionary
                        val name = fs?.getString(COSName.UF) ?: fs?.getString(COSName.F)
                        report.add(Severity.HIGH, Category.HIDDEN, "Attached file in a PDF annotation",
                            name ?: "unnamed attachment", "PDF annotation")
                    }
                    else -> if (!contents.isNullOrBlank()) {
                        report.add(Severity.MEDIUM, Category.HIDDEN, "Annotation note ($sub)", contents.take(200), "PDF annotation")
                        scanStrings(report, contents, "PDF annotation")
                    }
                }
            }
        } catch (_: Exception) { /* broken annotation tree */ }

        // Form fields
        try {
            doc.documentCatalog.acroForm?.let { form ->
                for (field in form.fieldTree) {
                    val name = field.fullyQualifiedName
                    val value = try { field.valueAsString } catch (_: Exception) { null }
                    if (!name.isNullOrBlank() && !value.isNullOrBlank())
                        report.add(Severity.MEDIUM, Category.HIDDEN, "Form field '$name'", value.take(200), "PDF form")
                }
            }
        } catch (_: Exception) { /* malformed form */ }

        // Incremental updates: earlier versions can still contain what was "removed"
        val eofs = countOccurrences(raw, "%%EOF".toByteArray())
        if (eofs > 1) {
            report.add(Severity.HIGH, Category.HIDDEN, "Incrementally updated PDF (${eofs - 1} earlier version(s))",
                "Each save can append a new version; text deleted in a later one often survives in the earlier bytes", "file")
            report.fact(Fact.HIDDEN, "earlier PDF revisions still in the file")
        }
        val lastEof = lastIndexOf(raw, "%%EOF".toByteArray())
        if (lastEof >= 0 && raw.size - (lastEof + 5) > 64) {
            report.add(Severity.MEDIUM, Category.HIDDEN, "Data after the end of the PDF",
                "${raw.size - (lastEof + 5)} bytes follow the last %%EOF marker", "file")
        }

        // Text layer: canaries only (emails, paths, IPs...); the whole text would be noise.
        // PdfBox needs its font resources loaded for text extraction (MainActivity does that);
        // in plain JVM tests they are absent, so skip instead of failing the whole scan.
        if (PDFBoxResourceLoader.isReady()) {
            try {
                val text = PDFTextStripper().getText(doc)
                if (text.isNotBlank()) {
                    report.add(Severity.INFO, Category.STRUCTURE, "PDF text layer, ${text.length} characters", "", "text")
                    scanStrings(report, text, "PDF text")
                }
            } catch (_: Throwable) { /* no extractable text */ }
        }
    }

    private fun walkEmbedded(node: PDEmbeddedFilesNameTreeNode?, report: Report) {
        if (node == null) return
        node.names?.forEach { (name, spec: PDComplexFileSpecification) ->
            val size = spec.embeddedFile?.cosObject?.getInt(COSName.LENGTH)
            report.add(Severity.HIGH, Category.HIDDEN, "Embedded file: $name",
                if (size != null) "$size bytes" else "size unknown", "PDF attachment")
            report.fact(Fact.HIDDEN, "embedded file '$name'")
        }
        node.kids?.forEach { walkEmbedded(it as? PDEmbeddedFilesNameTreeNode, report) }
    }

    private fun walkJs(node: PDNameTreeNode<PDActionJavaScript>?, report: Report) {
        if (node == null) return
        node.names?.forEach { (name, action) ->
            report.add(Severity.MEDIUM, Category.SOFTWARE, "Embedded JavaScript: $name",
                action.action?.take(200) ?: "", "PDF action")
        }
        node.kids?.forEach { walkJs(it, report) }
    }

    /**
     * Strip document-level metadata and active content but keep the visible pages.
     * Not a redaction: text and images stay, so use the raster scrub for that.
     */
    fun stripMetadata(raw: ByteArray): ByteArray {
        val doc = PDDocument.load(ByteArrayInputStream(raw))
        val out = ByteArrayOutputStream()
        doc.use { d ->
            d.documentInformation = PDDocumentInformation()
            d.documentCatalog.metadata = null
            d.documentCatalog.names?.let { names ->
                names.embeddedFiles = null
                names.setJavascript(null)
            }
            d.documentCatalog.openAction = null
            for (page in d.pages) {
                page.annotations.removeIf { it.subtype in setOf("FileAttachment", "Text", "Popup", "Redact") }
            }
            d.save(out)
        }
        return out.toByteArray()
    }

    private fun countOccurrences(haystack: ByteArray, needle: ByteArray): Int {
        var n = 0
        var i = 0
        while (i <= haystack.size - needle.size) {
            var j = 0
            while (j < needle.size && haystack[i + j] == needle[j]) j++
            if (j == needle.size) { n++; i += needle.size } else i++
        }
        return n
    }

    private fun lastIndexOf(haystack: ByteArray, needle: ByteArray): Int {
        var last = -1
        var i = 0
        while (i <= haystack.size - needle.size) {
            var j = 0
            while (j < needle.size && haystack[i + j] == needle[j]) j++
            if (j == needle.size) { last = i; i += needle.size } else i++
        }
        return last
    }
}
