// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.tile.BuiltInTiles

/**
 * The layouts a person can start from. Each is plain data built from tiles and empty windows, so it goes through the
 * same rules and fit checks as any other screen, and each has an arrangement for every display shape that fits all
 * four reference displays.
 */
enum class StarterLayout(val id: String) {
    /** Destinations beside what is playing. Needs an app that opens map locations. */
    NAVIGATION_MEDIA("navigation_media"),

    /** The time beside what is playing. Needs nothing. */
    CLOCK_MEDIA("clock_media"),

    /** What is playing beside the car's speed and trip. For a connected car. */
    MEDIA_VEHICLE("media_vehicle"),

    /** Two empty windows side by side, for two apps. */
    TWO_APPS("two_apps"),

    /** One empty window, for one app. */
    ONE_APP("one_app"),

    /** One empty window to build on. */
    CUSTOM("custom"),
    ;

    companion object {
        fun of(id: String): StarterLayout? = entries.firstOrNull { it.id == id }
    }
}

/** What the device can do, as far as choosing a starter layout goes. */
data class StarterCapabilities(
    /** An installed app opens map locations, so the Places tile can start a route. */
    val navigation: Boolean,
    /** The person uses, or has connected, a car. */
    val car: Boolean,
    /** Apps can run inside windows now. */
    val appWindows: Boolean,
)

object StarterLayouts {
    /**
     * The starters worth offering on a device with [capabilities], best first. Nothing is offered that would open on
     * a tile that cannot work here; [StarterLayout.CUSTOM] is always last.
     */
    fun offered(capabilities: StarterCapabilities): List<StarterLayout> = buildList {
        if (capabilities.navigation) add(StarterLayout.NAVIGATION_MEDIA)
        add(StarterLayout.CLOCK_MEDIA)
        if (capabilities.car) add(StarterLayout.MEDIA_VEHICLE)
        if (capabilities.appWindows) {
            add(StarterLayout.TWO_APPS)
            add(StarterLayout.ONE_APP)
        }
        add(StarterLayout.CUSTOM)
    }

    /** The starter a fresh install opens with: navigation and media when a route can be started, else clock and media. */
    fun recommended(capabilities: StarterCapabilities): StarterLayout =
        if (capabilities.navigation) StarterLayout.NAVIGATION_MEDIA else StarterLayout.CLOCK_MEDIA

    /**
     * [starter] as a layout. Only tiles in [available] are used (pass the ids the host really draws); a tile that is
     * not available becomes an empty window, so the shape of the layout stays.
     */
    fun layout(starter: StarterLayout, available: Set<String> = ALL_TILES): ScreenLayout {
        fun tile(id: String, config: Map<String, String> = emptyMap()): PaneContent =
            if (id in available) PaneContent.Tile(id, config) else PaneContent.Empty

        fun panes(vararg contents: PaneContent): List<Pane> =
            contents.mapIndexed { i, c -> Pane(PaneId("p${i + 1}"), c) }

        return when (starter) {
            StarterLayout.NAVIGATION_MEDIA -> pair(
                panes(tile(BuiltInTiles.PLACES), tile(BuiltInTiles.MEDIA)), firstWeight = 3.0, secondWeight = 2.0,
            )

            StarterLayout.CLOCK_MEDIA -> pair(
                panes(tile(BuiltInTiles.CLOCK, CLOCK_CONFIG), tile(BuiltInTiles.MEDIA)),
                firstWeight = 1.0, secondWeight = 1.0,
            )

            StarterLayout.MEDIA_VEHICLE -> {
                val p = panes(
                    tile(BuiltInTiles.MEDIA), tile(BuiltInTiles.VEHICLE, VEHICLE_CONFIG), tile(BuiltInTiles.TRIP),
                )
                val leaf = p.map { LayoutNode.Leaf(it.id) }
                ScreenLayout(
                    p,
                    wide = LayoutNode.Split(
                        Axis.ROW,
                        listOf(leaf[0].copy(weight = 3.0), LayoutNode.Split(Axis.COLUMN, leaf.drop(1), weight = 2.0)),
                    ),
                    portrait = LayoutNode.Split(Axis.COLUMN, leaf),
                )
            }

            StarterLayout.TWO_APPS -> pair(panes(PaneContent.Empty, PaneContent.Empty), 1.0, 1.0)
            StarterLayout.ONE_APP, StarterLayout.CUSTOM -> ScreenLayout.single(panes(PaneContent.Empty).single())
        }
    }

    /** [starter] as a whole document for a fresh install: the layout, an automatic rail and the default look. */
    fun document(starter: StarterLayout, available: Set<String> = ALL_TILES): ScreenDocument =
        ScreenDocument(revision = 1, layout = layout(starter, available), rail = RailConfig(autoDock = true))

    /** Two windows side by side, and one above the other on a portrait display. */
    private fun pair(panes: List<Pane>, firstWeight: Double, secondWeight: Double): ScreenLayout {
        val first = LayoutNode.Leaf(panes[0].id, firstWeight)
        val second = LayoutNode.Leaf(panes[1].id, secondWeight)
        return ScreenLayout(
            panes,
            wide = LayoutNode.Split(Axis.ROW, listOf(first, second)),
            portrait = LayoutNode.Split(Axis.COLUMN, listOf(first, second)),
        )
    }

    private val CLOCK_CONFIG = mapOf("format" to "system")
    private val VEHICLE_CONFIG = mapOf("reading" to "speed")

    private val ALL_TILES: Set<String> = setOf(
        BuiltInTiles.CLOCK, BuiltInTiles.MEDIA, BuiltInTiles.PLACES, BuiltInTiles.VEHICLE, BuiltInTiles.TRIP,
    )
}
