package com.libreproject.core.designsystem

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.libreproject.core.model.DocumentFamily

object LibreSpacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
}

object DocumentFamilyTokens {
    val WriterAccent = Color(0xFF1A6AC4)
    val CalcAccent = Color(0xFF188038)
    val ImpressAccent = Color(0xFFD9531E)
    val DrawAccent = Color(0xFFB37400)
    val MathAccent = Color(0xFF455A64)
    val BaseAccent = Color(0xFF7B2CBF)

    fun accentColor(family: DocumentFamily): Color = when (family) {
        DocumentFamily.WRITER -> WriterAccent
        DocumentFamily.CALC -> CalcAccent
        DocumentFamily.IMPRESS -> ImpressAccent
        DocumentFamily.DRAW -> DrawAccent
        DocumentFamily.MATH -> MathAccent
        DocumentFamily.BASE -> BaseAccent
    }

    /** [accentColor], made lighter or darker as far as small text of it on [background] needs. */
    fun readableAccent(family: DocumentFamily, background: Color): Color {
        val accent = accentColor(family)
        val target = if (background.luminance() < 0.18f) Color.White else Color.Black
        return (0..MAX_ACCENT_STEPS).asSequence()
            .map { lerp(accent, target, it / MAX_ACCENT_STEPS.toFloat()) }
            .firstOrNull { contrast(it, background) >= MIN_TEXT_CONTRAST } ?: target
    }

    /** The contrast ratio of WCAG. */
    internal fun contrast(one: Color, other: Color): Float {
        val lighter = maxOf(one.luminance(), other.luminance())
        val darker = minOf(one.luminance(), other.luminance())
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    internal const val MIN_TEXT_CONTRAST = 4.5f
    private const val MAX_ACCENT_STEPS = 20
}

/** Colours of the document canvas around and under the rendered tiles (the pages stay as the engine draws them). */
@Immutable
data class DocumentCanvasColors(
    val desk: Color,
    val tilePlaceholder: Color,
    val tileBorder: Color,
) {
    companion object {
        val Light = DocumentCanvasColors(
            desk = Color(0xFFECEFF1),
            tilePlaceholder = Color(0xFFF8FAFC),
            tileBorder = Color(0xFFE2E8F0),
        )
        val Dark = DocumentCanvasColors(
            desk = Color(0xFF1B1F23),
            tilePlaceholder = Color(0xFF262B31),
            tileBorder = Color(0xFF3A4048),
        )

        /** The set matching the current [MaterialTheme] (dark when its surface is dark). */
        @Composable
        @ReadOnlyComposable
        fun current(): DocumentCanvasColors =
            if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Dark else Light
    }
}

/**
 * Slideshow colours. A running show is always on a dark stage, whatever the app theme, so these are
 * deliberately theme-independent.
 */
object SlideshowColorTokens {
    val Stage = Color(0xFF101418)
    val OnStage = Color(0xFFFFFFFF)
    val OnStageMuted = Color(0xFFB0BEC5)
    val SlideBorder = Color(0xFFCCCCCC)
    val Laser = Color(0xFFFF1744)
    val LaserHalo = Color(0x55FF1744)
    val LaserHaloExternal = Color(0x60FF1744)
}

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF146C2E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFA7F5B4),
    onPrimaryContainer = Color(0xFF002109),
    inversePrimary = Color(0xFF8CD89A),
    secondary = Color(0xFF3E6373),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC2E8FB),
    onSecondaryContainer = Color(0xFF001F29),
    tertiary = Color(0xFF8A5016),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDCC2),
    onTertiaryContainer = Color(0xFF2E1500),
    background = Color(0xFFF8FAF6),
    onBackground = Color(0xFF191C19),
    surface = Color(0xFFF8FAF6),
    onSurface = Color(0xFF191C19),
    surfaceVariant = Color(0xFFE0E5DF),
    onSurfaceVariant = Color(0xFF424942),
    surfaceTint = Color(0xFF146C2E),
    inverseSurface = Color(0xFF2E312E),
    inverseOnSurface = Color(0xFFEFF2EC),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF727971),
    outlineVariant = Color(0xFFC2C9BF),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF8FAF6),
    surfaceDim = Color(0xFFD8DBD6),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F4F0),
    surfaceContainer = Color(0xFFECEFEA),
    surfaceContainerHigh = Color(0xFFE6E9E4),
    surfaceContainerHighest = Color(0xFFE1E4DF),
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF8CD89A),
    onPrimary = Color(0xFF003914),
    primaryContainer = Color(0xFF005320),
    onPrimaryContainer = Color(0xFFA7F5B4),
    inversePrimary = Color(0xFF146C2E),
    secondary = Color(0xFFA6CCDF),
    onSecondary = Color(0xFF093543),
    secondaryContainer = Color(0xFF254B5B),
    onSecondaryContainer = Color(0xFFC2E8FB),
    tertiary = Color(0xFFFFB77C),
    onTertiary = Color(0xFF4D2700),
    tertiaryContainer = Color(0xFF6D3A00),
    onTertiaryContainer = Color(0xFFFFDCC2),
    background = Color(0xFF111411),
    onBackground = Color(0xFFE2E3DE),
    surface = Color(0xFF111411),
    onSurface = Color(0xFFE2E3DE),
    surfaceVariant = Color(0xFF3F4940),
    onSurfaceVariant = Color(0xFFC2C9BF),
    surfaceTint = Color(0xFF8CD89A),
    inverseSurface = Color(0xFFE2E3DE),
    inverseOnSurface = Color(0xFF2E312E),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8C938B),
    outlineVariant = Color(0xFF424942),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF373A36),
    surfaceDim = Color(0xFF111411),
    surfaceContainerLowest = Color(0xFF0C0F0C),
    surfaceContainerLow = Color(0xFF191C19),
    surfaceContainer = Color(0xFF1D201D),
    surfaceContainerHigh = Color(0xFF272B27),
    surfaceContainerHighest = Color(0xFF323632),
)

private val LibreTypography = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun LibreTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = LibreTypography,
        content = content,
    )
}
