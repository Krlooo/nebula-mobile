package io.github.krlooo.nebula.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Every colour of the app. A contrast test walks the pairs that are drawn. */
internal class Palette(
    val ground: Color,
    val ink: Color,
    val secondary: Color,
    val rule: Color,
    val action: Color,
    val onAction: Color,
    val notice: Color,
    val noticeText: Color,
    val failure: Color,
)

internal val Light = Palette(
    ground = Color(0xFFFCFAF6), ink = Color(0xFF14211F), secondary = Color(0xFF55625F), rule = Color(0xFFD5DAD7),
    action = Color(0xFF075A4E), onAction = Color(0xFFFFFFFF),
    notice = Color(0xFFF9E8CD), noticeText = Color(0xFF5C2E08), failure = Color(0xFF9B2C1F),
)

internal val Dark = Palette(
    ground = Color(0xFF121B20), ink = Color(0xFFFFFFFF), secondary = Color(0xFFB4C0C1), rule = Color(0xFF334247),
    action = Color(0xFFA4EFD1), onAction = Color(0xFF0C2A22),
    notice = Color(0xFF3A2A14), noticeText = Color(0xFFF9DDB0), failure = Color(0xFFF2A79B),
)

/** Figures of the same width, so that byte counts do not jump. */
internal const val TABULAR = "tnum"

@Composable
fun NebulaTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val p = if (dark) Dark else Light
    val colors = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.action, onPrimary = p.onAction,
        background = p.ground, onBackground = p.ink,
        surface = p.ground, onSurface = p.ink, onSurfaceVariant = p.secondary,
        surfaceContainerHigh = p.ground, surfaceContainerHighest = p.rule,
        outline = p.secondary, outlineVariant = p.rule,
        tertiaryContainer = p.notice, onTertiaryContainer = p.noticeText,
        error = p.failure,
    )
    val base = Typography()
    val type = base.copy(
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.ExtraBold, fontSize = 32.sp, lineHeight = 38.sp),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
        bodyLarge = base.bodyLarge.copy(fontFeatureSettings = TABULAR),
        bodyMedium = base.bodyMedium.copy(fontFeatureSettings = TABULAR),
    )
    MaterialTheme(colorScheme = colors, typography = type, content = content)
}
