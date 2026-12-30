// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.render.RingIndication

/** The resolved palette for whatever is being drawn below; the dashboard and settings both read it. */
val LocalPalette = staticCompositionLocalOf { ThemeResolver.palette(Appearance.DAY, AccentChoice.SIGNAL.hex) }

fun Int.toColor(): Color = Color(this)

/**
 * Sizes and shapes shared by every screen, so spacing and targets are the same everywhere. See docs/DESIGN.md.
 *
 * Touch targets: [TARGET] is the least any control gets on a phone or tablet page; [CAR_TARGET] is the least a control
 * gets on the dashboard and on anything drawn in the car picture (rail items, window controls, sheet rows, Talk).
 */
object Dash {
    /** Spacing steps: 4, 8, 12, 16, 24, 32. Nothing in between. */
    val space1 = 4.dp
    val space2 = 8.dp
    val space3 = 12.dp
    val space4 = 16.dp
    val space6 = 24.dp
    val space8 = 32.dp

    /** The least height of a control on a phone or tablet page. */
    val TARGET = 56.dp

    /** The least size of a control on the dashboard and in the car picture. */
    val CAR_TARGET = 76.dp

    /** Corners: windows on the dashboard, rows and buttons, sheets. No other radius is used. */
    val windowCorner = 12.dp
    val controlCorner = 14.dp
    val sheetCorner = 20.dp

    val control = RoundedCornerShape(controlCorner)
    val sheet = RoundedCornerShape(topStart = sheetCorner, topEnd = sheetCorner)
    val panel = RoundedCornerShape(sheetCorner)

    /** The widest a page's reading column gets. */
    val pageWidth = 640.dp

    /** How dark the field behind a sheet goes. */
    const val SCRIM_ALPHA = 0.55f
}

/**
 * System fonts only. Six sizes with a clear step between them; titles are Medium, everything else Regular. The same
 * styles serve pages on the phone and (through the dashboard's own density) text in the car picture, where 1 sp is
 * 1 dp of the car's display.
 */
private val DashTypography = Typography(
    displayLarge = TextStyle(fontSize = 56.sp, lineHeight = 60.sp, fontWeight = FontWeight.Light),
    displayMedium = TextStyle(fontSize = 44.sp, lineHeight = 48.sp, fontWeight = FontWeight.Light),
    displaySmall = TextStyle(fontSize = 36.sp, lineHeight = 40.sp, fontWeight = FontWeight.Normal),
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
    titleSmall = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 18.sp, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

private val DashShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(Dash.controlCorner),
    medium = RoundedCornerShape(Dash.controlCorner),
    large = RoundedCornerShape(Dash.sheetCorner),
    extraLarge = RoundedCornerShape(Dash.sheetCorner),
)

/**
 * Every Material role comes from the [Palette], so no library default colour (the purple containers) ever shows:
 * a selected chip, a tonal button or a switch track is paper, ink or the accent, like everything else.
 */
internal fun colorScheme(p: Palette): ColorScheme {
    val accent = p.accent.toColor()
    val onAccent = p.onAccent.toColor()
    val background = p.background.toColor()
    val surface = p.surface.toColor()
    val raised = p.surfaceRaised.toColor()
    val text = p.onSurface.toColor()
    val muted = p.onSurfaceMuted.toColor()
    // Material draws the edge of a text field and of a switch that is off in `outline`, and hairlines in the variant.
    val outline = p.control.toColor()
    val hairline = p.outline.toColor()
    val warning = p.warning.toColor()
    return if (p.appearance == Appearance.DAY) {
        lightColorScheme(
            primary = accent, onPrimary = onAccent, primaryContainer = raised, onPrimaryContainer = text,
            inversePrimary = accent,
            secondary = accent, onSecondary = onAccent, secondaryContainer = raised, onSecondaryContainer = text,
            tertiary = accent, onTertiary = onAccent, tertiaryContainer = raised, onTertiaryContainer = text,
            background = background, onBackground = text,
            surface = surface, onSurface = text, surfaceVariant = raised, onSurfaceVariant = muted,
            surfaceTint = Color.Transparent, inverseSurface = text, inverseOnSurface = surface,
            error = warning, onError = surface, errorContainer = raised, onErrorContainer = warning,
            outline = outline, outlineVariant = hairline, scrim = Color.Black,
            surfaceBright = surface, surfaceDim = background,
            surfaceContainerLowest = surface, surfaceContainerLow = surface, surfaceContainer = surface,
            surfaceContainerHigh = raised, surfaceContainerHighest = raised,
        )
    } else {
        darkColorScheme(
            primary = accent, onPrimary = onAccent, primaryContainer = raised, onPrimaryContainer = text,
            inversePrimary = accent,
            secondary = accent, onSecondary = onAccent, secondaryContainer = raised, onSecondaryContainer = text,
            tertiary = accent, onTertiary = onAccent, tertiaryContainer = raised, onTertiaryContainer = text,
            background = background, onBackground = text,
            surface = surface, onSurface = text, surfaceVariant = raised, onSurfaceVariant = muted,
            surfaceTint = Color.Transparent, inverseSurface = text, inverseOnSurface = surface,
            error = warning, onError = surface, errorContainer = raised, onErrorContainer = warning,
            outline = outline, outlineVariant = hairline, scrim = Color.Black,
            surfaceBright = raised, surfaceDim = background,
            surfaceContainerLowest = background, surfaceContainerLow = surface, surfaceContainer = surface,
            surfaceContainerHigh = raised, surfaceContainerHighest = raised,
        )
    }
}

private val PRESS_AND_FOCUS = RingIndication(ripple())

/**
 * Almost everything has a ring, so the tone under it stays faint: a stronger one made the words of a lit button hard to read. It is a little more
 * than Material's for its few buttons without a ring, in dialogs. The rest is Material's default.
 */
@OptIn(ExperimentalMaterial3Api::class)
private val FOCUS_TONE = RippleConfiguration(
    rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.12f, hoveredAlpha = 0.08f, pressedAlpha = 0.1f),
)

/**
 * Material 3 driven by a [Palette], so settings and sheets match the dashboard's day, night or high-contrast look.
 * With [textSize] text is also as large as the person chose for the dashboard ([PersonalTextSize]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutobahnTheme(palette: Palette, textSize: ThemeRef? = null, content: @Composable () -> Unit) {
    val colors = colorScheme(palette)
    // Pages painted with Modifier.background don't get a Surface's default foreground.
    CompositionLocalProvider(LocalPalette provides palette, LocalContentColor provides colors.onSurface) {
        MaterialTheme(
            colorScheme = colors,
            typography = DashTypography,
            shapes = DashShapes,
        ) {
            // Inside MaterialTheme, which provides its own.
            CompositionLocalProvider(
                LocalIndication provides PRESS_AND_FOCUS, LocalRippleConfiguration provides FOCUS_TONE,
            ) { if (textSize == null) content() else PersonalTextSize(textSize, content) }
        }
    }
}
