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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.render.PressTone
import dev.quantumbagel.autobahn.render.RingIndication

/** The resolved palette for whatever is being drawn below; the dashboard and settings both read it. */
val LocalPalette = staticCompositionLocalOf { ThemeResolver.palette(Appearance.DAY) }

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

    /** Corners: windows on the dashboard, buttons and fields, groups of rows, sheets. No other radius is used. */
    val windowCorner = 12.dp
    val controlCorner = 12.dp
    val groupCorner = 16.dp
    val sheetCorner = 20.dp

    val control = RoundedCornerShape(controlCorner)
    val group = RoundedCornerShape(groupCorner)
    val sheet = RoundedCornerShape(topStart = sheetCorner, topEnd = sheetCorner)
    val panel = RoundedCornerShape(sheetCorner)

    /** The widest a page's reading column gets. */
    val pageWidth = 640.dp

    /** How dark the field behind a sheet goes. */
    const val SCRIM_ALPHA = 0.55f
}

/**
 * Overpass, which comes from the lettering of road signs (`res/font`, see THIRD_PARTY_NOTICES.md). It has Latin letters; Android's own font
 * steps in for every other script.
 */
@OptIn(ExperimentalTextApi::class)
val RoadFont: FontFamily = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map {
        Font(R.font.overpass, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
    },
)

/** Words stand in the middle of their line, so a button's label is in the middle of the button. */
private val MIDDLE = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun text(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Double = 0.0) = TextStyle(
    fontFamily = RoadFont, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.em, lineHeightStyle = MIDDLE,
)

/**
 * A page's title is clearly larger and bolder than a row's, and a row's is bolder than what explains it. The same styles serve pages on the
 * phone and (through the dashboard's own density) text in the car picture, where 1 sp is 1 dp of the car's display.
 */
private val DashTypography = Typography(
    displayLarge = text(56, 60),
    displayMedium = text(44, 48),
    displaySmall = text(36, 40),
    headlineLarge = text(32, 38, FontWeight.Bold, -0.015),
    headlineMedium = text(28, 34, FontWeight.Bold, -0.015),
    headlineSmall = text(28, 34, FontWeight.Bold, -0.015),
    titleLarge = text(22, 28, FontWeight.SemiBold, -0.008),
    titleMedium = text(18, 24, FontWeight.SemiBold),
    titleSmall = text(16, 22, FontWeight.SemiBold),
    bodyLarge = text(18, 25),
    bodyMedium = text(16, 22),
    bodySmall = text(14, 20),
    labelLarge = text(17, 22, FontWeight.Bold),
    labelMedium = text(14, 18, FontWeight.SemiBold),
    labelSmall = text(13, 16, FontWeight.SemiBold),
)

private val DashShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(Dash.controlCorner),
    medium = RoundedCornerShape(Dash.controlCorner),
    large = RoundedCornerShape(Dash.sheetCorner),
    extraLarge = RoundedCornerShape(Dash.sheetCorner),
)

/**
 * Every Material role comes from the [Palette], so no library default colour ever shows. The assistant's and App windows' own pages see only
 * these roles: `primaryContainer` is the main button, `errorContainer` the one that deletes and `tertiary` the same as words, `surfaceDim` is
 * what can't be pressed yet, and `inversePrimary` the road line before anything has happened.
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
            primary = accent, onPrimary = onAccent, primaryContainer = p.signal.toColor(), onPrimaryContainer = p.onSignal.toColor(),
            inversePrimary = p.lane.toColor(),
            secondary = accent, onSecondary = onAccent, secondaryContainer = raised, onSecondaryContainer = text,
            tertiary = p.dangerInk.toColor(), onTertiary = surface, tertiaryContainer = raised, onTertiaryContainer = text,
            background = background, onBackground = text,
            surface = surface, onSurface = text, surfaceVariant = raised, onSurfaceVariant = muted,
            surfaceTint = Color.Transparent, inverseSurface = text, inverseOnSurface = surface,
            error = warning, onError = surface, errorContainer = p.danger.toColor(), onErrorContainer = p.onDanger.toColor(),
            outline = outline, outlineVariant = hairline, scrim = Color.Black,
            surfaceBright = surface, surfaceDim = p.sunk.toColor(),
            surfaceContainerLowest = surface, surfaceContainerLow = surface, surfaceContainer = surface,
            surfaceContainerHigh = raised, surfaceContainerHighest = raised,
        )
    } else {
        darkColorScheme(
            primary = accent, onPrimary = onAccent, primaryContainer = p.signal.toColor(), onPrimaryContainer = p.onSignal.toColor(),
            inversePrimary = p.lane.toColor(),
            secondary = accent, onSecondary = onAccent, secondaryContainer = raised, onSecondaryContainer = text,
            tertiary = p.dangerInk.toColor(), onTertiary = surface, tertiaryContainer = raised, onTertiaryContainer = text,
            background = background, onBackground = text,
            surface = surface, onSurface = text, surfaceVariant = raised, onSurfaceVariant = muted,
            surfaceTint = Color.Transparent, inverseSurface = text, inverseOnSurface = surface,
            error = warning, onError = surface, errorContainer = p.danger.toColor(), onErrorContainer = p.onDanger.toColor(),
            outline = outline, outlineVariant = hairline, scrim = Color.Black,
            surfaceBright = raised, surfaceDim = p.sunk.toColor(),
            surfaceContainerLowest = background, surfaceContainerLow = surface, surfaceContainer = surface,
            surfaceContainerHigh = raised, surfaceContainerHighest = raised,
        )
    }
}

private val PRESS_AND_FOCUS = RingIndication(PressTone)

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
