// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.input.TalkEvent
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.link.session.VideoFormat

/** The car picture as a `:core` display, from the negotiated video format. */
object CarProfiles {
    const val NAME: String = "Car display"

    /**
     * The UI is drawn at the picture's size (`VideoFormat.uiSize`, the frame without the car's margins) at the head
     * unit's density, so the dashboard's dp on the car are the car's own.
     */
    fun from(format: VideoFormat, name: String = NAME, driverOnRight: Boolean = false): DisplayProfile = DisplayProfile(
        name,
        maxOf(1, format.uiSize.width),
        maxOf(1, format.uiSize.height),
        format.densityDpi.takeIf { it > 0 } ?: DEFAULT_DPI,
        driverOnRight,
    )

    /**
     * The fallback key for per-car preferences when the head unit did not identify itself ([CarKeysFor.preferences]):
     * the picture, so cars with the same picture size and density share preferences.
     */
    fun preferenceKey(profile: DisplayProfile): String =
        "$PICTURE${profile.widthPx}x${profile.heightPx}@${profile.densityDpi}"

    /** Whether [key] is one of those: it can stand for several cars. */
    fun isPicture(key: String): Boolean = key.startsWith(PICTURE)

    private const val PICTURE = "picture:"

    private const val DEFAULT_DPI = 160
}

/**
 * Car keys to the same intents the rail sends, from the car's display. `:car`'s `KeyRouter` reports Home and Back once
 * per press and Talk's press once ([TalkEvent.Pressed], rate-limited), whether or not the car sends a release (the
 * earlier project's car sent its voice key as a press with no release). So Talk acts on the press; a release that does
 * arrive ([TalkEvent.Released]) acts no second time.
 */
object CarKeyIntents {
    fun home(car: DisplayProfile): OnDisplay = OnDisplay(car, SurfaceIntent.RailTapped(RailItem.Home))

    fun back(car: DisplayProfile): HomeIntent = OnDisplay(car, ShellIntent.Back)

    fun talk(car: DisplayProfile, event: TalkEvent): OnDisplay? = when (event) {
        TalkEvent.Pressed -> OnDisplay(car, SurfaceIntent.RailTapped(RailItem.Talk))
        is TalkEvent.Released -> null
    }
}
