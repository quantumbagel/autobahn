// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import kotlin.math.pow

/** The three looks the dashboard has. */
enum class Appearance { DAY, NIGHT, HIGH_CONTRAST }

/** Colours as 0xAARRGGBB, so palettes are plain data and their contrast is tested on the JVM. */
data class Palette(
    val appearance: Appearance,
    val background: Int,
    val surface: Int,
    val surfaceRaised: Int,
    val onSurface: Int,
    val onSurfaceMuted: Int,
    /** Hairlines and quiet frames. Never the only sign of a control: that is [control]. */
    val outline: Int,
    /** The edge of a control that has no fill: a text field, a switch that is off. */
    val control: Int,
    val rail: Int,
    val onRail: Int,
    val accent: Int,
    val onAccent: Int,
    val warning: Int,
)

/**
 * The accent colours offered in settings. The stored value is always one of these hex strings or the core default.
 * [SIGNAL] is the one a fresh install starts with; [BLUE] is `:core`'s document default, which screens saved before
 * the redesign keep.
 */
enum class AccentChoice(val hex: String) {
    SIGNAL("#2EB88F"),
    BLUE("#3D7BFF"),
    TEAL("#00A3A3"),
    GREEN("#2E9E5B"),
    AMBER("#E0A100"),
    ORANGE("#F26B1D"),
    MAGENTA("#C2409A"),
    ;

    companion object {
        fun of(hex: String): AccentChoice? = entries.firstOrNull { it.hex.equals(hex, ignoreCase = true) }
    }
}

/**
 * Turns the document's [ThemeRef] and the host's light condition into a [Palette]. [ThemeMode.AUTO] follows the
 * system (or, on a car, its night signal, passed as [hostDark]). The accent is adjusted until it can be read as text on
 * windows, pages and raised rows (4.5:1, WCAG AA) and stands out from the field behind them (3:1, 4.5:1 in high
 * contrast), so no accent choice can make a word or a control disappear.
 */
object ThemeResolver {
    fun appearance(mode: ThemeMode, hostDark: Boolean): Appearance = when (mode) {
        ThemeMode.AUTO -> if (hostDark) Appearance.NIGHT else Appearance.DAY
        ThemeMode.DAY -> Appearance.DAY
        ThemeMode.NIGHT -> Appearance.NIGHT
        ThemeMode.HIGH_CONTRAST -> Appearance.HIGH_CONTRAST
    }

    fun resolve(theme: ThemeRef, hostDark: Boolean): Palette = palette(appearance(theme.mode, hostDark), theme.accent)

    fun palette(appearance: Appearance, accentHex: String): Palette {
        val base = when (appearance) {
            Appearance.DAY -> DAY
            Appearance.NIGHT -> NIGHT
            Appearance.HIGH_CONTRAST -> HIGH_CONTRAST
        }
        return accented(base, accentHex)
    }

    private fun accented(base: Palette, accentHex: String): Palette {
        val wanted = parseHex(accentHex) ?: parseHex(ThemeRef().accent)!!
        val field = if (base.appearance == Appearance.HIGH_CONTRAST) TEXT_CONTRAST else GRAPHIC_CONTRAST
        val accent = ensureContrast(wanted, base.background) {
            contrast(it, base.background) >= field && contrast(it, base.surface) >= TEXT_CONTRAST &&
                    contrast(it, base.surfaceRaised) >= TEXT_CONTRAST && contrast(it, base.rail) >= GRAPHIC_CONTRAST
        }
        val onAccent = if (contrast(accent, BLACK) >= contrast(accent, WHITE)) BLACK else WHITE
        return base.copy(accent = accent, onAccent = onAccent)
    }

    /**
     * The palette of what floats over the dashboard without dimming it (Talk): always dark, one step lighter than the
     * rail, in the day and night themes alike, so it reads as part of the rail and never melts into a window of the
     * same tone behind it. High contrast keeps its own black and white.
     */
    fun overlay(theme: ThemeRef, hostDark: Boolean): Palette {
        if (appearance(theme.mode, hostDark) == Appearance.HIGH_CONTRAST) return resolve(theme, hostDark)
        return accented(OVERLAY, theme.accent)
    }

    /** `#RRGGBB` to opaque ARGB, or null. */
    fun parseHex(hex: String): Int? {
        if (!Regex("#[0-9A-Fa-f]{6}").matches(hex)) return null
        return (0xFF000000L or hex.substring(1).toLong(16)).toInt()
    }

    /** WCAG 2 contrast ratio of two opaque colours, 1.0 to 21.0. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** True when [palette]'s background is light, so the status and navigation bars need dark icons. */
    fun lightBackground(palette: Palette): Boolean = luminance(palette.background) > 0.5

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((color shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    /**
     * Mixes [color] towards white or black until it is [enough]: away from the background first, and the other way for
     * one that is too dark for the rail, which is ink by day too. The steps are finer than the range that suits both.
     */
    private fun ensureContrast(color: Int, background: Int, enough: (Int) -> Boolean): Int {
        if (enough(color)) return color
        val away = if (luminance(background) < 0.5) listOf(WHITE, BLACK) else listOf(BLACK, WHITE)
        for (toward in away) {
            for (step in 1..100) {
                val mixed = mix(color, toward, step / 100.0)
                if (enough(mixed)) return mixed
            }
        }
        return away.first()
    }

    private fun mix(a: Int, b: Int, t: Double): Int {
        fun ch(shift: Int): Int {
            val x = (a shr shift) and 0xFF
            val y = (b shr shift) and 0xFF
            return (x + (y - x) * t).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** WCAG 2 AA: for text of any size, and for what only has to be seen (an icon, the edge of a control). */
    const val TEXT_CONTRAST: Double = 4.5
    const val GRAPHIC_CONTRAST: Double = 3.0

    private const val WHITE: Int = 0xFFFFFFFF.toInt()
    private const val BLACK: Int = 0xFF000000.toInt()

    // Paper and ink. Windows are warm paper on a slightly darker field (the gaps between them); the rail is ink in
    // every appearance, so its controls look the same by day and by night.
    val DAY: Palette = Palette(
        appearance = Appearance.DAY,
        background = 0xFFDADCDF.toInt(),
        surface = 0xFFF6F5F1.toInt(),
        surfaceRaised = 0xFFE9E8E3.toInt(),
        onSurface = 0xFF15171A.toInt(),
        onSurfaceMuted = 0xFF555B63.toInt(),
        outline = 0xFFBFC2C6.toInt(),
        control = 0xFF747981.toInt(),
        rail = 0xFF15171A.toInt(),
        onRail = 0xFFF1EFEA.toInt(),
        accent = 0,
        onAccent = 0,
        warning = 0xFF8F4300.toInt(),
    )

    // Graphite and bone: near-black field, windows one step up, warm off-white text that does not glare at night.
    val NIGHT: Palette = Palette(
        appearance = Appearance.NIGHT,
        background = 0xFF070809.toInt(),
        surface = 0xFF131517.toInt(),
        surfaceRaised = 0xFF1F2225.toInt(),
        onSurface = 0xFFEDEBE6.toInt(),
        onSurfaceMuted = 0xFFA3A8AE.toInt(),
        outline = 0xFF30343A.toInt(),
        control = 0xFF6E747C.toInt(),
        rail = 0xFF070809.toInt(),
        onRail = 0xFFEDEBE6.toInt(),
        accent = 0,
        onAccent = 0,
        warning = 0xFFF2B45A.toInt(),
    )

    private val OVERLAY: Palette = NIGHT.copy(
        background = 0xFF131517.toInt(),
        surface = 0xFF1F2225.toInt(),
        surfaceRaised = 0xFF2D3136.toInt(),
        outline = 0xFF41464D.toInt(),
        control = 0xFF858B93.toInt(),
    )

    val HIGH_CONTRAST: Palette = Palette(
        appearance = Appearance.HIGH_CONTRAST,
        background = 0xFF000000.toInt(),
        surface = 0xFF000000.toInt(),
        surfaceRaised = 0xFF1C1C1C.toInt(),
        onSurface = 0xFFFFFFFF.toInt(),
        onSurfaceMuted = 0xFFE6E6E6.toInt(),
        outline = 0xFFFFFFFF.toInt(),
        control = 0xFFFFFFFF.toInt(),
        rail = 0xFF000000.toInt(),
        onRail = 0xFFFFFFFF.toInt(),
        accent = 0,
        onAccent = 0,
        warning = 0xFFFFD54F.toInt(),
    )
}
