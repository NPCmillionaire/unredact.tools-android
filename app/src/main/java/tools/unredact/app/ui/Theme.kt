package tools.unredact.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import tools.unredact.app.core.Severity

/** Tokens lifted from unredact.tools/site/assets/site.css so the app and site read as one product. */
object Ink {
    val bg = Color(0xFF0D0D0F)
    val panel = Color(0xFF151518)
    val panel2 = Color(0xFF1C1C20)
    val line = Color(0xFF2A2A30)
    val text = Color(0xFFF2EFE9)
    val muted = Color(0xFF9B978F)
    val dim = Color(0xFF6B6862)
    val accent = Color(0xFFFF8A1F)
    val crit = Color(0xFFC4271B)
    val high = Color(0xFFFF5A4A)
    val med = Color(0xFFF0B429)
    val low = Color(0xFF4FC3D9)
    val ok = Color(0xFF4ADE80)
}

fun Severity.color(): Color = when (this) {
    Severity.CRITICAL -> Ink.crit
    Severity.HIGH -> Ink.high
    Severity.MEDIUM -> Ink.med
    Severity.LOW -> Ink.low
    Severity.INFO -> Ink.dim
}

val Mono = FontFamily.Monospace

private val type = Typography(
    displaySmall = TextStyle(fontWeight = FontWeight.Black, fontSize = 34.sp, lineHeight = 38.sp, letterSpacing = (-0.5).sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, letterSpacing = 0.2.sp),
    labelSmall = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.2.sp),
)

@Composable
fun UnredactTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ink.accent, onPrimary = Color(0xFF140B02),
            secondary = Ink.text, onSecondary = Ink.bg,
            background = Ink.bg, onBackground = Ink.text,
            surface = Ink.panel, onSurface = Ink.text,
            surfaceVariant = Ink.panel2, onSurfaceVariant = Ink.muted,
            outline = Ink.line, outlineVariant = Ink.line,
            error = Ink.high,
        ),
        typography = type,
        content = content,
    )
}
