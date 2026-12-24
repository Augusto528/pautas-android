package app.pautas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.pautas.R

private val colors = lightColorScheme(
    primary = Color(0xFF1F2A44), onPrimary = Color(0xFFF6F1E6), primaryContainer = Color(0xFFDDE2EE), onPrimaryContainer = Color(0xFF1F2A44),
    secondary = Color(0xFFC4512D), onSecondary = Color.White, secondaryContainer = Color(0xFFF6DED4), onSecondaryContainer = Color(0xFF5A1F0C),
    background = Color(0xFFECE8DF), onBackground = Color(0xFF1B1D22), surface = Color(0xFFF8F5EE), onSurface = Color(0xFF1B1D22),
    surfaceVariant = Color(0xFFE6E1D5), onSurfaceVariant = Color(0xFF55534D), surfaceContainer = Color(0xFFF3EFE6), surfaceContainerHigh = Color(0xFFF8F5EE),
    surfaceContainerHighest = Color(0xFFE6E1D5), surfaceContainerLow = Color(0xFFFBF9F4), outline = Color(0xFF8A867B), outlineVariant = Color(0xFFD3CDBF),
)

@Composable fun PautasTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors, content = content)

/** Ícones (Material Symbols, Apache 2.0, e alguns próprios). */
object Icons {
    private fun icon(d: String) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(addPathNodes(d), fill = SolidColor(Color.Black)).build()

    val Back = icon("M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z")
    val Undo = icon("M12.5,8c-2.65,0 -5.05,0.99 -6.9,2.6L2,7v9h9l-3.62,-3.62c1.39,-1.16 3.16,-1.88 5.12,-1.88 3.54,0 6.55,2.31 7.6,5.5l2.37,-0.78C21.08,11.03 17.15,8 12.5,8z")
    val Redo = icon("M18.4,10.6C16.55,8.99 14.15,8 11.5,8c-4.65,0 -8.58,3.03 -9.96,7.22L3.9,16c1.05,-3.19 4.05,-5.5 7.6,-5.5 1.95,0 3.73,0.72 5.12,1.88L13,16h9V7l-3.6,3.6z")
    val Pen = icon("M3,17.25V21h3.75L17.81,9.94l-3.75,-3.75L3,17.25zM20.71,7.04c0.39,-0.39 0.39,-1.02 0,-1.41l-2.34,-2.34c-0.39,-0.39 -1.02,-0.39 -1.41,0l-1.83,1.83 3.75,3.75 1.83,-1.83z")
    val Play = icon("M8,5v14l11,-7z")
    val Pause = icon("M6,19h4V5H6v14zM14,5v14h4V5h-4z")
    val Rewind = icon("M6,6h2v12H6zM9.5,12l8.5,6V6z")
    val More = icon("M12,8c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2 -2,0.9 -2,2 0.9,2 2,2zM12,10c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2zM12,16c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2z")
    val Add = icon("M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
    val Delete = icon("M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v12zM19,4h-3.5l-1,-1h-5l-1,1H5v2h14V4z")
    val Copy = icon("M16,1H4c-1.1,0 -2,0.9 -2,2v14h2V3h12V1zM19,5H8c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h11c1.1,0 2,-0.9 2,-2V7c0,-1.1 -0.9,-2 -2,-2zM19,21H8V7h11v14z")
    val Paste = icon("M19,2h-4.18C14.4,0.84 13.3,0 12,0c-1.3,0 -2.4,0.84 -2.82,2H5c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM12,2c0.55,0 1,0.45 1,1s-0.45,1 -1,1 -1,-0.45 -1,-1 0.45,-1 1,-1zM19,20H5V4h2v3h10V4h2v16z")
    val Eraser = icon("M15,3.5l6,6 -9,9H8l-4.5,-4.5zM15,6.3l-4.6,4.6 3.2,3.2 4.6,-4.6zM5,20.5h16v1.8H5z")
    val Select = icon("M3,3h4v2H5v2H3zM17,3h4v4h-2V5h-2zM3,17h2v2h2v2H3zM19,17h2v4h-4v-2h2zM10,3h4v2h-4zM10,19h4v2h-4zM3,10h2v4H3zM19,10h2v4h-2z")
    val Metronome = icon("M9,2h6l4,20H5zM10.6,4l-1.9,10h2.6l5.2,-5.6 -0.9,-4.4zM16.9,10.6L13.8,14h1.8zM8.3,16l-0.8,4h9l-0.8,-4z")
    val Annotate = icon("M4.5,19c-1.6,-0.6 -2,-2.6 -0.6,-4.2C6.6,11.7 12,10.6 12,7.6 12,5.8 9.6,5.4 7.4,7.1L6.2,5.5C9.6,2.8 14,3.9 14,7.6c0,4.2 -5.9,5.5 -8.5,8.5 -0.5,0.6 -0.4,1.2 0.1,1.3 1.9,0.4 5.1,-3.6 7.2,-3.6 1.7,0 1.6,1.6 1.9,2.6 0.3,0.9 1.3,0.6 3.8,-0.9l1,1.7c-3.3,2.1 -6,2.5 -6.8,-0.2 -0.2,-0.7 -0.2,-1.2 -0.5,-1.2C11,15.8 7.5,20.1 4.5,19z")
    val Up = icon("M7.41,15.41L12,10.83l4.59,4.58L18,14l-6,-6 -6,6z")
    val Down = icon("M7.41,8.59L12,13.17l4.59,-4.58L18,10l-6,6 -6,-6z")
}

/** Símbolo musical centralizado pela tinta, já que a fonte tem métricas de linha enormes. */
@Composable
fun MusicGlyph(text: String, modifier: Modifier = Modifier, spaceDp: Float = 6f) {
    val face = LocalContext.current.resources.let { r -> remember(r) { r.getFont(R.font.bravura) } }
    val color = LocalContentColor.current.toArgb()
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val box = remember { android.graphics.Rect() }
    Canvas(modifier) {
        paint.typeface = face; paint.color = color; paint.textSize = 4 * spaceDp * density
        paint.getTextBounds(text, 0, text.length, box)
        drawIntoCanvas { it.nativeCanvas.drawText(text, size.width / 2 - box.exactCenterX(), size.height / 2 - box.exactCenterY(), paint) }
    }
}

fun glyph(vararg cp: Int) = cp.joinToString("") { String(Character.toChars(it)) }

/** Botão da paleta: glifo musical, ícone ou texto curto. */
@Composable
fun PaletteButton(label: String, on: Boolean = false, enabled: Boolean = true, glyph: String? = null, icon: ImageVector? = null, text: String? = null, space: Float = 6f, width: Dp = 48.dp, onClick: () -> Unit) {
    Box(
        Modifier.size(width, 48.dp).clip(RoundedCornerShape(12.dp)).background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
            .clickable(enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label; selected = on }.alpha(if (enabled) 1f else .35f),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) {
            when {
                glyph != null -> MusicGlyph(glyph, Modifier.size(44.dp), space)
                icon != null -> Icon(icon, null)
                else -> Text(text ?: label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
