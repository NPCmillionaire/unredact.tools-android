package tools.unredact.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import tools.unredact.app.core.Box as PxBox
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Drag to draw black boxes over anything else (names on screens, house numbers, documents). Tap a box to remove it. */
@Composable
fun RegionEditor(item: Item, onDone: (List<PxBox>) -> Unit, onCancel: () -> Unit) {
    val bmp = item.preview ?: return
    val r = item.report ?: return
    val img = remember(bmp) { bmp.asImageBitmap() }
    val regions = remember { mutableStateListOf<PxBox>().apply { addAll(item.options.regions) } }
    var drag by remember { mutableStateOf<Rect?>(null) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    // view px -> detection-bitmap px
    val k = if (viewSize.width > 0) r.pixelWidth.toFloat() / viewSize.width else 1f

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().padding(16.dp)) {
        Text("Drag over anything you want gone", style = MaterialTheme.typography.titleMedium, color = Ink.text)
        Text("Solid black: unlike blur or pixelation, it can't be undone. Tap a box to remove it.",
            style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height)
                    .onSizeChanged { viewSize = it }
                    .pointerInput(k) {
                        detectTapGestures { p ->
                            val hit = regions.lastOrNull { b ->
                                p.x * k in b.x.toFloat()..(b.x + b.w).toFloat() && p.y * k in b.y.toFloat()..(b.y + b.h).toFloat()
                            }
                            if (hit != null) regions.remove(hit)
                        }
                    }
                    .pointerInput(k) {
                        var start = Offset.Zero
                        detectDragGestures(
                            onDragStart = { start = it; drag = Rect(it, it) },
                            onDrag = { change, _ ->
                                val p = change.position
                                val cx = p.x.coerceIn(0f, size.width.toFloat()); val cy = p.y.coerceIn(0f, size.height.toFloat())
                                drag = Rect(min(start.x, cx), min(start.y, cy), max(start.x, cx), max(start.y, cy))
                            },
                            onDragEnd = {
                                drag?.let { d ->
                                    if (abs(d.width) > 8 && abs(d.height) > 8) regions += PxBox(
                                        (d.left * k).toInt(), (d.top * k).toInt(), (d.width * k).toInt(), (d.height * k).toInt(), "region")
                                }
                                drag = null
                            },
                            onDragCancel = { drag = null },
                        )
                    },
            ) {
                Image(img, null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
                Canvas(Modifier.matchParentSize()) {
                    for (b in regions) drawRect(Color.Black, Offset(b.x / k, b.y / k), Size(b.w / k, b.h / k))
                    for (b in r.faces) drawRect(Ink.med, Offset(b.x / k, b.y / k), Size(b.w / k, b.h / k), style = Stroke(2.dp.toPx()))
                    drag?.let {
                        drawRect(Color.Black.copy(alpha = 0.7f), it.topLeft, it.size)
                        drawRect(Ink.accent, it.topLeft, it.size, style = Stroke(2.dp.toPx()))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(10.dp)) { Text("Cancel") }
            OutlinedButton(onClick = { regions.clear() }, enabled = regions.isNotEmpty(),
                modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(10.dp)) { Text("Clear") }
            Button(onClick = { onDone(regions.toList()) }, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(10.dp)) { Text("Done") }
        }
    }
}
