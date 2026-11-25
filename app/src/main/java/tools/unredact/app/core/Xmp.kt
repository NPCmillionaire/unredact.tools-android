package tools.unredact.app.core

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader

/** XMP packet analysis (port of xmp.py). Uses XmlPull, which Android ships and Robolectric provides. */
private data class XmpRule(val category: Category, val severity: Severity, val label: String)

private val INTERESTING = mapOf(
    "creator" to XmpRule(Category.IDENTITY, Severity.HIGH, "Author"),
    "Artist" to XmpRule(Category.IDENTITY, Severity.HIGH, "Artist"),
    "Rights" to XmpRule(Category.IDENTITY, Severity.MEDIUM, "Rights / copyright"),
    "Owner" to XmpRule(Category.IDENTITY, Severity.HIGH, "Owner"),
    "CameraOwnerName" to XmpRule(Category.IDENTITY, Severity.HIGH, "Camera owner"),
    "PersonInImage" to XmpRule(Category.IDENTITY, Severity.HIGH, "Person tagged in image"),
    "Name" to XmpRule(Category.IDENTITY, Severity.HIGH, "Name (face/region tag)"),
    "CreatorTool" to XmpRule(Category.SOFTWARE, Severity.LOW, "Creator tool"),
    "softwareAgent" to XmpRule(Category.SOFTWARE, Severity.LOW, "Edit history: software"),
    "History" to XmpRule(Category.SOFTWARE, Severity.MEDIUM, "Edit history"),
    "DocumentID" to XmpRule(Category.TRACKING, Severity.LOW, "Document ID (links copies/versions)"),
    "OriginalDocumentID" to XmpRule(Category.TRACKING, Severity.MEDIUM, "Original document ID (links to source file)"),
    "InstanceID" to XmpRule(Category.TRACKING, Severity.LOW, "Instance ID"),
    "DerivedFrom" to XmpRule(Category.TRACKING, Severity.MEDIUM, "Derived-from reference"),
    "City" to XmpRule(Category.LOCATION, Severity.HIGH, "City"),
    "State" to XmpRule(Category.LOCATION, Severity.HIGH, "State / province"),
    "Country" to XmpRule(Category.LOCATION, Severity.HIGH, "Country"),
    "Location" to XmpRule(Category.LOCATION, Severity.HIGH, "Location"),
    "Sublocation" to XmpRule(Category.LOCATION, Severity.HIGH, "Sub-location"),
    "GPSLatitude" to XmpRule(Category.LOCATION, Severity.CRITICAL, "GPS latitude"),
    "GPSLongitude" to XmpRule(Category.LOCATION, Severity.CRITICAL, "GPS longitude"),
    "CreateDate" to XmpRule(Category.TIME, Severity.LOW, "Created"),
    "ModifyDate" to XmpRule(Category.TIME, Severity.LOW, "Modified"),
    "DateCreated" to XmpRule(Category.TIME, Severity.LOW, "Date created"),
    "SerialNumber" to XmpRule(Category.DEVICE, Severity.HIGH, "Device serial number"),
    "LensSerialNumber" to XmpRule(Category.DEVICE, Severity.HIGH, "Lens serial number"),
    "description" to XmpRule(Category.HIDDEN, Severity.MEDIUM, "Description"),
    "title" to XmpRule(Category.HIDDEN, Severity.LOW, "Title"),
    "subject" to XmpRule(Category.HIDDEN, Severity.LOW, "Keywords"),
    "RawFileName" to XmpRule(Category.IDENTITY, Severity.MEDIUM, "Original raw filename"),
    "OriginalFileName" to XmpRule(Category.IDENTITY, Severity.MEDIUM, "Original filename"),
    // Phone-specific: Google/Samsung motion photos announce the embedded video here.
    "MotionPhoto" to XmpRule(Category.HIDDEN, Severity.HIGH, "Motion photo flag (video embedded)"),
    "MicroVideo" to XmpRule(Category.HIDDEN, Severity.HIGH, "Motion photo flag (video embedded)"),
)

private val XMP_RX = Regex("<x:xmpmeta.*?</x:xmpmeta>", RegexOption.DOT_MATCHES_ALL)

fun findXmp(raw: ByteArray): String? {
    val s = String(raw, Charsets.ISO_8859_1)
    val m = XMP_RX.find(s) ?: return null
    return String(m.value.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
}

fun scanXmp(report: Report, packet: String, source: String = "XMP") {
    report.add(Severity.INFO, Category.STRUCTURE, "XMP metadata packet present", "${packet.length} bytes", source)
    val seen = HashSet<Pair<String, String>>()
    fun handle(local: String, value: String) {
        val rule = INTERESTING[local] ?: return
        if (value.isBlank() || !seen.add(local to value)) return
        if ((local == "MotionPhoto" || local == "MicroVideo") && value.trim() == "0") return
        report.add(rule.severity, rule.category, rule.label, value.take(300), source)
        if (rule.category in setOf(Category.IDENTITY, Category.LOCATION, Category.DEVICE, Category.SOFTWARE)) {
            rule.category.toFact()?.let { report.fact(it, "${rule.label}: ${value.take(100)}") }
        }
    }
    try {
        val p = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        p.setInput(StringReader(packet))
        // Stack of (localName, collected text) so container elements (rdf:Seq/li) roll up.
        val stack = ArrayDeque<Pair<String, StringBuilder>>()
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    for (i in 0 until p.attributeCount) handle(p.getAttributeName(i), p.getAttributeValue(i).trim())
                    stack.addLast(p.name to StringBuilder())
                }
                XmlPullParser.TEXT -> {
                    val t = p.text.trim()
                    if (t.isNotEmpty()) stack.forEach { (_, sb) -> if (sb.isNotEmpty()) sb.append(" | "); sb.append(t) }
                }
                XmlPullParser.END_TAG -> {
                    val (name, sb) = stack.removeLast()
                    if (name in INTERESTING) handle(name, sb.toString())
                }
            }
            ev = p.next()
        }
    } catch (e: Exception) {
        report.errors += "XMP parse failed: ${e.message}"
    }
    scanStrings(report, packet, source)
}
