package tools.unredact.app.core

/** Usernames, internal hosts, emails etc. hiding inside metadata strings (port of common.scan_strings). */
private class LeakRx(val category: Category, val label: String, val rx: Regex)

private val LEAKS = listOf(
    LeakRx(Category.IDENTITY, "Windows username in path",
        Regex("""[A-Za-z]:[\\/]+(?:Users|Documents and Settings)[\\/]+([^\\/:*?"<>|\r\n]+)""", RegexOption.IGNORE_CASE)),
    LeakRx(Category.IDENTITY, "macOS username in path", Regex("""/Users/([A-Za-z0-9._-]+)""")),
    LeakRx(Category.IDENTITY, "Linux username in path", Regex("""/home/([A-Za-z0-9._-]+)""")),
    LeakRx(Category.NETWORK, "Internal server (UNC path)", Regex("""\\\\([A-Za-z0-9._-]+)\\[^\s"<>]+""")),
    LeakRx(Category.NETWORK, "SharePoint / OneDrive URL",
        Regex("""https?://([\w-]+(?:-my)?\.sharepoint\.com)/[^\s"<>]*""", RegexOption.IGNORE_CASE)),
    LeakRx(Category.IDENTITY, "Email address", Regex("""[\w.+-]+@[\w-]+\.[\w.-]+""")),
    LeakRx(Category.NETWORK, "Private IP address",
        Regex("""\b(10\.\d{1,3}\.\d{1,3}\.\d{1,3}|192\.168\.\d{1,3}\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3})\b""")),
    LeakRx(Category.NETWORK, "Local file URL", Regex("""file:/{2,3}[^\s"<>]+""", RegexOption.IGNORE_CASE)),
)

fun scanStrings(report: Report, text: String?, source: String, severity: Severity = Severity.HIGH) {
    if (text.isNullOrEmpty()) return
    val seen = HashSet<Pair<String, String>>()
    for (leak in LEAKS) {
        for (m in leak.rx.findAll(text)) {
            val whole = m.value
            if (!seen.add(leak.label to whole)) continue
            val v = m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: whole
            report.add(severity, leak.category, leak.label, whole.take(200), source)
            when {
                "username" in leak.label -> report.fact(Fact.WHO, "username '$v'")
                leak.label == "Email address" -> report.fact(Fact.WHO, whole)
                leak.category == Category.NETWORK -> report.fact(Fact.ORG, whole.take(120))
            }
        }
    }
}
