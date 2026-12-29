// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

/**
 * Every structural limit of a screen document, in one place. Size limits that depend on a display live in
 * `geometry.PaneMinimums`; per-tile minimums live in the tile registry.
 */
object ScreenLimits {
    /** Panes in one layout, of any kind. A display may have room for fewer: `DisplayProfile.maxWindows`. */
    const val MAX_PANES: Int = 8

    /** Split levels above the deepest pane. */
    const val MAX_DEPTH: Int = 3

    /** Pinned shortcuts. A rail may have room for fewer: `RailLayout.pinLimit`. */
    const val MAX_SHORTCUTS: Int = 8

    const val MAX_NAMED_SCREENS: Int = 16

    /** Sets of windows on one display. */
    const val MAX_SETS: Int = 16

    /** Open apps in no set that are remembered. */
    const val MAX_RESTING: Int = 12
    const val MAX_NAME_LENGTH: Int = 32

    const val MAX_CONFIG_ENTRIES: Int = 16
    const val MAX_CONFIG_KEY: Int = 32
    const val MAX_CONFIG_VALUE: Int = 256

    const val MIN_TEXT_SCALE: Double = 1.0
    const val MAX_TEXT_SCALE: Double = 1.5
    const val MIN_ICON_SCALE: Double = 0.75
    const val MAX_ICON_SCALE: Double = 1.5

    val PACKAGE_NAME: Regex = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    val TILE_ID: Regex = Regex("[a-z][a-z0-9_]{0,31}")
    val ACCENT: Regex = Regex("#[0-9A-Fa-f]{6}")
    val WALLPAPER: Regex = Regex("[a-z0-9][a-z0-9_-]{0,39}")
}

/** What kind of problem a [ScreenProblem] is. */
enum class ProblemCode {
    /** The document's shape: ids, references, arrangements. */
    STRUCTURE,
    TOO_MANY_PANES,
    TOO_DEEP,
    DUPLICATE_APP,
    UNKNOWN_TILE,

    /** A pane is smaller than its content needs on a display. */
    TOO_SMALL,

    /** The rail's items are below the touch-target size on a display. */
    RAIL_CROWDED,

    /** A value out of range (theme, config, names). */
    VALUE,
}

/**
 * One reason a document cannot be shown or committed, as a sentence for the user ([detail]), with the [pane] and the
 * [profile] (display name) it concerns when it concerns one. Two problems with the same [key] are the same problem.
 */
data class ScreenProblem(
    val code: ProblemCode,
    val detail: String,
    val pane: PaneId? = null,
    val profile: String? = null,
) {
    val key: Triple<ProblemCode, PaneId?, String?> get() = Triple(code, pane, profile)
}

/** Names of named screens: trimmed, 1–[ScreenLimits.MAX_NAME_LENGTH] characters, no control characters. */
object ScreenNames {
    fun normalize(name: String): String? {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > ScreenLimits.MAX_NAME_LENGTH) return null
        if (trimmed.any { it.isISOControl() }) return null
        return trimmed
    }

    fun same(a: String, b: String): Boolean = a.equals(b, ignoreCase = true)

    /**
     * A name for a layout nobody typed one for, from what its windows are called: "Maps and Music". Never one of [taken]:
     * the next one is "Maps and Music 2". As many windows as fit in the length of a name are in it, in order.
     *
     * @param and joins the last two and [comma] those before, as formats with two places (`%1$s and %2$s`).
     * @param fallback the name when no window has one.
     */
    fun automatic(windows: List<String>, taken: Collection<String>, and: String, comma: String, fallback: String): String {
        val names = windows.map { it.filterNot(Char::isISOControl).trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        fun joined(count: Int): String = names.take(count).let { few ->
            if (few.size == 1) few.single() else and.format(few.dropLast(1).reduce { a, b -> comma.format(a, b) }, few.last())
        }
        val whole = (names.size downTo 1).map(::joined).firstOrNull { it.length <= ScreenLimits.MAX_NAME_LENGTH }
            ?: names.firstOrNull() ?: fallback
        return generateSequence(1) { it + 1 }.map { n ->
            val number = if (n == 1) "" else " $n"
            whole.take(ScreenLimits.MAX_NAME_LENGTH - number.length).trim() + number
        }.first { name -> taken.none { same(it, name) } }
    }
}

/**
 * The rules a document must satisfy whatever display shows it. Display-dependent fit and registry-dependent rules are
 * in `geometry.FitValidator`, which includes these.
 */
object ScreenRules {
    fun check(doc: ScreenDocument): List<ScreenProblem> = buildList {
        val layout = doc.layout
        val ids = layout.ids
        if (ids.isEmpty()) add(ScreenProblem(ProblemCode.STRUCTURE, "A layout needs at least one window."))
        ids.groupBy { it }.filter { it.value.size > 1 }.keys.forEach {
            add(ScreenProblem(ProblemCode.STRUCTURE, "Two windows have the same id.", it))
        }
        if (ids.size > ScreenLimits.MAX_PANES) {
            add(
                ScreenProblem(
                    ProblemCode.TOO_MANY_PANES,
                    "A layout holds at most ${ScreenLimits.MAX_PANES} windows. This one has ${ids.size}."
                )
            )
        }
        arrangementProblems("wide", layout.wide, ids)
        layout.compact?.let { arrangementProblems("compact", it, ids) }
        layout.portrait?.let { arrangementProblems("portrait", it, ids) }
        layout.panes.filter { it.content is PaneContent.App }
            .groupBy { (it.content as PaneContent.App).packageName }
            .filter { it.value.size > 1 }
            .forEach { (pkg, panes) ->
                add(
                    ScreenProblem(
                        ProblemCode.DUPLICATE_APP,
                        "$pkg can be in only one window.",
                        panes[1].id
                    )
                )
            }
        layout.panes.forEach { contentProblems(it) }
        doc.fullscreen?.let {
            if (it !in ids) add(
                ScreenProblem(
                    ProblemCode.STRUCTURE,
                    "The full-screen window isn't in this layout."
                )
            )
        }
        val minimized = layout.minimizedPanes
        minimized.forEach {
            val problem = when {
                it !in ids -> "The minimized window isn't in this layout."
                minimized.count { other -> other == it } > 1 -> "A window is minimized twice."
                minimized.containsAll(ids) -> "The only window can't be minimized."
                it == doc.fullscreen -> "A window can't be minimized and full screen."
                else -> null
            }
            if (problem != null) add(ScreenProblem(ProblemCode.STRUCTURE, problem, it))
        }
        setProblems(doc)
        railProblems(doc.rail)
        themeProblems(doc.theme)
        doc.activeScreen?.let {
            if (ScreenNames.normalize(it) != it) add(
                ScreenProblem(
                    ProblemCode.VALUE,
                    "$it isn't a valid layout name."
                )
            )
        }
    }

    private fun MutableList<ScreenProblem>.setProblems(doc: ScreenDocument) {
        val sets = doc.sets
        if (sets.others.isEmpty() && sets.resting.isEmpty()) return
        val ids = doc.allSets.map { it.id }
        if (ids.size > ScreenLimits.MAX_SETS) {
            add(ScreenProblem(ProblemCode.VALUE, "There can be at most ${ScreenLimits.MAX_SETS} sets. Close one first."))
        }
        if (ids.toSet().size != ids.size) add(ScreenProblem(ProblemCode.STRUCTURE, "Two sets have the same id."))
        // Each has to stand by itself, as it is on screen when it is visited.
        sets.others.forEach { addAll(check(doc.copy(layout = it.layout, fullscreen = null, sets = SetShelf()))) }
        sets.resting.forEach { contentProblems(it) }
    }

    private fun MutableList<ScreenProblem>.arrangementProblems(which: String, root: LayoutNode, ids: List<PaneId>) {
        val leaves = root.leaves()
        leaves.groupBy { it }.filter { it.value.size > 1 }.keys.forEach {
            add(ScreenProblem(ProblemCode.STRUCTURE, "The layout for $which screens shows a window twice.", it))
        }
        (leaves.toSet() - ids.toSet()).forEach {
            add(
                ScreenProblem(
                    ProblemCode.STRUCTURE,
                    "The layout for $which screens has a window that doesn't exist.",
                    it
                )
            )
        }
        (ids.toSet() - leaves.toSet()).forEach {
            add(ScreenProblem(ProblemCode.STRUCTURE, "The layout for $which screens leaves out a window.", it))
        }
        if (root.depth() > ScreenLimits.MAX_DEPTH) {
            add(
                ScreenProblem(
                    ProblemCode.TOO_DEEP,
                    "The layout for $which screens is nested too deep. Use at most ${ScreenLimits.MAX_DEPTH} levels."
                )
            )
        }
        nodeProblems(which, root)
    }

    private fun MutableList<ScreenProblem>.nodeProblems(which: String, node: LayoutNode) {
        if (!node.weight.isFinite() || node.weight <= 0.0) {
            add(
                ScreenProblem(
                    ProblemCode.STRUCTURE,
                    "The layout for $which screens has a size that isn't above zero."
                )
            )
        }
        if (node is LayoutNode.Split) {
            if (node.children.size < 2) add(
                ScreenProblem(
                    ProblemCode.STRUCTURE,
                    "The layout for $which screens has a split with fewer than two parts."
                )
            )
            node.children.forEach { nodeProblems(which, it) }
        }
    }

    private fun MutableList<ScreenProblem>.contentProblems(pane: Pane) {
        when (val c = pane.content) {
            is PaneContent.Tile -> {
                if (!ScreenLimits.TILE_ID.matches(c.tileId)) add(
                    ScreenProblem(
                        ProblemCode.VALUE,
                        "${c.tileId} isn't a valid tile.",
                        pane.id
                    )
                )
                if (c.config.size > ScreenLimits.MAX_CONFIG_ENTRIES ||
                    c.config.any { (k, v) -> k.isEmpty() || k.length > ScreenLimits.MAX_CONFIG_KEY || v.length > ScreenLimits.MAX_CONFIG_VALUE }
                ) {
                    add(ScreenProblem(ProblemCode.VALUE, "A tile's settings are too large.", pane.id))
                }
            }

            is PaneContent.App -> if (!ScreenLimits.PACKAGE_NAME.matches(c.packageName)) {
                add(ScreenProblem(ProblemCode.VALUE, "${c.packageName} isn't a valid app.", pane.id))
            }

            is PaneContent.Widget -> if (!ScreenLimits.PACKAGE_NAME.matches(c.provider.packageName)) {
                add(
                    ScreenProblem(
                        ProblemCode.VALUE,
                        "${c.provider.packageName} isn't a valid app.",
                        pane.id
                    )
                )
            }

            PaneContent.Empty -> Unit
        }
    }

    private fun MutableList<ScreenProblem>.railProblems(rail: RailConfig) {
        if (rail.shortcuts.size > ScreenLimits.MAX_SHORTCUTS) {
            add(
                ScreenProblem(
                    ProblemCode.RAIL_CROWDED,
                    "The rail holds at most ${ScreenLimits.MAX_SHORTCUTS} shortcuts besides Home and Talk."
                )
            )
        }
        rail.shortcuts.groupBy { it.packageName }.filter { it.value.size > 1 }.keys.forEach {
            add(ScreenProblem(ProblemCode.STRUCTURE, "$it is pinned to the rail twice."))
        }
        rail.shortcuts.filterNot { ScreenLimits.PACKAGE_NAME.matches(it.packageName) }.forEach {
            add(ScreenProblem(ProblemCode.VALUE, "${it.packageName} isn't a valid app."))
        }
    }

    private fun MutableList<ScreenProblem>.themeProblems(theme: ThemeRef) {
        if (!ScreenLimits.ACCENT.matches(theme.accent)) add(
            ScreenProblem(
                ProblemCode.VALUE,
                "The accent color must look like #RRGGBB."
            )
        )
        if (theme.textScale !in ScreenLimits.MIN_TEXT_SCALE..ScreenLimits.MAX_TEXT_SCALE) {
            add(
                ScreenProblem(
                    ProblemCode.VALUE,
                    "Text size must be between ${ScreenLimits.MIN_TEXT_SCALE} and ${ScreenLimits.MAX_TEXT_SCALE}."
                )
            )
        }
        if (theme.iconScale !in ScreenLimits.MIN_ICON_SCALE..ScreenLimits.MAX_ICON_SCALE) {
            add(
                ScreenProblem(
                    ProblemCode.VALUE,
                    "Icon size must be between ${ScreenLimits.MIN_ICON_SCALE} and ${ScreenLimits.MAX_ICON_SCALE}."
                )
            )
        }
        theme.wallpaper?.let {
            if (!ScreenLimits.WALLPAPER.matches(it)) add(
                ScreenProblem(
                    ProblemCode.VALUE,
                    "$it isn't a wallpaper."
                )
            )
        }
    }
}
