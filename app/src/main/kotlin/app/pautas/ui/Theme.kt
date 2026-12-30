package app.pautas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import app.pautas.R

/**
 * Lápis de regente, azul numa ponta e vermelho na outra, sobre papel branco. Azul: a marca, o que está ativo ou escolhido.
 * Vermelho: só o que vai sair ou pede atenção.
 */
val BRAND = Color(0xFF2140C8)
private val light = lightColorScheme(
    primary = Color(0xFF2140C8), onPrimary = Color.White, primaryContainer = Color(0xFFDCE3FF), onPrimaryContainer = Color(0xFF12267F),
    secondary = Color(0xFF2140C8), onSecondary = Color.White, secondaryContainer = Color(0xFFDCE3FF), onSecondaryContainer = Color(0xFF12267F),
    tertiary = Color(0xFFD3302B), onTertiary = Color.White, error = Color(0xFFC4261F), onError = Color.White,
    background = Color(0xFFDEE4EC), onBackground = Color(0xFF141A2E), surface = Color.White, onSurface = Color(0xFF141A2E),
    surfaceVariant = Color(0xFFE9EDF4), onSurfaceVariant = Color(0xFF525C73), surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE3E8F1), outline = Color(0xFF79839A), outlineVariant = Color(0xFFCBD3E0),
)

/** À noite escurecem só as barras e o fundo; a folha continua branca. */
private val dark = darkColorScheme(
    primary = Color(0xFFAFC0FF), onPrimary = Color(0xFF0B1B66), primaryContainer = Color(0xFF263A96), onPrimaryContainer = Color(0xFFDCE3FF),
    secondary = Color(0xFFAFC0FF), onSecondary = Color(0xFF0B1B66), secondaryContainer = Color(0xFF263A96), onSecondaryContainer = Color(0xFFDCE3FF),
    tertiary = Color(0xFFFFB4AB), onTertiary = Color(0xFF690005), error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    background = Color(0xFF0E1119), onBackground = Color(0xFFE6E9F2), surface = Color(0xFF1A1F2B), onSurface = Color(0xFFE6E9F2),
    surfaceVariant = Color(0xFF262C3A), onSurfaceVariant = Color(0xFFA9B2C6), surfaceContainerLowest = Color(0xFF141822), surfaceContainerLow = Color(0xFF1A1F2B), surfaceContainer = Color(0xFF1F2532),
    surfaceContainerHigh = Color(0xFF232A38), surfaceContainerHighest = Color(0xFF2C3445), outline = Color(0xFF7C879F), outlineVariant = Color(0xFF363E50),
)

/** Besley: a clarendon das capas de partitura impressa. Instrument Sans: todo o resto. */
private val titles = FontFamily(Font(R.font.besley_semibold, FontWeight.SemiBold))
private val sans = FontFamily(Font(R.font.instrument_regular, FontWeight.Normal), Font(R.font.instrument_medium, FontWeight.Medium), Font(R.font.instrument_semibold, FontWeight.SemiBold))
private val type = Typography().run {
    fun TextStyle.title() = copy(fontFamily = titles, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp)
    fun TextStyle.ui() = copy(fontFamily = sans, letterSpacing = .2.sp)
    copy(displaySmall = displaySmall.title(), headlineLarge = headlineLarge.title(), headlineMedium = headlineMedium.title(), headlineSmall = headlineSmall.title(), titleLarge = titleLarge.title(), titleMedium = titleMedium.title(),
        titleSmall = titleSmall.ui().copy(fontWeight = FontWeight.SemiBold), bodyLarge = bodyLarge.ui(), bodyMedium = bodyMedium.ui(), bodySmall = bodySmall.ui().copy(fontSize = 13.sp, lineHeight = 18.sp),
        labelLarge = labelLarge.ui().copy(fontWeight = FontWeight.SemiBold), labelMedium = labelMedium.ui(), labelSmall = labelSmall.ui())
}
private val shapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(10.dp), large = RoundedCornerShape(14.dp), extraLarge = RoundedCornerShape(20.dp))

@Composable fun PautasTheme(night: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) = MaterialTheme(if (night) dark else light, shapes = shapes, typography = type, content = content)

/** O que fica escrito sobre a folha branca, seja qual for o tema. */
@Composable fun OnPaper(content: @Composable () -> Unit) = PautasTheme(false) { androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content) }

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
    val Tie = icon("M2,9c3.5,7.6 16.5,7.6 20,0 -2.6,10.4 -17.4,10.4 -20,0z")
    val Folder = icon("M10,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2h-8l-2,-2zM20,18H4V6h5.2l2,2H20v10z")
    val Import = icon("M19,9h-4V3H9v6H5l7,7 7,-7zM11,11V5h2v6h1.2L12,13.2 9.8,11H11zM5,18v2h14v-2H5z")
    val Share = icon("M18,16.08c-0.76,0 -1.44,0.3 -1.96,0.77L8.91,12.7c0.05,-0.23 0.09,-0.46 0.09,-0.7s-0.04,-0.47 -0.09,-0.7l7.05,-4.11c0.54,0.5 1.25,0.81 2.04,0.81 1.66,0 3,-1.34 3,-3s-1.34,-3 -3,-3 -3,1.34 -3,3c0,0.24 0.04,0.47 0.09,0.7L8.04,9.81C7.5,9.31 6.79,9 6,9c-1.66,0 -3,1.34 -3,3s1.34,3 3,3c0.79,0 1.5,-0.31 2.04,-0.81l7.12,4.16c-0.05,0.21 -0.08,0.43 -0.08,0.65 0,1.61 1.31,2.92 2.92,2.92s2.92,-1.31 2.92,-2.92 -1.31,-2.92 -2.92,-2.92z")
    val Refresh = icon("M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4l-2.35,2.35z")
    val Slur = icon("M2,16C5,6.5 19,6.5 22,16C18.5,9 5.5,9 2,16z")
    val Letters = icon("M5,4v3h5.5v12h3V7H19V4z")
    val Cut = icon("M9.64,7.64c0.23,-0.5 0.36,-1.05 0.36,-1.64 0,-2.21 -1.79,-4 -4,-4S2,3.79 2,6s1.79,4 4,4c0.59,0 1.14,-0.13 1.64,-0.36L10,12l-2.36,2.36C7.14,14.13 6.59,14 6,14c-2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4c0,-0.59 -0.13,-1.14 -0.36,-1.64L12,14l7,7h3v-1L9.64,7.64zM6,8c-1.1,0 -2,-0.89 -2,-2s0.9,-2 2,-2 2,0.89 2,2 -0.9,2 -2,2zM6,20c-1.1,0 -2,-0.89 -2,-2s0.9,-2 2,-2 2,0.89 2,2 -0.9,2 -2,2zM19,3l-6,6 2,2 7,-7V3z")
    val Close = icon("M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z")
    val Read = icon("M12,6.5C10.2,5.2 7.6,4.5 5,4.5c-1.4,0 -2.8,0.2 -4,0.7v14.3c1.2,-0.5 2.6,-0.7 4,-0.7 2.6,0 5.2,0.7 7,2 1.8,-1.3 4.4,-2 7,-2 1.4,0 2.8,0.2 4,0.7V5.2c-1.2,-0.5 -2.6,-0.7 -4,-0.7 -2.6,0 -5.2,0.7 -7,2zM21,17c-0.7,-0.1 -1.3,-0.2 -2,-0.2 -2.1,0 -4.2,0.5 -6,1.4V8.2c1.6,-1.1 3.8,-1.7 6,-1.7 0.7,0 1.3,0.1 2,0.2z")
    val Sync = icon("M12,4V1L8,5l4,4V6c3.31,0 6,2.69 6,6 0,1.01 -0.25,1.97 -0.7,2.8l1.46,1.46C19.54,15.03 20,13.57 20,12c0,-4.42 -3.58,-8 -8,-8zM12,18c-3.31,0 -6,-2.69 -6,-6 0,-1.01 0.25,-1.97 0.7,-2.8L5.24,7.74C4.46,8.97 4,10.43 4,12c0,4.42 3.58,8 8,8v3l4,-4 -4,-4v3z")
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

/** Botão da paleta: glifo musical, ícone ou texto curto; [name] aparece ao lado do ícone. */
@Composable
fun PaletteButton(label: String, on: Boolean = false, enabled: Boolean = true, glyph: String? = null, icon: ImageVector? = null, text: String? = null, space: Float = 6f, width: Dp = 48.dp, name: String? = null, tint: Color? = null, onClick: () -> Unit) {
    Row(
        Modifier.height(48.dp).widthIn(min = width).clip(RoundedCornerShape(12.dp)).background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
            .clickable(enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label; selected = on }.alpha(if (enabled) 1f else .35f).then(if (name != null) Modifier.padding(start = 12.dp, end = 16.dp) else Modifier),
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) {
            if (tint != null) androidx.compose.foundation.layout.Box(Modifier.size(20.dp).clip(RoundedCornerShape(10.dp)).background(tint)) else when {
                glyph != null -> MusicGlyph(glyph, Modifier.size(if (name != null) 24.dp else width, 44.dp), space)
                icon != null -> Icon(icon, null)
                else -> Text(text ?: label, style = MaterialTheme.typography.labelLarge)
            }
            if (name != null) Text(name, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
        }
    }
}
