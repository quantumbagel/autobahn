// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef

/** The three looks the dashboard has. */
enum class Appearance { DAY, NIGHT, HIGH_CONTRAST }

/** Colours as 0xAARRGGBB, so palettes are plain data and their contrast is tested on the JVM. */
data class Palette(
    val appearance: Appearance,
    /** The field behind the windows and behind the groups of a page. */
    val background: Int,
    /** Paper: a window, a group of rows, a sheet. */
    val surface: Int,
    /** A quiet button on paper, and what is pressed or held there. */
    val surfaceRaised: Int,
    /** What can't be pressed yet. */
    val sunk: Int,
    val onSurface: Int,
    val onSurfaceMuted: Int,
    /** Hairlines and quiet frames. Never the only sign of a control: that is [control]. */
    val outline: Int,
    /** The edge of a control that has no fill: a text field, a switch that is off. */
    val control: Int,
    /** Autobahn's green, darker by day: it is read as text on windows, pages and raised rows. */
    val accent: Int,
    val onAccent: Int,
    /** The green of the sign itself: the one main button, and the road line where something is done. Never words or a small mark on paper. */
    val signal: Int,
    val onSignal: Int,
    /** The road line where nothing has happened yet. */
    val lane: Int,
    val warning: Int,
    /** The button that deletes, and the same as words. */
    val danger: Int,
    val onDanger: Int,
    val dangerInk: Int,
)

/** Turns the document's [ThemeRef] and the light, by day or night, into a [Palette]. */
object ThemeResolver {
    /** [ThemeMode.AUTO] goes by [hostDark]: the phone's own day or night, and on a car display the car's night signal. */
    fun appearance(mode: ThemeMode, hostDark: Boolean): Appearance = when (mode) {
        ThemeMode.AUTO -> if (hostDark) Appearance.NIGHT else Appearance.DAY
        ThemeMode.DAY -> Appearance.DAY
        ThemeMode.NIGHT -> Appearance.NIGHT
        ThemeMode.HIGH_CONTRAST -> Appearance.HIGH_CONTRAST
    }

    fun resolve(theme: ThemeRef, hostDark: Boolean): Palette = palette(appearance(theme.mode, hostDark))

    fun palette(appearance: Appearance): Palette = when (appearance) {
        Appearance.DAY -> DAY
        Appearance.NIGHT -> NIGHT
        Appearance.HIGH_CONTRAST -> HIGH_CONTRAST
    }

    private const val SIGNAL = 0xFF2EB88F.toInt()
    private const val ON_SIGNAL = 0xFF0B1210.toInt()

    // One neutral ramp. Windows are paper on a slightly darker field, and Autobahn's own edge is a part of that field.
    private val DAY: Palette = Palette(
        appearance = Appearance.DAY,
        background = 0xFFE6E9E9.toInt(),
        surface = 0xFFFFFFFF.toInt(),
        surfaceRaised = 0xFFE6E9E9.toInt(),
        sunk = 0xFFD3D8D9.toInt(),
        onSurface = 0xFF15181A.toInt(),
        onSurfaceMuted = 0xFF4F565A.toInt(),
        outline = 0xFFC3C9CB.toInt(),
        control = 0xFF6B7377.toInt(),
        accent = 0xFF1B6C54.toInt(),
        onAccent = 0xFFFFFFFF.toInt(),
        signal = SIGNAL,
        onSignal = ON_SIGNAL,
        lane = 0xFFB4BCBE.toInt(),
        warning = 0xFF8F4300.toInt(),
        danger = 0xFFB3261E.toInt(),
        onDanger = 0xFFFFFFFF.toInt(),
        dangerInk = 0xFFB3261E.toInt(),
    )

    // The same at night: a field that is nearly black, and windows one step up from it.
    private val NIGHT: Palette = Palette(
        appearance = Appearance.NIGHT,
        background = 0xFF08090A.toInt(),
        surface = 0xFF17191B.toInt(),
        surfaceRaised = 0xFF2B3033.toInt(),
        sunk = 0xFF1D2022.toInt(),
        onSurface = 0xFFF2F3F3.toInt(),
        onSurfaceMuted = 0xFF9CA3A7.toInt(),
        outline = 0xFF363B3F.toInt(),
        control = 0xFF7B8286.toInt(),
        accent = 0xFF2EB88F.toInt(),
        onAccent = 0xFF000000.toInt(),
        signal = SIGNAL,
        onSignal = ON_SIGNAL,
        lane = 0xFF4A5155.toInt(),
        warning = 0xFFF2B45A.toInt(),
        danger = 0xFFC8372D.toInt(),
        onDanger = 0xFFFFFFFF.toInt(),
        dangerInk = 0xFFFF8A80.toInt(),
    )

    private val HIGH_CONTRAST: Palette = Palette(
        appearance = Appearance.HIGH_CONTRAST,
        background = 0xFF000000.toInt(),
        surface = 0xFF000000.toInt(),
        surfaceRaised = 0xFF1C1C1C.toInt(),
        sunk = 0xFF1C1C1C.toInt(),
        onSurface = 0xFFFFFFFF.toInt(),
        onSurfaceMuted = 0xFFE6E6E6.toInt(),
        outline = 0xFFFFFFFF.toInt(),
        control = 0xFFFFFFFF.toInt(),
        accent = 0xFF2EB88F.toInt(),
        onAccent = 0xFF000000.toInt(),
        signal = SIGNAL,
        onSignal = ON_SIGNAL,
        lane = 0xFF9A9A9A.toInt(),
        warning = 0xFFFFD54F.toInt(),
        danger = 0xFFC8372D.toInt(),
        onDanger = 0xFFFFFFFF.toInt(),
        dangerInk = 0xFFFF8A80.toInt(),
    )
}
