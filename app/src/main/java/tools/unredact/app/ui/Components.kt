package tools.unredact.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tools.unredact.app.core.Box as PxBox
import tools.unredact.app.core.Finding
import tools.unredact.app.core.Report
import tools.unredact.app.core.Severity
import tools.unredact.app.scrub.Scrubber

/** A word hidden under a redaction bar that slides away: the product in one gesture. */
@Composable
fun RedactedWord(word: String, delayMs: Int = 500) {
    val cover = remember { Animatable(1f) }
    LaunchedEffect(Unit) { cover.animateTo(0f, tween(700, delayMs, FastOutSlowInEasing)) }
    Text(
        word,
        style = MaterialTheme.typography.displaySmall,
        color = Ink.accent,
        modifier = Modifier.drawWithContent {
            drawContent()
            val w = size.width * cover.value
            drawRect(Ink.text, topLeft = Offset(size.width - w, size.height * 0.12f), size = Size(w, size.height * 0.8f))
        },
    )
}

@Composable
fun SeverityChips(r: Report) {
    val counts = r.counts()
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (s in listOf(Severity.CRITICAL, Severity.HIGH, Severity.MEDIUM, Severity.LOW)) {
            val n = counts[s] ?: 0
            if (n == 0) continue
            Text(
                "$n ${s.name.lowercase()}",
                style = MaterialTheme.typography.labelSmall,
                color = if (s == Severity.CRITICAL) Color.White else s.color(),
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (s == Severity.CRITICAL) Ink.crit else s.color().copy(alpha = 0.12f))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
fun FactRow(label: String, values: List<String>, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Ink.accent, modifier = Modifier.width(86.dp).padding(top = 3.dp))
        Column(Modifier.weight(1f)) {
            for (v in values.take(4)) Text(v, style = MaterialTheme.typography.bodyMedium, color = Ink.text)
            if (values.size > 4) Text("+${values.size - 4} more", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
            trailing?.invoke()
        }
    }
}

@Composable
fun FindingRow(f: Finding) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 8.dp).animateContentSize(),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(f.severity.color()))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(f.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Ink.text,
                maxLines = if (open) 6 else 2, overflow = TextOverflow.Ellipsis)
            if (f.detail.isNotBlank()) Text(
                f.detail, style = MaterialTheme.typography.bodySmall, fontFamily = Mono, color = Ink.muted,
                maxLines = if (open) 12 else 1, overflow = TextOverflow.Ellipsis,
            )
            if (open && f.source.isNotBlank()) Text("found in ${f.source}", style = MaterialTheme.typography.bodySmall, color = Ink.dim)
        }
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink.text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Ink.accent, checkedThumbColor = Color(0xFF140B02)),
        )
    }
}

/**
 * The photo with what we found drawn on it. [pixelWidth] is the width of the bitmap the
 * detections were made on; [bitmap] may be a smaller preview of it.
 */
@Composable
fun PhotoWithBoxes(
    bitmap: Bitmap, pixelWidth: Int, faces: List<PxBox>, codes: List<PxBox>, regions: List<PxBox>,
    modifier: Modifier = Modifier, hideFaces: Boolean = false, hideCodes: Boolean = false,
) {
    // Preview the real blur (same function the scrubber uses), not a stand-in, so what you see is what you send.
    val img = remember(bitmap, faces, hideFaces) {
        if (!hideFaces || faces.isEmpty()) bitmap.asImageBitmap() else {
            val k = bitmap.width.toFloat() / (if (pixelWidth > 0) pixelWidth else bitmap.width)
            val copy = bitmap.copy(Bitmap.Config.ARGB_8888, true)
            Scrubber.blurFaces(copy, faces.map { PxBox((it.x * k).toInt(), (it.y * k).toInt(), (it.w * k).toInt(), (it.h * k).toInt(), it.label) }, java.util.Random(7))
            copy.asImageBitmap()
        }
    }
    Box(modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height).clip(RoundedCornerShape(8.dp))) {
        Image(img, null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.matchParentSize()) {
            val k = size.width / (if (pixelWidth > 0) pixelWidth else bitmap.width)
            fun draw(b: PxBox, c: Color, fill: Boolean) {
                val tl = Offset(b.x * k, b.y * k); val sz = Size(b.w * k, b.h * k)
                if (fill) drawRect(Color.Black, tl, sz) else drawRect(c, tl, sz, style = Stroke(2.dp.toPx()))
            }
            if (!hideFaces) faces.forEach { draw(it, Ink.med, false) }
            codes.forEach { draw(it, Ink.high, hideCodes) }
            regions.forEach { draw(it, Color.Black, true) }
        }
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink.panel)
            .border(1.dp, Ink.line, RoundedCornerShape(12.dp)).padding(16.dp),
    ) { content() }
}
