// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dev.quantumbagel.autobahn.core.screen.ThemeRef

/** Android's font size where [PersonalTextSize] has already multiplied it; null where nothing has. */
private val LocalAndroidFontScale = compositionLocalOf<Float?> { null }

/** Android's own font size, whatever has been put on top of it here. Give this to [TextScaling], never the density's. */
@Composable
fun androidFontScale(): Float = LocalAndroidFontScale.current ?: LocalDensity.current.fontScale

/**
 * Draws [content] at the person's text size ([ThemeRef.textScale], Settings, Appearance) on top of Android's: what
 * lies over the windows (Apps, Control Center, Overview, Talk, the edit bar, notices) is as large as the text in them.
 */
@Composable
fun PersonalTextSize(theme: ThemeRef, content: @Composable () -> Unit) {
    val outer = LocalDensity.current
    val android = androidFontScale()
    val scale = TextScaling.effective(theme.textScale, android)
    // At the size Android would use anyway its own density stays, with its gentler steps for large text.
    val density = remember(outer, scale) { if (scale == outer.fontScale) outer else Density(outer.density, scale) }
    CompositionLocalProvider(LocalDensity provides density, LocalAndroidFontScale provides android, content = content)
}

/** From this text size on, names go under their icons and may take a second line instead of being cut off. */
const val LARGE_TEXT_FROM: Float = 1.3f

/** How many lines the name of a control or a page may take. */
fun labelLines(fontScale: Float): Int = if (fontScale > LARGE_TEXT_FROM) 2 else 1

@Composable
fun labelLines(): Int = labelLines(LocalDensity.current.fontScale)
