package tools.unredact.app.core

/** Ported from unredact_tools/model.py. Pure Kotlin: no Android imports in this package. */
enum class Severity { CRITICAL, HIGH, MEDIUM, LOW, INFO }

enum class Category { LOCATION, IDENTITY, DEVICE, TIME, SOFTWARE, NETWORK, HIDDEN, TRACKING, REDACTION, STRUCTURE }

/** Fact buckets feed the plain-English "what the recipient learns" summary. */
enum class Fact(val label: String) {
    WHERE("WHERE"), WHO("WHO"), DEVICE("DEVICE"), WHEN("WHEN"), SOFTWARE("SOFTWARE"),
    ORG("INTERNAL / ORG"), HIDDEN("HIDDEN"), TRACKING("TRACKING"),
}

data class Finding(
    val severity: Severity,
    val category: Category,
    val title: String,
    val detail: String = "",
    val source: String = "",
)

data class Box(val x: Int, val y: Int, val w: Int, val h: Int, val label: String = "", val detail: String = "")

data class GeoPoint(val lat: Double, val lon: Double)

class Report(val label: String) {
    var format: String = "unknown"
    var width: Int = 0
    var height: Int = 0
    /** EXIF orientation (1..8); the scrubber bakes it into the pixels. */
    var orientation: Int = 1
    var gps: GeoPoint? = null
    /** Width of the decoded (rotated) bitmap that pixel detections were made on; 0 = none ran. */
    var pixelWidth: Int = 0
    val findings = mutableListOf<Finding>()
    val facts = linkedMapOf<Fact, MutableList<String>>()
    val errors = mutableListOf<String>()
    /** Pixel-level detections, kept so the scrub screen can offer to redact them. */
    val faces = mutableListOf<Box>()
    val codes = mutableListOf<Box>()
    /** Mosaic-pixelated regions (possibly reversible); offered as solid-box redactions. */
    val pixelated = mutableListOf<Box>()
    /** Faint yellow tracking-dot grid, if the page carries one. */
    var printerDots: PrinterDots.Detected? = null
    var printerDotsDecoded: PrinterDots.Decoded? = null

    fun add(sev: Severity, cat: Category, title: String, detail: String = "", source: String = "") {
        if (findings.any { it.title == title && it.detail == detail && it.source == source }) return
        findings += Finding(sev, cat, title, detail, source)
    }

    fun fact(kind: Fact, value: String) {
        val v = value.trim()
        if (v.isEmpty()) return
        val list = facts.getOrPut(kind) { mutableListOf() }
        if (v !in list) list += v
    }

    fun sorted(): List<Finding> = findings.sortedBy { it.severity.ordinal }

    fun counts(): Map<Severity, Int> = Severity.entries.associateWith { s -> findings.count { it.severity == s } }

    /** What we call a "leak": anything above informational. */
    val leakCount: Int get() = findings.count { it.severity != Severity.INFO }

    val worst: Severity get() = findings.minOfOrNull { it.severity } ?: Severity.INFO
}

internal fun Category.toFact(): Fact? = when (this) {
    Category.LOCATION -> Fact.WHERE
    Category.IDENTITY -> Fact.WHO
    Category.DEVICE -> Fact.DEVICE
    Category.TIME -> Fact.WHEN
    Category.SOFTWARE -> Fact.SOFTWARE
    Category.NETWORK -> Fact.ORG
    Category.HIDDEN -> Fact.HIDDEN
    Category.TRACKING -> Fact.TRACKING
    else -> null
}
