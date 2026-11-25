package tools.unredact.app.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Metadata layer of image.scan_image, ported. Pixel checks (faces, codes) live in vision/. */
object MetadataScanner {

    private data class Rule(val category: Category, val severity: Severity, val label: String)

    private val IFD0 = mapOf(
        0x010F to ("Make" to Rule(Category.DEVICE, Severity.MEDIUM, "Camera / phone make")),
        0x0110 to ("Model" to Rule(Category.DEVICE, Severity.MEDIUM, "Camera / phone model")),
        0x013B to ("Artist" to Rule(Category.IDENTITY, Severity.HIGH, "Artist")),
        0x8298 to ("Copyright" to Rule(Category.IDENTITY, Severity.MEDIUM, "Copyright")),
        0x013C to ("HostComputer" to Rule(Category.DEVICE, Severity.MEDIUM, "Host computer")),
        0x0131 to ("Software" to Rule(Category.SOFTWARE, Severity.LOW, "Software")),
        0x010E to ("ImageDescription" to Rule(Category.HIDDEN, Severity.MEDIUM, "Image description")),
        0x9C9D to ("XPAuthor" to Rule(Category.IDENTITY, Severity.HIGH, "Windows author")),
        0x9C9C to ("XPComment" to Rule(Category.HIDDEN, Severity.MEDIUM, "Windows comment")),
        0x9C9F to ("XPSubject" to Rule(Category.HIDDEN, Severity.LOW, "Windows subject")),
        0x9C9E to ("XPKeywords" to Rule(Category.HIDDEN, Severity.LOW, "Windows keywords")),
        0x0132 to ("DateTime" to Rule(Category.TIME, Severity.LOW, "Last modified")),
    )
    private val EXIF = mapOf(
        0xA431 to ("BodySerialNumber" to Rule(Category.DEVICE, Severity.HIGH, "Camera body serial number")),
        0xA435 to ("LensSerialNumber" to Rule(Category.DEVICE, Severity.HIGH, "Lens serial number")),
        0xA433 to ("LensMake" to Rule(Category.DEVICE, Severity.LOW, "Lens make")),
        0xA434 to ("LensModel" to Rule(Category.DEVICE, Severity.LOW, "Lens model")),
        0xA430 to ("CameraOwnerName" to Rule(Category.IDENTITY, Severity.HIGH, "Camera owner name")),
        0x9286 to ("UserComment" to Rule(Category.HIDDEN, Severity.MEDIUM, "User comment")),
        0xA420 to ("ImageUniqueID" to Rule(Category.TRACKING, Severity.MEDIUM, "Unique image ID")),
        0x9003 to ("DateTimeOriginal" to Rule(Category.TIME, Severity.MEDIUM, "Taken at")),
        0x9004 to ("DateTimeDigitized" to Rule(Category.TIME, Severity.LOW, "Digitized at")),
        0x9011 to ("OffsetTimeOriginal" to Rule(Category.LOCATION, Severity.MEDIUM, "Timezone offset (narrows region)")),
        0x9010 to ("OffsetTime" to Rule(Category.LOCATION, Severity.LOW, "Timezone offset")),
    )

    private val IPTC = mapOf(
        (2 to 80) to Rule(Category.IDENTITY, Severity.HIGH, "By-line (creator)"),
        (2 to 85) to Rule(Category.IDENTITY, Severity.MEDIUM, "By-line title"),
        (2 to 90) to Rule(Category.LOCATION, Severity.HIGH, "City"),
        (2 to 92) to Rule(Category.LOCATION, Severity.HIGH, "Sub-location"),
        (2 to 95) to Rule(Category.LOCATION, Severity.HIGH, "State / province"),
        (2 to 101) to Rule(Category.LOCATION, Severity.HIGH, "Country"),
        (2 to 116) to Rule(Category.IDENTITY, Severity.MEDIUM, "Copyright"),
        (2 to 120) to Rule(Category.HIDDEN, Severity.MEDIUM, "Caption"),
        (2 to 122) to Rule(Category.IDENTITY, Severity.MEDIUM, "Caption writer"),
        (2 to 25) to Rule(Category.HIDDEN, Severity.LOW, "Keywords"),
        (2 to 55) to Rule(Category.TIME, Severity.LOW, "Date created"),
        (2 to 118) to Rule(Category.IDENTITY, Severity.HIGH, "Contact"),
    )

    private val AI_KEYS = setOf("parameters", "prompt", "workflow")

    fun scan(raw: ByteArray, label: String, report: Report = Report(label)): Report {
        val b = extractBlocks(raw)
        report.format = b.format
        report.width = b.width
        report.height = b.height
        if (b.format == "unknown") {
            report.errors += "Not a supported image (JPEG, PNG, WebP, HEIC, AVIF, GIF)"
            return report
        }
        report.add(Severity.INFO, Category.STRUCTURE, "${b.format} image ${b.width}x${b.height}", "", "file")

        for ((tiffBytes, src) in b.exif) Tiff.parse(tiffBytes)?.let { scanExif(report, it, src, b) }
        for ((packet, src) in b.xmp) scanXmp(report, packet, src)

        b.iptc?.let { iptc ->
            for ((key, values) in parseIptc(iptc)) {
                val rule = IPTC[key] ?: continue
                val v = values.joinToString(", ")
                if (v.isBlank()) continue
                report.add(rule.severity, rule.category, rule.label, v, "IPTC")
                if (rule.category == Category.IDENTITY || rule.category == Category.LOCATION)
                    rule.category.toFact()?.let { report.fact(it, "${rule.label}: $v") }
            }
        }
        for ((c, src) in b.comments) {
            if (c.isBlank()) continue
            report.add(Severity.MEDIUM, Category.HIDDEN, "Embedded comment", c.take(300), src)
            scanStrings(report, c, src)
        }
        for ((k, v) in b.textChunks) {
            val ai = k.lowercase() in AI_KEYS
            report.add(if (ai) Severity.HIGH else Severity.MEDIUM, Category.HIDDEN,
                if (ai) "AI-generation prompt/settings" else "Text chunk '$k'", v.take(300), "${b.format} text")
            if (ai) report.fact(Fact.HIDDEN, "AI-generation prompt/settings")
            scanStrings(report, v, "${b.format} text")
        }
        b.pngTime?.let { report.add(Severity.LOW, Category.TIME, "Last modified (PNG tIME)", it, "PNG") }
        b.icc?.let { icc ->
            val desc = iccDescription(icc) ?: "${icc.size} bytes"
            report.add(Severity.LOW, Category.DEVICE, "ICC color profile", "$desc (can hint at device/display)", "ICC")
        }
        b.c2pa?.let {
            report.add(Severity.MEDIUM, Category.TRACKING, "Content Credentials (C2PA) manifest",
                "A signed provenance record: can name the device, app, account or organisation that made " +
                    "or edited the image, and its edit history.", it)
            report.fact(Fact.TRACKING, "C2PA provenance manifest")
        }
        scanTrailer(report, b)
        return report
    }

    private fun scanExif(report: Report, t: Tiff, src: String, b: Blocks) {
        report.add(Severity.INFO, Category.STRUCTURE, "EXIF block with ${t.entryCount} tags", "", src)
        t.ifd0[0x0112]?.number()?.toInt()?.let { if (it in 1..8) report.orientation = it }
        val values = HashMap<String, String>()
        for ((tags, ifd) in listOf(IFD0 to t.ifd0, EXIF to t.exif)) {
            for ((tag, nameRule) in tags) {
                val (name, rule) = nameRule
                val v = ifd[tag]?.text() ?: continue
                if (v.isEmpty() || v.startsWith("<")) continue
                values[name] = v
                report.add(rule.severity, rule.category, rule.label, v, src)
                if (rule.category == Category.DEVICE || rule.category == Category.IDENTITY)
                    rule.category.toFact()?.let { report.fact(it, "${rule.label}: $v") }
                if (name == "Software") report.fact(Fact.SOFTWARE, v)
                scanStrings(report, v, src)
            }
        }
        values["DateTimeOriginal"]?.let { dt ->
            val tz = values["OffsetTimeOriginal"]
            report.fact(Fact.WHEN, "photo taken ${prettyDate(dt)}${if (tz != null) " (UTC$tz)" else ""}")
        }
        t.exif[0x927C]?.let {
            report.add(Severity.MEDIUM, Category.DEVICE, "Vendor MakerNote blob",
                "${it.bytes.size} bytes of proprietary data (often serials, shutter count, internal IDs, " +
                    "Apple 'content identifier')", src)
        }
        val coords = if (t.gps.isNotEmpty()) scanGps(report, t, "$src GPS") else null
        if (coords == null && values["DateTimeOriginal"] != null && values["OffsetTimeOriginal"] != null) {
            report.add(Severity.LOW, Category.LOCATION, "Exact capture time + time zone",
                "If any shadow is visible, its angle and this timestamp narrow down where the photo " +
                    "was taken, with no GPS needed.", src)
        }
        t.thumbnail()?.let { thumb -> scanThumbnail(report, thumb, values.containsKey("Software"), src, b) }
    }

    private fun scanGps(report: Report, t: Tiff, src: String): GeoPoint? {
        val g = t.gps
        var coords: GeoPoint? = null
        val lat = g[2]?.numbers()
        val lon = g[4]?.numbers()
        if (lat != null && lon != null && lat.size >= 3 && lon.size >= 3) {
            var la = lat[0] + lat[1] / 60 + lat[2] / 3600
            var lo = lon[0] + lon[1] / 60 + lon[2] / 3600
            if (g[1]?.text()?.startsWith("S") == true) la = -la
            if (g[3]?.text()?.startsWith("W") == true) lo = -lo
            if (!(la == 0.0 && lo == 0.0) && la in -90.0..90.0 && lo in -180.0..180.0) {
                var detail = "%.6f, %.6f".format(Locale.US, la, lo)
                g[0x1F]?.number()?.let { detail += " (accuracy ~%.0f m)".format(Locale.US, it) }
                report.add(Severity.CRITICAL, Category.LOCATION, "Exact GPS coordinates", detail, src)
                report.fact(Fact.WHERE, "GPS %.6f, %.6f".format(Locale.US, la, lo))
                coords = GeoPoint(la, lo)
                report.gps = coords
            }
        }
        g[6]?.number()?.let { alt ->
            val below = g[5]?.number() == 1.0
            report.add(Severity.MEDIUM, Category.LOCATION, "Altitude",
                "%s%.1f m (can reveal floor of a building)".format(Locale.US, if (below) "-" else "", alt), src)
        }
        g[0x11]?.number()?.let {
            report.add(Severity.MEDIUM, Category.LOCATION, "Compass direction camera faced", "%.0f deg".format(Locale.US, it), src)
        }
        g[0x0D]?.number()?.let {
            report.add(Severity.MEDIUM, Category.LOCATION, "Speed at capture",
                "%.1f %s".format(Locale.US, it, g[0x0C]?.text() ?: "K"), src)
        }
        g[0x1D]?.text()?.takeIf { it.isNotBlank() }?.let { report.add(Severity.LOW, Category.TIME, "GPS (UTC) date stamp", it, src) }
        return coords
    }

    private fun scanThumbnail(report: Report, thumb: ByteArray, edited: Boolean, src: String, b: Blocks) {
        var note = "Embedded EXIF thumbnail"
        var sev = Severity.LOW
        val ts = jpegSize(thumb)
        if (ts != null && b.width > 0 && b.height > 0 && ts.first > 0 && ts.second > 0) {
            val rMain = b.width.toDouble() / b.height
            val rThumb = ts.first.toDouble() / ts.second
            // orientation may swap axes on the main image but not on the thumbnail
            val mismatch = minOf(Math.abs(rMain - rThumb), Math.abs(1 / rMain - rThumb)) / rThumb > 0.05
            if (mismatch) {
                sev = Severity.HIGH
                note += " has a DIFFERENT aspect ratio than the image - it likely shows the original, uncropped photo"
            } else if (edited) {
                sev = Severity.MEDIUM
                note += " may predate edits made in software"
            }
        }
        report.add(sev, Category.HIDDEN, note, "${thumb.size} bytes", "$src IFD1")
        if (sev == Severity.HIGH) report.fact(Fact.HIDDEN, "thumbnail of the uncropped original")
    }

    private fun scanTrailer(report: Report, b: Blocks) {
        val tail = b.trailer
        if (tail.count { it.toInt() != 0 } <= 16) return
        val ftyp = tail.indexOfSeq("ftyp".toByteArray())
        when {
            ftyp >= 0 -> {
                report.add(Severity.CRITICAL, Category.HIDDEN, "Embedded video (motion photo)",
                    "${tail.size} bytes - a few seconds of video + audio around the shot", "trailer")
                report.fact(Fact.HIDDEN, "embedded motion-photo video")
            }
            b.hasMpf || (tail.size > 2 && tail[0] == 0xFF.toByte() && tail[1] == 0xD8.toByte()) -> {
                report.add(Severity.MEDIUM, Category.HIDDEN, "Extra embedded image(s)",
                    "${tail.size} bytes - Multi-Picture Format: depth map / HDR gain map / second view", "MPF")
            }
            else -> {
                report.add(Severity.HIGH, Category.HIDDEN, "Data appended after end of image",
                    "${tail.size} bytes - could be another file hidden inside", "trailer")
                report.fact(Fact.HIDDEN, "appended hidden data")
            }
        }
    }

    private fun prettyDate(exif: String): String = try {
        LocalDateTime.parse(exif.trim(), DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss"))
            .format(DateTimeFormatter.ofPattern("MMM d, yyyy 'at' h:mm a", Locale.US))
    } catch (_: Exception) { exif }
}
