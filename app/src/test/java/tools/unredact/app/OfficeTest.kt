package tools.unredact.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tools.unredact.app.core.Office
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Port of unredact_tools/office.py: a minimal docx with metadata and tracked changes. */
class OfficeTest {
    private val w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    private fun docx(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(name: String, body: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(body.toByteArray())
                z.closeEntry()
            }
            put("[Content_Types].xml", """<?xml version="1.0"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>""")
            put("_rels/.rels", """<?xml version="1.0"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
<Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://internal.example.com/x" TargetMode="External"/></Relationships>""")
            put("word/document.xml", """<?xml version="1.0"?>
<w:document xmlns:w="$w"><w:body><w:p>
<w:ins w:author="Ada"><w:r><w:t>kept text</w:t></w:r></w:ins>
<w:del w:author="Ada"><w:r><w:delText>secret deleted</w:delText></w:r></w:del>
</w:p></w:body></w:document>""")
            put("docProps/core.xml", """<?xml version="1.0"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:creator>Ada Lovelace</dc:creator><dc:title>Draft</dc:title></cp:coreProperties>""")
        }
        return out.toByteArray()
    }

    private fun names(bytes: ByteArray): List<String> {
        val out = ArrayList<String>()
        ZipInputStream(bytes.inputStream()).use { z ->
            var e = z.nextEntry
            while (e != null) { if (!e.isDirectory) out += e.name; z.closeEntry(); e = z.nextEntry }
        }
        return out
    }

    @Test
    fun detectsKindAndMetadata() {
        val raw = docx()
        assertEquals("DOCX", Office.kind(raw))
        val r = Office.scan(raw, "x.docx")
        assertEquals("DOCX", r.format)
        assertTrue(r.findings.any { it.title.startsWith("Author") && it.detail == "Ada Lovelace" })
        assertTrue(r.findings.any { it.title.startsWith("Tracked changes") })
        assertTrue(r.findings.any { it.title == "External link in the document" })
    }

    @Test
    fun sanitizeDropsPropertiesAndAcceptsChanges() {
        val clean = Office.sanitize(docx(), "x.docx")
        assertNotNull(clean)
        assertFalse(names(clean!!.bytes).any { it.startsWith("docProps/") })
        val r = Office.scan(clean.bytes, "clean.docx")
        assertTrue(r.findings.none { it.title.startsWith("Author") })
        assertTrue(r.findings.none { it.title.startsWith("Tracked changes") })
        val doc = names(clean.bytes).first { it == "word/document.xml" }
        assertEquals("word/document.xml", doc)
    }
}
