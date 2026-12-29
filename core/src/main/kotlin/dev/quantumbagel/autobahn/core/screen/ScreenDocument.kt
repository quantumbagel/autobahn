// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Which arrangement of a screen a display uses. Chosen from the display's width by the geometry package. */
@Serializable
enum class SizeClass {
    @SerialName("compact")
    COMPACT,

    @SerialName("wide")
    WIDE,
}

/**
 * The shape of a display, which decides the arrangement it shows and the rail position it defaults to. Width alone
 * ([SizeClass]) cannot tell the 800 × 480 dp car from a portrait phone; the shape can.
 *
 * - [WIDE]: landscape, 960 dp wide or more (the factory car at 1162.7 dp, tablets).
 * - [COMPACT_LANDSCAPE]: landscape and narrower than that (the 800 × 480 dp car).
 * - [PORTRAIT]: taller than wide, of any width (a phone held upright).
 *
 * Not stored in documents; derived from a display by `DisplayProfile.shape`.
 */
enum class DisplayShape {
    WIDE,
    COMPACT_LANDSCAPE,
    PORTRAIT,
}

/**
 * The panes of a screen and how they are arranged. Every arrangement references every pane exactly once
 * ([ScreenRules]), so the set of panes is the same at every size; only positions and weights differ.
 *
 * Arrangements, most specific first: [portrait] for portrait displays, [compact] for compact displays, [wide] for the
 * rest. Both optional ones fall back: a portrait display without a [portrait] arrangement shows [compact], and one
 * without that shows [wide]; a compact landscape display without [compact] shows [wide]. A document that has only
 * [wide] and [compact] (every document written before [portrait] existed) therefore shows exactly what it always did.
 *
 * @param minimized the window that was minimized last: open but not shown, on any display. It stays in [panes] with its
 *   id and content, and in every stored arrangement with its place and size; [arrangementFor] leaves it out, so the others
 *   use its room. Clearing this field ([restoring]) is therefore the whole of restoring it, and a build that does not know
 *   the field shows the window where it was.
 * @param alsoMinimized those minimized before it, the latest first. An earlier build shows them where they were.
 */
@Serializable(with = ScreenLayoutSerializer::class)
data class ScreenLayout(
    val panes: List<Pane>,
    val wide: LayoutNode,
    val compact: LayoutNode? = null,
    val portrait: LayoutNode? = null,
    val minimized: PaneId? = null,
    val alsoMinimized: List<PaneId> = emptyList(),
) {
    val ids: List<PaneId> get() = panes.map { it.id }

    /** Every minimized window, the latest first. */
    val minimizedPanes: List<PaneId> get() = listOfNotNull(minimized) + alsoMinimized

    fun isMinimized(id: PaneId?): Boolean = id != null && (id == minimized || id in alsoMinimized)

    /** The panes that are not minimized. */
    val shownPanes: List<Pane> get() = panes.filterNot { isMinimized(it.id) }

    fun content(id: PaneId): PaneContent? = panes.firstOrNull { it.id == id }?.content

    /** This layout with every minimized window back in its place. */
    fun restored(): ScreenLayout = copy(minimized = null, alsoMinimized = emptyList())

    /** This layout with [id] back in its place, or without it as a minimized window when it is closed. */
    fun restoring(id: PaneId): ScreenLayout = minimizing(minimizedPanes - id)

    fun minimizing(id: PaneId): ScreenLayout = minimizing(listOf(id) + (minimizedPanes - id))

    private fun minimizing(ids: List<PaneId>) = copy(minimized = ids.firstOrNull(), alsoMinimized = ids.drop(1))

    /** The arrangement a display of [sizeClass] shows. Width only; prefer [arrangementFor] with a [DisplayShape]. */
    fun arrangementFor(sizeClass: SizeClass): LayoutNode =
        shown(if (sizeClass == SizeClass.COMPACT) compact ?: wide else wide)

    /**
     * This layout with the arrangement [sizeClass] uses replaced (the shared one when there is no compact one). [node]
     * has every pane, the minimized ones too.
     */
    fun withArrangementFor(sizeClass: SizeClass, node: LayoutNode): ScreenLayout =
        if (sizeClass == SizeClass.COMPACT && compact != null) copy(compact = node) else copy(wide = node)

    /**
     * The arrangement a display of [shape] shows, with the fallbacks described on [ScreenLayout] and without the
     * minimized windows. Paths into it (dividers, splits) are what edits take.
     */
    fun arrangementFor(shape: DisplayShape): LayoutNode = shown(storedArrangementFor(shape))

    /** The arrangement behind [arrangementFor], with every pane in it: what an edit changes. */
    fun storedArrangementFor(shape: DisplayShape): LayoutNode = when (shape) {
        DisplayShape.WIDE -> wide
        DisplayShape.COMPACT_LANDSCAPE -> compact ?: wide
        DisplayShape.PORTRAIT -> portrait ?: compact ?: wide
    }

    private fun shown(stored: LayoutNode): LayoutNode = minimizedPanes.fold(stored) { tree, id -> tree.without(id) ?: tree }

    /**
     * This layout with the arrangement [shape] uses replaced: the stored one it falls back to when it has no
     * arrangement of its own, so an edit on a portrait phone without a portrait arrangement changes the shared compact
     * one, exactly as before. [node] has every pane, the minimized ones too ([storedArrangementFor]).
     */
    fun withArrangementFor(shape: DisplayShape, node: LayoutNode): ScreenLayout = when (shape) {
        DisplayShape.WIDE -> copy(wide = node)
        DisplayShape.COMPACT_LANDSCAPE -> if (compact != null) copy(compact = node) else copy(wide = node)
        DisplayShape.PORTRAIT -> when {
            portrait != null -> copy(portrait = node)
            compact != null -> copy(compact = node)
            else -> copy(wide = node)
        }
    }

    /** This layout with [transform] applied to every arrangement it has. */
    fun mapArrangements(transform: (LayoutNode) -> LayoutNode): ScreenLayout =
        copy(wide = transform(wide), compact = compact?.let(transform), portrait = portrait?.let(transform))

    /** This layout with [id]'s content replaced. */
    fun withContent(id: PaneId, content: PaneContent): ScreenLayout =
        copy(panes = panes.map { if (it.id == id) it.copy(content = content) else it })

    companion object {
        /** A screen of one pane. */
        fun single(pane: Pane): ScreenLayout = ScreenLayout(listOf(pane), LayoutNode.Leaf(pane.id))
    }
}

/** Where the rail sits. */
@Serializable
enum class DockPosition {
    @SerialName("start")
    START,

    @SerialName("end")
    END,

    @SerialName("top")
    TOP,

    @SerialName("bottom")
    BOTTOM,
    ;

    companion object {
        /**
         * Where the rail goes on a display of [shape] when nobody chose: the driver's side on landscape (the left, unless
         * the driver sits on the right), the bottom on portrait.
         */
        fun defaultFor(shape: DisplayShape, driverOnRight: Boolean = false): DockPosition = when {
            shape == DisplayShape.PORTRAIT -> BOTTOM
            driverOnRight -> END
            else -> START
        }
    }
}

/** A pinned app on the rail. */
@Serializable
data class Shortcut(val packageName: String, val label: String? = null)

/** One place on the rail. [id] is how edits refer to it: `home`, `back`, `talk` or `app:<package>`. */
sealed interface RailItem {
    val id: String

    data object Home : RailItem {
        override val id: String get() = "home"
    }

    /** One step back: a sheet, the focused app, a swap, edit mode, full screen. Always in the same place. */
    data object Back : RailItem {
        override val id: String get() = "back"
    }

    data object Talk : RailItem {
        override val id: String get() = "talk"
    }

    data class App(val shortcut: Shortcut) : RailItem {
        override val id: String get() = APP_PREFIX + shortcut.packageName
    }

    companion object {
        const val APP_PREFIX: String = "app:"
    }
}

/**
 * The rail: its [dock] edge and the user's ordered [shortcuts]. Home, Back and Talk are not stored; [items] always
 * adds them, so no edit or stored file can remove them.
 *
 * @param autoDock true when nobody has chosen an edge: the rail then sits at [DockPosition.defaultFor] each display's
 *   shape (the side, or the bottom on portrait) and [dock] is only what older readers show. False (the default, and
 *   what every document written before this field means) is an explicit choice: the rail is at [dock] on every
 *   display. `SetDockPosition` makes the choice explicit; `UseDefaultDock` hands it back to the shape.
 */
@Serializable(with = RailConfigSerializer::class)
data class RailConfig(
    val dock: DockPosition = DockPosition.START,
    val shortcuts: List<Shortcut> = emptyList(),
    val autoDock: Boolean = false,
) {
    /** The edge the rail is drawn at on a display of [shape]. The one place that resolves it: a choice wins everywhere. */
    fun dockFor(shape: DisplayShape, driverOnRight: Boolean = false): DockPosition =
        if (autoDock) DockPosition.defaultFor(shape, driverOnRight) else dock

    /**
     * Logical commands, not physical slots. The solver reserves the ends for status and Back/Home, fits the
     * shortcuts between them, and leaves Talk available through a Home hold or a hardware key.
     */
    val items: List<RailItem>
        get() = listOf(RailItem.Home) + shortcuts.map { RailItem.App(it) } + RailItem.Back + RailItem.Talk
}

@Serializable
enum class ThemeMode {
    /** Day or night by the light (decided by the renderer). */
    @SerialName("auto")
    AUTO,

    @SerialName("day")
    DAY,

    @SerialName("night")
    NIGHT,

    @SerialName("high_contrast")
    HIGH_CONTRAST,
}

/**
 * The look, by reference only: no binary data travels in a screen document. [wallpaper] names an asset the renderer
 * owns. [textScale] also scales tile minimum sizes in fit validation.
 */
@Serializable
data class ThemeRef(
    val mode: ThemeMode = ThemeMode.AUTO,
    val accent: String = "#3D7BFF",
    val textScale: Double = 1.0,
    val iconScale: Double = 1.0,
    val wallpaper: String? = null,
)

/**
 * The whole dashboard as data, the unit every edit replaces. [revision] identifies one exact content: every change
 * gets a new number and edits computed against an older one are rejected, never merged. [schemaVersion] is the
 * document format; a newer one than this build knows is refused rather than half-read ([ScreenCodec]).
 *
 * @param activeScreen the named screen this one was last saved as or switched to, for display only.
 * @param fullscreen a pane shown alone in the content area; the others stay open but hidden.
 * @param sets the other sets of windows of this display, and what is open besides. [layout] is the set on screen.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ScreenDocument(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val revision: Long = 0,
    val layout: ScreenLayout,
    val rail: RailConfig = RailConfig(),
    val theme: ThemeRef = ThemeRef(),
    val activeScreen: String? = null,
    val fullscreen: PaneId? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sets: SetShelf = SetShelf(),
) {
    /** Equal apart from the revision number. */
    fun sameContentAs(other: ScreenDocument): Boolean = copy(revision = 0) == other.copy(revision = 0)

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}

/** A layout saved under a name ("Weekend"). Rail and theme are preferences of the device, not of a named screen. */
@Serializable
data class NamedScreen(val name: String, val layout: ScreenLayout)

/**
 * The saved layout this screen came from, when what is on screen is no longer the same: "Weekend, changed". Null when it
 * is still the same, or came from none of [saved]. Minimizing a window is not a change: it is put away, not taken out.
 */
fun ScreenDocument.changedFrom(saved: List<NamedScreen>): NamedScreen? =
    activeScreen?.let { name -> saved.firstOrNull { ScreenNames.same(it.name, name) } }
        ?.takeIf { it.layout.restored() != layout.restored() }
