package tools.unredact.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tools.unredact.app.core.Fact
import tools.unredact.app.core.Severity
import java.util.Locale

// ------------------------------------------------------------------------------------ Home
@Composable
fun HomeScreen(onPick: () -> Unit, locationDenied: Boolean) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
    ) {
        Text("unredact", style = MaterialTheme.typography.labelSmall, color = Ink.muted)
        Spacer(Modifier.height(48.dp))
        Text("See what your photos", style = MaterialTheme.typography.displaySmall, color = Ink.text)
        RedactedWord("give away.")
        Spacer(Modifier.height(4.dp))
        Text("Then scrub it.", style = MaterialTheme.typography.displaySmall, color = Ink.text)
        Spacer(Modifier.height(20.dp))
        Text(
            "Photos carry GPS coordinates, phone serial numbers, hidden video, uncropped thumbnails and more. " +
                "PDFs and Office documents carry authors, comments, tracked changes and attachments. " +
                "unredact shows you what's in them in plain English, then makes a clean copy and checks it.",
            style = MaterialTheme.typography.bodyLarge, color = Ink.muted,
        )
        Spacer(Modifier.height(32.dp))
        Button(
            onClick = onPick, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(10.dp),
        ) { Text("Choose files", style = MaterialTheme.typography.labelLarge) }
        Spacer(Modifier.height(12.dp))
        Text(
            "Faster: share a photo or document to unredact from any app.",
            style = MaterialTheme.typography.bodySmall, color = Ink.dim,
        )
        if (!locationDenied && !tools.unredact.app.io.Files.hasMediaLocation(LocalContext.current)) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Android will ask to let unredact access photos. Say yes so it can read the GPS tags Android otherwise hides. " +
                    "It still opens only the photos you choose or share.",
                style = MaterialTheme.typography.bodySmall, color = Ink.dim,
            )
        }
        if (locationDenied) {
            Spacer(Modifier.height(20.dp))
            Notice(
                "Location access is off. Android will hide GPS tags from the scan, but they're still in the " +
                    "file you'd send. Turn on \"media location\" for unredact in Settings for accurate results.",
            )
        }
        Spacer(Modifier.height(48.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Lock, null, tint = Ink.ok, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "No internet permission. Your files never leave this phone.",
                style = MaterialTheme.typography.bodySmall, color = Ink.muted,
            )
        }
    }
}

@Composable
fun Notice(text: String) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Ink.med.copy(alpha = 0.10f)).padding(12.dp),
    ) {
        Icon(Icons.Default.Warning, null, tint = Ink.med, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = Ink.text)
    }
}

// ---------------------------------------------------------------------------------- Review
@Composable
fun ReviewScreen(vm: AppViewModel) {
    val loading = vm.items.any { it.loading }
    val ready = vm.items.count { it.report?.format?.let { f -> f != "unknown" } == true }
    val gpsHidden = !tools.unredact.app.io.Files.hasMediaLocation(LocalContext.current)
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header(
            if (vm.items.size == 1) "What this file gives away" else "What ${vm.items.size} files give away",
            onBack = vm::reset,
        )
        LazyColumn(
            Modifier.weight(1f), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Verified on Android 37: without the permission, GPS is silently missing from what we can read.
            if (gpsHidden) item(key = "no-location") {
                Notice("Android is hiding GPS tags from unredact (media location access is off), so these reports can't show " +
                    "where photos were taken. The tags are still in the files. Clean copies drop them either way.")
            }
            items(vm.items, key = { it.id }) { ItemCard(it, vm) }
        }
        BottomBar {
            Button(
                onClick = vm::scrubAll, enabled = !loading && ready > 0,
                modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    when {
                        loading -> "Scanning…"
                        ready <= 1 -> "Make a clean copy"
                        else -> "Make $ready clean copies"
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun ItemCard(item: Item, vm: AppViewModel) {
    val ctx = LocalContext.current
    Panel {
        Text(item.name, style = MaterialTheme.typography.bodySmall, fontFamily = Mono, color = Ink.dim,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        val err = item.error
        val r = item.report
        when {
            err != null -> Text(err, color = Ink.high, style = MaterialTheme.typography.bodyMedium)
            r == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink.accent)
                Spacer(Modifier.width(12.dp))
                Text("Reading every byte…", color = Ink.muted)
            }
            r.format == "unknown" -> Text(r.errors.firstOrNull() ?: "Unsupported file", color = Ink.high)
            else -> {
                item.preview?.let { bmp ->
                    PhotoWithBoxes(
                        bmp, r.pixelWidth, r.faces, r.codes, item.options.regions,
                        hideFaces = item.options.blurFaces, hideCodes = item.options.redactCodes,
                    )
                    Spacer(Modifier.height(14.dp))
                }
                Verdict(r.leakCount, r.worst)
                Spacer(Modifier.height(6.dp))
                SeverityChips(r)
                if (r.facts.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Text("WHAT THE RECIPIENT LEARNS", style = MaterialTheme.typography.labelSmall, color = Ink.muted)
                    Spacer(Modifier.height(4.dp))
                    for ((fact, values) in r.facts) {
                        FactRow(fact.label, values, trailing = if (fact == Fact.WHERE && r.gps != null) {
                            {
                                TextButton(onClick = {
                                    val g = r.gps!!
                                    val q = String.format(Locale.US, "%.6f,%.6f", g.lat, g.lon)
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$q?q=$q"))) }
                                }, contentPadding = PaddingValues(0.dp)) { Text("Show on a map", color = Ink.accent) }
                            }
                        } else null)
                    }
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = Ink.line)
                Spacer(Modifier.height(4.dp))
                Text("All metadata, hidden data and extra copies are always removed.",
                    style = MaterialTheme.typography.bodySmall, color = Ink.muted, modifier = Modifier.padding(vertical = 8.dp))
                if (r.faces.isNotEmpty()) ToggleRow(
                    "Blur ${r.faces.size} face${if (r.faces.size == 1) "" else "s"}",
                    "Irreversible: faces are reduced to a smudge, not a reversible mosaic",
                    item.options.blurFaces,
                ) { item.options = item.options.copy(blurFaces = it) }
                if (r.codes.isNotEmpty()) ToggleRow(
                    "Black out ${r.codes.size} QR/barcode${if (r.codes.size == 1) "" else "s"}",
                    "Boarding passes, tickets and labels decode to names and booking numbers",
                    item.options.redactCodes,
                ) { item.options = item.options.copy(redactCodes = it) }
                if (r.pixelated.isNotEmpty()) ToggleRow(
                    "Black out ${r.pixelated.size} pixelated region${if (r.pixelated.size == 1) "" else "s"}",
                    "Mosaics over text can be un-pixelated; a solid box cannot",
                    item.options.redactPixelated,
                ) { item.options = item.options.copy(redactPixelated = it) }
                if (r.printerDots != null) ToggleRow(
                    "Remove printer tracking dots",
                    "Faint yellow dots that identify the printer, and often its serial number and print time",
                    item.options.removeDots,
                ) { item.options = item.options.copy(removeDots = it) }
                if (item.preview != null) OutlinedButton(
                    onClick = { vm.editing = item }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Default.Crop, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    val n = item.options.regions.size
                    Text(if (n == 0) "Black out an area…" else "$n area${if (n == 1) "" else "s"} marked · edit")
                }
                var showAll by rememberSaveable(item.id) { mutableStateOf(false) }
                val findings = r.sorted().filter { it.severity != Severity.INFO }
                if (findings.isNotEmpty()) {
                    TextButton(onClick = { showAll = !showAll }, contentPadding = PaddingValues(0.dp)) {
                        Text(if (showAll) "Hide details" else "Show all ${findings.size} findings", color = Ink.muted)
                    }
                    if (showAll) findings.forEach { FindingRow(it) }
                }
            }
        }
    }
}

@Composable
private fun Verdict(leaks: Int, worst: Severity) {
    if (leaks == 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CheckCircle, null, tint = Ink.ok)
            Spacer(Modifier.width(8.dp))
            Text("Nothing hidden found", style = MaterialTheme.typography.headlineSmall, color = Ink.ok)
        }
    } else {
        Text(
            "$leaks thing${if (leaks == 1) "" else "s"} leaking",
            style = MaterialTheme.typography.headlineSmall,
            color = if (worst == Severity.CRITICAL) Ink.high else worst.color(),
        )
    }
}

// -------------------------------------------------------------------------------- Progress
@Composable
fun ScrubbingScreen(vm: AppViewModel) {
    val done = vm.items.count { it.outcome != null || it.error != null }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Ink.accent)
            Spacer(Modifier.height(20.dp))
            Text("Rebuilding from pixels only…", color = Ink.text, style = MaterialTheme.typography.titleMedium)
            if (vm.items.size > 1) Text("$done of ${vm.items.size}", color = Ink.muted)
        }
    }
}

// ------------------------------------------------------------------------------------ Done
@Composable
fun DoneScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val files = vm.cleanFiles()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Clean ${if (files.size == 1) "copy" else "copies"} ready", onBack = vm::reset)
        LazyColumn(
            Modifier.weight(1f), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(vm.items, key = { it.id }) { item ->
                val o = item.outcome
                Panel {
                    Text(item.name, style = MaterialTheme.typography.bodySmall, fontFamily = Mono, color = Ink.dim,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    if (o == null) {
                        Text(item.error ?: "Skipped", color = Ink.high)
                        return@Panel
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${o.before.leakCount}", style = MaterialTheme.typography.displaySmall, color = Ink.high)
                        Text("  →  ", style = MaterialTheme.typography.headlineSmall, color = Ink.dim)
                        Text("${o.after.leakCount}", style = MaterialTheme.typography.displaySmall,
                            color = if (o.after.leakCount == 0) Ink.ok else Ink.med)
                        Spacer(Modifier.width(12.dp))
                        Text(if (o.after.leakCount == 0) "leaks. Verified by re-scanning the clean copy." else "leaks left (your choice)",
                            style = MaterialTheme.typography.bodySmall, color = Ink.muted)
                    }
                    item.cleanPreview?.let { bmp ->
                        Spacer(Modifier.height(10.dp))
                        PhotoWithBoxes(bmp, bmp.width, emptyList(), emptyList(), emptyList())
                    }
                    if (o.after.leakCount > 0) {
                        Spacer(Modifier.height(6.dp))
                        o.after.sorted().filter { it.severity != Severity.INFO }.forEach { FindingRow(it) }
                    }
                    val notes = o.scrubbed.notes + "renamed to ${item.cleanFile?.name} (filenames can carry dates)"
                    Spacer(Modifier.height(6.dp))
                    notes.forEach { Text("· $it", style = MaterialTheme.typography.bodySmall, color = Ink.muted) }
                }
            }
        }
        BottomBar {
            vm.message?.let { Text(it, color = Ink.ok, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp)) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = vm::saveAll, enabled = files.isNotEmpty(),
                    modifier = Modifier.weight(1f).height(56.dp), shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Default.Download, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Save")
                }
                Button(
                    onClick = { ctx.startActivity(tools.unredact.app.io.Files.shareIntent(ctx, files)) },
                    enabled = files.isNotEmpty(), modifier = Modifier.weight(1.6f).height(56.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.accent),
                ) {
                    Icon(Icons.Default.Share, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text(if (files.size == 1) "Share clean copy" else "Share ${files.size}", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------- Shared
@Composable
fun Header(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink.text) }
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Ink.text)
    }
}

@Composable
fun BottomBar(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Ink.bg).navigationBarsPadding().padding(16.dp)) {
        HorizontalDivider(color = Ink.line, modifier = Modifier.padding(bottom = 12.dp))
        content()
    }
}
