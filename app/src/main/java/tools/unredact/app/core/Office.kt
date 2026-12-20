package tools.unredact.app.core

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * Office Open XML (docx/xlsx/pptx and their macro variants) scanner + sanitizer.
 * Port of unredact_tools/office.py.
 *
 * Scans what the visible document doesn't show: document properties, comments and
 * their authors, tracked changes, hidden text/sheets/slides, speaker notes, embedded
 * objects, macros, external links and the metadata inside embedded images.
 * Sanitize drops docProps and comments, accepts tracked changes and strips image metadata.
 */
object Office {
    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"

    private const val MAX_PART = 25L * 1024 * 1024
    private const val MAX_TOTAL = 150L * 1024 * 1024

    private class Entry(val name: String, val bytes: ByteArray, val time: Long)

    data class Clean(val bytes: ByteArray, val ext: String, val mime: String, val notes: List<String>)

    private val MIME = mapOf(
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "docm" to "application/vnd.ms-word.document.macroEnabled.12",
        "dotx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "xlsm" to "application/vnd.ms-excel.sheet.macroEnabled.12",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "pptm" to "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
    )

    // ==================================================================== zip io
    private fun names(raw: ByteArray): List<String> {
        val out = ArrayList<String>()
        ZipInputStream(ByteArrayInputStream(raw)).use { z ->
            var e = z.nextEntry
            while (e != null) {
                if (!e.isDirectory) out += e.name
                z.closeEntry()
                e = z.nextEntry
            }
        }
        return out
    }

    private fun entries(raw: ByteArray): List<Entry> {
        val out = ArrayList<Entry>()
        ZipInputStream(ByteArrayInputStream(raw)).use { z ->
            var total = 0L
            var e = z.nextEntry
            while (e != null) {
                if (!e.isDirectory) {
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024)
                    while (true) {
                        val n = z.read(chunk)
                        if (n < 0) break
                        total += n
                        if (buf.size() + n > MAX_PART || total > MAX_TOTAL) error("document is too large to unpack safely")
                        buf.write(chunk, 0, n)
                    }
                    out += Entry(e.name, buf.toByteArray(), e.time)
                }
                z.closeEntry()
                e = z.nextEntry
            }
        }
        return out
    }

    private fun zip(entries: List<Entry>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for (e in entries) {
                z.putNextEntry(ZipEntry(e.name).apply { time = e.time })
                z.write(e.bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun kindOf(names: List<String>): String? = when {
        names.any { it.startsWith("word/") } -> "DOCX"
        names.any { it.startsWith("xl/") } -> "XLSX"
        names.any { it.startsWith("ppt/") } -> "PPTX"
        else -> null
    }

    /** DOCX / XLSX / PPTX (or null), by the parts inside the zip. */
    fun kind(raw: ByteArray): String? = try {
        if (raw.size < 4 || raw[0] != 'P'.code.toByte() || raw[1] != 'K'.code.toByte()) null
        else kindOf(names(raw))
    } catch (_: Exception) { null }

    // ==================================================================== xml io
    private fun doc(bytes: ByteArray): Document? = try {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
        try { f.setFeature("http://xml.org/sax/features/external-general-entities", false) } catch (_: Exception) {}
        try { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) } catch (_: Exception) {}
        f.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    } catch (_: Exception) { null }

    private fun serialize(d: Document): ByteArray {
        val t = TransformerFactory.newInstance().newTransformer()
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        val out = ByteArrayOutputStream()
        t.transform(DOMSource(d), StreamResult(out))
        return out.toByteArray()
    }

    private fun children(el: Element): List<Element> {
        val out = ArrayList<Element>()
        var n: Node? = el.firstChild
        while (n != null) {
            if (n is Element) out += n
            n = n.nextSibling
        }
        return out
    }

    private fun elements(d: Document?, ns: String, local: String): List<Element> {
        if (d == null) return emptyList()
        val list = d.getElementsByTagNameNS(ns, local)
        return (0 until list.length).map { list.item(it) as Element }
    }

    private fun attrNS(el: Element, ns: String, local: String): String? =
        el.getAttributeNS(ns, local).takeIf { it.isNotEmpty() }

    // ====================================================================== scan
    fun scan(raw: ByteArray, label: String, report: Report = Report(label)): Report {
        val all = try { entries(raw) } catch (e: Exception) {
            report.errors += "Could not read the document: ${e.message}"
            return report
        }
        val kind = kindOf(all.map { it.name })
        if (kind == null) {
            report.errors += "Not a Word, Excel or PowerPoint Open XML document"
            return report
        }
        report.format = kind
        val by = all.associateBy { it.name }
        report.add(Severity.INFO, Category.STRUCTURE, "$kind document, ${all.size} parts", "", "file")

        scanCoreProperties(by["docProps/core.xml"]?.bytes, report)
        scanAppProperties(by["docProps/app.xml"]?.bytes, report)
        scanCustomProperties(by["docProps/custom.xml"]?.bytes, report)
        if (by.keys.any { it.startsWith("docProps/thumbnail.") })
            report.add(Severity.MEDIUM, Category.HIDDEN, "Thumbnail inside the document",
                "May show an older version of the content", "docProps")

        // comments, and the names of everyone who wrote them
        val authors = LinkedHashSet<String>()
        for (e in all) if (e.name.matches(Regex("(word/comments.*|ppt/commentAuthors|xl/comments.*)\\.xml"))) {
            val d = doc(e.bytes) ?: continue
            val list = d.getElementsByTagName("*")
            for (i in 0 until list.length) {
                val el = list.item(i) as? Element ?: continue
                attrNS(el, W, "author")?.let { authors += it }
            }
        }
        if (authors.isNotEmpty()) {
            report.add(Severity.HIGH, Category.IDENTITY, "Comments by ${authors.joinToString(", ")}",
                "Comment authors stay in the file even after the comments are hidden", "comments")
            authors.forEach { report.fact(Fact.WHO, "comment author '$it'") }
        }

        by["word/document.xml"]?.let { e ->
            val d = doc(e.bytes)
            val ins = elements(d, W, "ins").size
            val del = elements(d, W, "del").size
            if (ins + del > 0) {
                report.add(Severity.HIGH, Category.HIDDEN, "Tracked changes ($ins insertions, $del deletions)",
                    "Deleted text is still stored in the file and can be read", "document.xml")
                report.fact(Fact.HIDDEN, "tracked changes")
            }
            if (elements(d, W, "vanish").isNotEmpty())
                report.add(Severity.HIGH, Category.HIDDEN, "Hidden text", "Runs marked as hidden are in the file", "document.xml")
        }

        by["xl/workbook.xml"]?.let { e ->
            val d = doc(e.bytes)
            for (sheet in elements(d, "http://schemas.openxmlformats.org/spreadsheetml/2006/main", "sheet")) {
                val state = sheet.getAttribute("state")
                if (state == "hidden" || state == "veryHidden")
                    report.add(Severity.HIGH, Category.HIDDEN, "Hidden sheet '${sheet.getAttribute("name")}'",
                        "state=$state: content is still in the file", "workbook.xml")
            }
        }

        for (e in all) {
            if (e.name.startsWith("ppt/slides/slide") && e.name.endsWith(".xml")) {
                val d = doc(e.bytes)
                if (elements(d, "http://schemas.openxmlformats.org/presentationml/2006/main", "sld").any { it.getAttribute("show") == "0" })
                    report.add(Severity.MEDIUM, Category.HIDDEN, "Hidden slide", e.name, "presentation")
            }
            if (e.name.startsWith("ppt/notesSlides/notesSlide") && e.name.endsWith(".xml")) {
                val d = doc(e.bytes)
                val text = elements(d, A, "t").joinToString(" ") { it.textContent.trim() }.trim()
                if (text.isNotEmpty()) {
                    report.add(Severity.MEDIUM, Category.HIDDEN, "Speaker notes", text.take(200), e.name)
                    scanStrings(report, text, "speaker notes")
                }
            }
            if (e.name.contains("/embeddings/"))
                report.add(Severity.HIGH, Category.HIDDEN, "Embedded object", e.name, "package")
            if (e.name.endsWith("vbaProject.bin"))
                report.add(Severity.HIGH, Category.SOFTWARE, "VBA macros", "The document carries macro code", e.name)
            if (e.name.endsWith(".rels")) {
                val d = doc(e.bytes) ?: continue
                for (rel in elements(d, "http://schemas.openxmlformats.org/package/2006/relationships", "Relationship")) {
                    if (rel.getAttribute("TargetMode") == "External") {
                        val target = rel.getAttribute("Target")
                        report.add(Severity.MEDIUM, Category.NETWORK, "External link in the document", target, e.name)
                        scanStrings(report, target, "external relationship")
                    }
                }
            }
        }

        // metadata inside embedded images
        var images = 0
        for (e in all) {
            if (!Regex("(word|xl|ppt)/media/").containsMatchIn(e.name)) continue
            if (images >= 30) break
            if (sniff(e.bytes) !in setOf("JPEG", "PNG", "WEBP", "HEIF", "AVIF", "GIF")) continue
            images++
            val sub = MetadataScanner.scan(e.bytes, e.name.substringAfterLast('/'))
            for (f in sub.findings) if (f.severity != Severity.INFO)
                report.add(f.severity, f.category, "${f.title} (in an embedded image)", f.detail, "media")
            for ((fact, values) in sub.facts) values.forEach { report.fact(fact, it) }
        }
        if (images > 0) report.add(Severity.INFO, Category.STRUCTURE, "$images embedded image(s) checked", "", "media")
        return report
    }

    private fun scanCoreProperties(bytes: ByteArray?, report: Report) {
        if (bytes == null) return
        val d = doc(bytes) ?: return
        val labels = mapOf(
            "creator" to Triple("Author (creator)", Category.IDENTITY, Severity.HIGH),
            "lastModifiedBy" to Triple("Last modified by", Category.IDENTITY, Severity.HIGH),
            "title" to Triple("Title", Category.HIDDEN, Severity.LOW),
            "subject" to Triple("Subject", Category.HIDDEN, Severity.MEDIUM),
            "description" to Triple("Description", Category.HIDDEN, Severity.MEDIUM),
            "keywords" to Triple("Keywords", Category.HIDDEN, Severity.LOW),
            "category" to Triple("Category", Category.HIDDEN, Severity.LOW),
            "contentStatus" to Triple("Content status", Category.HIDDEN, Severity.LOW),
            "revision" to Triple("Revision", Category.SOFTWARE, Severity.LOW),
            "created" to Triple("Created", Category.TIME, Severity.LOW),
            "modified" to Triple("Modified", Category.TIME, Severity.LOW),
            "lastPrinted" to Triple("Last printed", Category.TIME, Severity.LOW),
        )
        for (el in children(d.documentElement)) {
            val v = el.textContent.trim()
            if (v.isEmpty()) continue
            val (title, cat, sev) = labels[el.localName] ?: Triple(el.localName, Category.HIDDEN, Severity.LOW)
            report.add(sev, cat, title, v, "docProps/core.xml")
            if (cat != Category.TIME) cat.toFact()?.let { report.fact(it, "$title: $v") }
            scanStrings(report, v, "docProps/core.xml")
        }
    }

    private fun scanAppProperties(bytes: ByteArray?, report: Report) {
        if (bytes == null) return
        val d = doc(bytes) ?: return
        val interesting = setOf("Application", "AppVersion", "Company", "Manager", "Template", "TotalTime", "Pages", "Words", "Paragraphs", "Lines")
        for (el in children(d.documentElement)) {
            val v = el.textContent.trim()
            if (v.isEmpty() || el.localName !in interesting) continue
            val cat = if (el.localName in setOf("Company", "Manager")) Category.NETWORK else Category.SOFTWARE
            report.add(Severity.LOW, cat, "Document application: ${el.localName}", v, "docProps/app.xml")
            if (cat == Category.NETWORK) report.fact(Fact.ORG, v)
        }
    }

    private fun scanCustomProperties(bytes: ByteArray?, report: Report) {
        if (bytes == null) return
        val d = doc(bytes) ?: return
        for (el in children(d.documentElement)) {
            val name = el.getAttribute("name").ifEmpty { el.localName }
            val v = el.textContent.trim()
            if (v.isEmpty()) continue
            report.add(Severity.MEDIUM, Category.HIDDEN, "Custom property '$name'", v, "docProps/custom.xml")
            scanStrings(report, v, "docProps/custom.xml")
        }
    }

    // ================================================================= sanitize
    /** Strip document properties and comments, accept tracked changes, clean embedded images. */
    fun sanitize(raw: ByteArray, label: String): Clean? {
        val all = try { entries(raw) } catch (_: Exception) { return null }
        val kind = kindOf(all.map { it.name }) ?: return null
        val notes = mutableListOf<String>()
        val out = ArrayList<Entry>()
        for (e in all) {
            when {
                e.name.startsWith("docProps/") -> {}
                e.name.matches(Regex("(word/comments.*|word/people|ppt/commentAuthors|ppt/comments/.*|xl/comments.*|xl/threadedComments/.*)\\.xml")) -> {}
                e.name == "_rels/.rels" -> out += Entry(e.name, cleanRels(e.bytes), e.time)
                e.name == "[Content_Types].xml" -> out += Entry(e.name, cleanContentTypes(e.bytes), e.time)
                e.name == "word/document.xml" -> out += Entry(e.name, cleanWordXml(e.bytes), e.time)
                Regex("(word|xl|ppt)/media/").containsMatchIn(e.name) -> {
                    val clean = stripContainer(e.bytes)
                    if (!clean.contentEquals(e.bytes)) notes += "stripped metadata from ${e.name}"
                    out += Entry(e.name, clean, e.time)
                }
                else -> out += e
            }
        }
        notes += "removed document properties and comments"
        val defaultExt = when (kind) { "DOCX" -> "docx"; "XLSX" -> "xlsx"; else -> "pptx" }
        val ext = label.substringAfterLast('.', "").lowercase().ifEmpty { defaultExt }
        return Clean(zip(out), ext, MIME[ext] ?: MIME.getValue(defaultExt), notes)
    }

    private fun cleanRels(bytes: ByteArray): ByteArray {
        val d = doc(bytes) ?: return bytes
        for (rel in elements(d, "http://schemas.openxmlformats.org/package/2006/relationships", "Relationship").toList()) {
            if (rel.getAttribute("Target").contains("docProps")) rel.parentNode.removeChild(rel)
        }
        return serialize(d)
    }

    private fun cleanContentTypes(bytes: ByteArray): ByteArray {
        val d = doc(bytes) ?: return bytes
        for (o in elements(d, "http://schemas.openxmlformats.org/package/2006/content-types", "Override").toList()) {
            if (o.getAttribute("PartName").startsWith("/docProps/")) o.parentNode.removeChild(o)
        }
        return serialize(d)
    }

    private fun cleanWordXml(bytes: ByteArray): ByteArray {
        val d = doc(bytes) ?: return bytes
        for (el in elements(d, W, "del").toList()) el.parentNode.removeChild(el)
        for (el in elements(d, W, "ins").toList()) {
            val parent = el.parentNode
            while (el.hasChildNodes()) parent.insertBefore(el.firstChild, el)
            parent.removeChild(el)
        }
        for (tag in listOf("commentReference", "commentRangeStart", "commentRangeEnd"))
            for (el in elements(d, W, tag).toList()) el.parentNode.removeChild(el)
        return serialize(d)
    }
}
