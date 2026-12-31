// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.select

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.dashboard.OpenApp
import dev.quantumbagel.autobahn.assistant.dashboard.PaneView
import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.dashboard.SetView
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.Resolved
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer

/** The answer to "what does this reference mean". */
sealed interface Resolution {
    data class Ok(val value: Resolved) : Resolution

    /**
     * Ambiguous or stale: the session asks [question] and offers [candidates] instead of guessing. [stale] is true
     * when the reference pointed at something superseded or gone. [outsideWords]: [question] names a result.
     */
    data class NeedsClarification(
        val question: String,
        val candidates: List<Candidate>,
        val stale: Boolean = false,
        val outsideWords: Boolean = false,
    ) : Resolution

    /** Cannot mean anything here (an app that is not installed, a result that cannot be placed). */
    data class Invalid(val reason: String, val outsideWords: Boolean = false) : Resolution
}

/**
 * Resolves symbolic references deterministically, from the selection, the last verified result set and the live
 * screen. It never guesses: anything it cannot pin to exactly one thing comes back as [Resolution.NeedsClarification].
 *
 * Words it understands (after lower-casing and dropping a leading "the"/"my" and a trailing "one"/"pane"):
 * - selection: `that one`, `that`, `it`, `this`, `selected`;
 * - `other one` (the other item when the active set has exactly two and one is selected);
 * - ordinals `first` … `tenth`, `last`, `2`, `2nd`, `#2`, `number 2`;
 * - panes: `focused`, `current`, `other side`/`opposite`/`other pane` (the sibling in a two-pane split),
 *   `left`/`start`, `right`/`end`, `top`, `bottom`, pane ids, `tile:<id>`, `app:<package>`, tile and app names;
 *
 * - sets: `last` (the one that was on screen before), `next`, `previous`, a number, an app in it;
 * - apps also by what they are for ("Maps", "my video app"), where none has that in its name ([AppKind]).
 *
 * An app that is put away or in another set is reached only by its name: focus, ordinals, positions and "the other side" are about what is
 * on screen, and it is never offered as a choice.
 */
class ReferenceResolver(
    private val selection: SelectionView,
    private val dashboard: DashboardHost?,
    private val apps: AppCatalogPort?,
    private val tiles: TileRegistry?,
) {
    /** Resolves [text] as a [kind] reference. [anchor] is a pane already referenced in the same call. */
    fun resolve(kind: RefKind, text: String, anchor: PaneId? = null): Resolution {
        val n = normalize(text)
        if (n.isEmpty()) return Resolution.Invalid("I didn't catch which one.")
        return when (kind) {
            RefKind.NONE -> Resolution.Invalid("I can't use that here.")
            RefKind.ITEM -> item(n, text)
            RefKind.PAGE -> page(n, text)
            RefKind.PANE -> pane(n, text, anchor)
            RefKind.OPEN -> pane(n, text, anchor, anywhere = true)
            RefKind.NEIGHBOR -> neighbor(n, text, anchor)
            RefKind.CONTENT -> content(n, text)
            RefKind.CONTENTS -> contents(text)
            RefKind.APP -> app(n, text, anchor)
            RefKind.SET -> set(n)
        }
    }

    // ------------------------------------------------------------------ sets

    private fun set(n: String): Resolution {
        val sets = view()?.sets.orEmpty()
        val here = sets.indexOfFirst { it.current }
        fun ask(among: List<SetView>) = Resolution.NeedsClarification("Which set do you mean?", among.map { Candidate("${it.number}", it.said()) })
        fun ok(set: SetView) = Resolution.Ok(Resolved.Set(set.id))
        val which = n.removeSuffix(" set").removePrefix("set ").trim()
        if (which in THIS_SET) return sets.getOrNull(here)?.let(::ok) ?: Resolution.Invalid("There are no sets.")
        if (sets.size < 2 && (which in OTHER_SET || which == "last" || which == "next" || which == "previous")) return Resolution.Invalid("There's only one set.")
        when {
            which == "last" -> sets.firstOrNull { it.last }?.let { return ok(it) }
            which == "next" -> return ok(sets[(here + 1) % sets.size])
            which == "previous" -> return ok(sets[(here + sets.size - 1) % sets.size])
            which in OTHER_SET -> return if (sets.size == 2) ok(sets[1 - here]) else ask(sets.filterNot { it.current })
        }
        ordinal(which)?.let { i ->
            return sets.getOrNull(i)?.let(::ok) ?: Resolution.Invalid(if (sets.size == 1) "There's only one set." else "There are only ${sets.size} sets.")
        }
        val app = which.removePrefix("one ").removePrefix("with ").removePrefix("the ").removePrefix("app:")
        val exact = sets.filter { set -> set.apps.any { normalize(it.label) == app || it.descriptor == "app:$app" || it.descriptor == app } }
        val found = exact.ifEmpty { sets.filter { set -> set.apps.any { normalize(it.label).contains(app) } } }
        // Somebody who asks for the set with an app doesn't mean the one in front of them.
        val meant = if (found.size > 1) found.filterNot { it.current } else found
        return when (meant.size) {
            1 -> ok(meant.single())
            0 -> Resolution.NeedsClarification("No set has \"$app\". Which set do you mean?", sets.map { Candidate("${it.number}", it.said()) })
            else -> ask(meant)
        }
    }

    // ------------------------------------------------------------------ items

    /**
     * Whether [text] is about something that was found or chosen: a word such as "that one", an id, or the name of something in the
     * present list. If not, it can only be the name of something else. "22" is a song where no list has that many. [only]: what
     * "this" can mean, where that isn't just anything ([dev.quantumbagel.autobahn.assistant.tool.Param.only]).
     */
    fun pointsAtItem(text: String, only: ((ResultItem) -> Boolean)? = null): Boolean {
        val n = normalize(text)
        val listed = selection.activeSet?.items.orEmpty()
        if (only != null && n in THIS_WORDS) {
            val chosen = (selection.selected as? Selection.Item)?.let { selection.set(it.resultId)?.item(it.itemId) }
            return if (chosen != null) only(chosen) else listed.any(only)
        }
        if (n in SELECTION_WORDS || n in OTHER_WORDS || selection.findItem(text.trim()) != null) return true
        ordinal(n)?.let { return n.none(Char::isDigit) || it in listed.indices }
        return n.isNotEmpty() && listed.any { normalize(label(it)).contains(n) }
    }

    private fun item(n: String, raw: String): Resolution {
        val active = selection.activeSet
        if (n in SELECTION_WORDS) return selectedItem(active)
        if (n in OTHER_WORDS) return otherItem(active)
        ordinal(n)?.let { return ordinalItem(it, active) }
        selection.findItem(raw.trim())?.let { (set, item) ->
            return when {
                !set.verified -> Resolution.Invalid("I couldn't confirm those results, so you need to choose.")
                set.resultId != active?.resultId -> stale(item, set, active)
                else -> Resolution.Ok(Resolved.Item(set, item))
            }
        }
        if (active == null) return noList()
        val named = active.items.filter { normalize(label(it)).contains(n) }
        // "Team" is the event of that name and not the one that has the word in it.
        val matches = named.filter { normalize(label(it)) == n }.takeIf { it.size == 1 } ?: named
        return when (matches.size) {
            1 -> Resolution.Ok(Resolved.Item(active, matches.single()))
            0 -> Resolution.NeedsClarification("Which one do you mean?", candidates(active.items))
            else -> Resolution.NeedsClarification("Which one do you mean?", candidates(matches))
        }
    }

    /** As [item], but one of an earlier list, or the one last read, needs no question: reading it again changes nothing. */
    private fun page(n: String, raw: String): Resolution {
        val chosen = (selection.selected as? Selection.Item)?.takeIf { n in SELECTION_WORDS }
        val known = if (chosen == null) selection.findItem(raw.trim()) else selection.set(chosen.resultId)?.let { set -> set.item(chosen.itemId)?.let { set to it } }
        return known?.takeIf { it.first.verified }?.let { (set, item) -> Resolution.Ok(Resolved.Item(set, item)) } ?: item(n, raw)
    }

    private fun selectedItem(active: ResultSet?): Resolution {
        when (val s = selection.selected) {
            is Selection.Item -> {
                val set = selection.set(s.resultId)
                val item = set?.item(s.itemId)
                    ?: return Resolution.NeedsClarification(
                        "That earlier result is gone. Which one do you mean?",
                        candidates(active?.items.orEmpty()),
                        stale = true
                    )
                return if (set.resultId == active?.resultId) Resolution.Ok(Resolved.Item(set, item)) else stale(
                    item,
                    set,
                    active
                )
            }

            is Selection.Pane -> {
                val content = view()?.pane(s.pane)?.content
                val match = active?.items?.singleOrNull { it.placeAs != null && it.placeAs == content }
                if (match != null) return Resolution.Ok(Resolved.Item(active, match))
            }

            null -> if (active != null && active.items.size == 1) return Resolution.Ok(
                Resolved.Item(
                    active,
                    active.items.single()
                )
            )
        }
        if (active == null) return noList()
        return Resolution.NeedsClarification("Which one do you mean?", candidates(active.items))
    }

    private fun otherItem(active: ResultSet?): Resolution {
        if (active == null) return noList()
        val s = selection.selected as? Selection.Item
        if (active.items.size != 2) {
            return Resolution.NeedsClarification(
                "There are ${active.items.size} results. Which one do you mean?",
                candidates(active.items)
            )
        }
        if (s == null || s.resultId != active.resultId) {
            return Resolution.NeedsClarification("Which of the two do you mean?", candidates(active.items))
        }
        val other = active.items.first { it.id != s.itemId }
        return Resolution.Ok(Resolved.Item(active, other))
    }

    private fun ordinalItem(index: Int, active: ResultSet?): Resolution {
        if (active == null) return noList()
        val i = if (index == LAST) active.items.lastIndex else index
        val item = active.items.getOrNull(i)
            ?: return Resolution.NeedsClarification(
                "There are only ${active.items.size} results. Which one do you mean?",
                candidates(active.items)
            )
        return Resolution.Ok(Resolved.Item(active, item))
    }

    private fun stale(item: ResultItem, set: ResultSet, active: ResultSet?): Resolution =
        Resolution.NeedsClarification(
            "Do you mean ${label(item)} from the earlier results, or one of the newer ones?",
            listOf(Candidate(item.id, label(item))) + candidates(active?.items.orEmpty().filter { it.id != item.id }),
            stale = true, outsideWords = true,
        ).also { check(set.resultId != active?.resultId) }

    private fun noList(): Resolution {
        val unverified = selection.recentSets.lastOrNull { !it.verified }
        return if (unverified != null) {
            Resolution.Invalid("I couldn't confirm the last results, so I won't pick one by voice.")
        } else {
            Resolution.NeedsClarification("There's no list to choose from yet. What do you mean?", emptyList())
        }
    }

    // ------------------------------------------------------------------ panes

    /** [anywhere]: also an app that is open but not on screen, by its name. */
    private fun pane(n: String, raw: String, anchor: PaneId?, anywhere: Boolean = false): Resolution {
        val v = view() ?: return Resolution.Invalid("There are no windows here.")
        v.panes.firstOrNull { it.id.value == raw.trim() }?.let { return Resolution.Ok(Resolved.Pane(it.id)) }
        if (PaneId.PATTERN.matches(raw.trim()) && PANE_ID_SHAPE.matches(raw.trim())) {
            return Resolution.NeedsClarification(
                "That window isn't on screen anymore. Which one do you mean?",
                paneCandidates(v.shownPanes),
                stale = true
            )
        }
        if (n in FOCUS_WORDS) return focusedPane(v)
        if (n in SELECTION_WORDS) return selectedPane(v)
        if (n in OPPOSITE_WORDS) return opposite(v, anchor)
        POSITIONS[n]?.let { return byPosition(v, it) }
        ordinal(n)?.let { i ->
            val ordered = v.shownPanes.sortedWith(compareBy({ it.boundsDp.y }, { it.boundsDp.x }))
            val p = (if (i == LAST) ordered.lastOrNull() else ordered.getOrNull(i))
                ?: return Resolution.NeedsClarification("Which window do you mean?", paneCandidates(v.shownPanes))
            return Resolution.Ok(Resolved.Pane(p.id))
        }
        // Prefer an exact match, even a minimized window, over a spoken shorthand like "Notes" for "Notes (Beta)".
        val matches = named(v.shownPanes, n).ifEmpty { named(v.panes, n) }.ifEmpty {
            v.panes.filter { pane ->
                pane.content is PaneContent.App && pane.label.endsWith(')') &&
                        normalize(pane.label.substringBeforeLast(" (", "")) == n && n.isNotBlank()
            }
        }.ifEmpty { if (unseen(v, n) == null) ofKind(n, v.shownPanes) { it.content } else emptyList() }
        if (matches.isEmpty()) unseen(v, n)?.let { (app, where) ->
            return if (anywhere) Resolution.Ok(Resolved.Pane(app.id)) else Resolution.Invalid("${app.label} isn't on screen. $where", outsideWords = true)
        }
        return when (matches.size) {
            1 -> Resolution.Ok(Resolved.Pane(matches.single().id))
            0 -> if (anywhere) Resolution.NeedsClarification("\"$n\" isn't open. Which one do you mean?", v.everythingOpen().map { Candidate(it.descriptor, it.label) })
            else Resolution.NeedsClarification("No window shows \"$n\". Which window do you mean?", paneCandidates(v.shownPanes))
            else -> Resolution.NeedsClarification("More than one window matches. Which one?", paneCandidates(matches))
        }
    }

    /** The one open app called [n] that is not on screen, and where it is. */
    private fun unseen(v: ScreenView, n: String): Pair<OpenApp, String>? {
        val away = v.putAway.map { it to "It's put away." }
        val others = v.sets.filterNot { it.current }.flatMap { set -> set.apps.map { it to "It's in set ${set.number}." } }
        val all = (away + others).filter { (app, _) -> v.shownPanes.none { it.id == app.id } }.distinctBy { it.first.id }
        fun by(matches: (OpenApp) -> Boolean) = all.filter { matches(it.first) }.takeIf { it.isNotEmpty() }
        return (by { it.descriptor == n || it.descriptor.substringAfter(':') == n } ?: by { normalize(it.label) == n }
            ?: by { normalize(it.label).contains(n) } ?: ofKind(n, all) { it.first.content }.takeIf { it.isNotEmpty() })?.singleOrNull()
    }

    /** What stands on screen, else the app of that name, which then comes there too. */
    private fun neighbor(n: String, raw: String, anchor: PaneId?): Resolution {
        val here = pane(n, raw, anchor)
        if (here is Resolution.Ok || here is Resolution.NeedsClarification && here.stale) return here
        val there = content(n, raw)
        val shown = ((there as? Resolution.Ok)?.value as? Resolved.Content)?.existingPane?.takeIf { id -> view()?.shownPanes?.any { it.id == id } == true }
        return if (there is Resolution.Invalid) here else if (shown != null) Resolution.Ok(Resolved.Pane(shown)) else there
    }

    private fun ScreenView.everythingOpen(): List<OpenApp> = (sets.flatMap { it.apps } + putAway).distinctBy { it.id }

    private fun named(panes: List<PaneView>, n: String): List<PaneView> =
        panes.filter { it.descriptor == n || it.descriptor == "app:$n" || it.descriptor == "tile:$n" }
            .ifEmpty { panes.filter { normalize(it.label) == n || it.descriptor.substringAfter(':') == n } }

    private fun focusedPane(v: ScreenView): Resolution {
        v.focused?.let { return Resolution.Ok(Resolved.Pane(it)) }
        v.shownPanes.singleOrNull()?.let { return Resolution.Ok(Resolved.Pane(it.id)) }
        return Resolution.NeedsClarification(
            "No window has focus. Which window do you mean?",
            paneCandidates(v.shownPanes)
        )
    }

    private fun selectedPane(v: ScreenView): Resolution {
        when (val s = selection.selected) {
            is Selection.Pane -> {
                val p = v.pane(s.pane) ?: return Resolution.NeedsClarification(
                    "That window isn't on screen anymore. Which one do you mean?",
                    paneCandidates(v.shownPanes),
                    stale = true
                )
                return if (p.minimized) minimized(v) else Resolution.Ok(Resolved.Pane(p.id))
            }

            is Selection.Item -> {
                val item = selection.set(s.resultId)?.item(s.itemId)
                val showing = item?.placeAs?.let { c -> v.panes.filter { it.content == c } }.orEmpty()
                showing.singleOrNull { !it.minimized }?.let { return Resolution.Ok(Resolved.Pane(it.id)) }
                // Only the minimized window has it: never fall through to whichever window has focus.
                if (showing.singleOrNull()?.minimized == true) return minimized(v)
            }

            null -> Unit
        }
        return focusedPane(v)
    }

    private fun minimized(v: ScreenView): Resolution = Resolution.NeedsClarification(
        "That window is put away. Which one do you mean?",
        paneCandidates(v.shownPanes),
        stale = true
    )

    private fun opposite(v: ScreenView, anchor: PaneId?): Resolution {
        val shown = v.shownPanes
        val ref = anchor
            ?: (selection.selected as? Selection.Pane)?.pane?.takeIf { id -> shown.any { it.id == id } }
            ?: v.focused
        if (ref == null) {
            return if (shown.size == 2) Resolution.NeedsClarification(
                "The other side of which window?",
                paneCandidates(shown)
            )
            else Resolution.NeedsClarification("Which window do you mean?", paneCandidates(shown))
        }
        // A minimized anchor has no side, so neither of two shown windows is opposite it.
        val other = v.oppositeOf(ref)
            ?: shown.takeIf { it.size == 2 && it.any { p -> p.id == ref } }?.first { it.id != ref }?.id
        return if (other != null) Resolution.Ok(Resolved.Pane(other))
        else Resolution.NeedsClarification(
            "There's no single window on the other side. Which one do you mean?",
            paneCandidates(shown.filter { it.id != ref })
        )
    }

    private fun byPosition(v: ScreenView, edge: Edge): Resolution {
        val visible = v.panes.filter { it.visible }
        if (visible.isEmpty()) return Resolution.Invalid("Nothing is open here.")
        val key: (PaneView) -> Double = when (edge) {
            Edge.LEFT -> { p -> p.boundsDp.x }
            Edge.RIGHT -> { p -> -(p.boundsDp.x + p.boundsDp.width) }
            Edge.TOP -> { p -> p.boundsDp.y }
            Edge.BOTTOM -> { p -> -(p.boundsDp.y + p.boundsDp.height) }
        }
        val best = visible.minOf(key)
        val at = visible.filter { Math.abs(key(it) - best) < 0.5 }
        return if (at.size == 1) Resolution.Ok(Resolved.Pane(at.single().id))
        else Resolution.NeedsClarification("More than one window is on that side. Which one?", paneCandidates(at))
    }

    // ------------------------------------------------------------------ content and apps

    /** One name, or several joined by commas or "and". A name that has one of them in it is tried whole first. */
    private fun contents(raw: String): Resolution {
        val whole = content(normalize(raw), raw)
        val parts = raw.split(LIST).map { it.trim() }.filter { it.isNotEmpty() }
        if (whole is Resolution.Ok || parts.size < 2) return if (whole is Resolution.Ok) Resolution.Ok(Resolved.Contents(listOf(whole.value as Resolved.Content))) else whole
        val all = parts.map { part ->
            when (val r = content(normalize(part), part)) {
                is Resolution.Ok -> r.value as Resolved.Content
                else -> return r
            }
        }
        return Resolution.Ok(Resolved.Contents(all.distinctBy { it.content }))
    }

    private fun content(n: String, raw: String): Resolution {
        val v = view()
        if (n.startsWith("tile:")) return tile(n.removePrefix("tile:"), v)
        if (n.startsWith("app:")) return appContent(n.removePrefix("app:"), v)
        if (n in SELECTION_WORDS && selection.selected is Selection.Pane) {
            val p = v?.pane((selection.selected as Selection.Pane).pane)
            if (p != null) return Resolution.Ok(Resolved.Content(p.content, p.id))
        }
        // With nothing found or chosen it is the window that was touched last, or the only one.
        if (n in SELECTION_WORDS && selection.selected == null && selection.activeSet == null) {
            val window = v?.let { it.focused?.let(it::pane) ?: it.shownPanes.singleOrNull() }?.takeIf { it.content != PaneContent.Empty }
            if (window != null) return Resolution.Ok(Resolved.Content(window.content, window.id))
        }
        val looksLikeItem =
            n in SELECTION_WORDS || n in OTHER_WORDS || ordinal(n) != null || selection.findItem(raw.trim()) != null
        if (looksLikeItem) {
            // Asking which one is meant would be for nothing.
            if (selection.activeSet?.items?.all { it.placeAs == null } == true) return NOT_FOR_A_WINDOW
            return when (val r = item(n, raw)) {
                is Resolution.Ok -> {
                    val item = (r.value as Resolved.Item).item
                    val placed = item.placeAs ?: return NOT_FOR_A_WINDOW
                    Resolution.Ok(Resolved.Content(placed, v?.paneWhere { it.content == placed }?.id, item))
                }

                else -> r
            }
        }
        val tileMatch = tiles?.all?.filter { it.id == n || normalize(it.title) == n }.orEmpty()
        val appMatch = findApps(n)
        return when {
            tileMatch.size == 1 && appMatch.isEmpty() -> tile(tileMatch.single().id, v)
            appMatch.size == 1 && tileMatch.isEmpty() -> appContent(appMatch.single().packageName, v)
            tileMatch.isEmpty() && appMatch.isEmpty() -> Resolution.Invalid("There is no installed app called \"$n\".")
            else -> Resolution.NeedsClarification(
                "Which do you mean?",
                tileMatch.map {
                    Candidate(
                        "tile:${it.id}",
                        it.title
                    )
                } + appMatch.map { Candidate("app:${it.packageName}", it.label) },
            )
        }
    }

    private fun tile(id: String, v: ScreenView?): Resolution {
        val def = tiles?.get(id) ?: return Resolution.Invalid("There's no tile called \"$id\".")
        val existing = v?.paneWhere { (it.content as? PaneContent.Tile)?.tileId == def.id }
        return Resolution.Ok(Resolved.Content(existing?.content ?: PaneContent.Tile(def.id), existing?.id))
    }

    private fun appContent(pkg: String, v: ScreenView?): Resolution {
        val app = installed(pkg) ?: return Resolution.Invalid("$pkg is not installed on this phone.")
        val existing = v?.panes?.firstOrNull { (it.content as? PaneContent.App)?.packageName == app.packageName }
        val content = existing?.content ?: PaneContent.App(app.packageName, bestMode(app), app.label)
        return Resolution.Ok(Resolved.Content(content, existing?.id))
    }

    private fun app(n: String, raw: String, anchor: PaneId?): Resolution {
        val v = view()
        val key = n.removePrefix("app:")
        installed(key)?.let { return Resolution.Ok(Resolved.App(it.packageName, it.label)) }
        if (n.startsWith("app:")) return Resolution.Invalid("$key is not installed on this phone.")
        // "the first one" / "that one" over a list of apps.
        val itemRef = n in SELECTION_WORDS || n in OTHER_WORDS || ordinal(n) != null
        if (itemRef && (selection.selected is Selection.Item || n !in SELECTION_WORDS)) {
            val r = item(n, raw)
            val placed = ((r as? Resolution.Ok)?.value as? Resolved.Item)?.item?.placeAs as? PaneContent.App
            if (placed != null) return appFromContent(placed)
            if (n !in SELECTION_WORDS) return if (r is Resolution.Ok) Resolution.Invalid("That isn't an app.") else r
        }
        if (n in SELECTION_WORDS || n in FOCUS_WORDS || n in OPPOSITE_WORDS || POSITIONS.containsKey(n)) {
            val fromItem = (selection.selected as? Selection.Item)?.let { s ->
                selection.set(s.resultId)?.item(s.itemId)?.placeAs as? PaneContent.App
            }
            if (fromItem != null && n in SELECTION_WORDS) return appFromContent(fromItem)
            return when (val r = pane(n, raw, anchor)) {
                is Resolution.Ok -> {
                    val c = v?.pane((r.value as Resolved.Pane).pane)?.content as? PaneContent.App
                        ?: return Resolution.Invalid("That window doesn't show an app.")
                    appFromContent(c)
                }

                else -> r
            }
        }
        val matches = findApps(key)
        return when (matches.size) {
            1 -> Resolution.Ok(Resolved.App(matches.single().packageName, matches.single().label))
            0 -> Resolution.Invalid("No installed app is called \"$key\".")
            else -> Resolution.NeedsClarification(
                "Which app do you mean?",
                matches.map { Candidate("app:${it.packageName}", it.label) })
        }
    }

    private fun appFromContent(c: PaneContent.App): Resolution =
        Resolution.Ok(Resolved.App(c.packageName, installed(c.packageName)?.label ?: c.label ?: c.packageName))

    // ------------------------------------------------------------------ helpers

    private fun view(): ScreenView? = dashboard?.view()

    private fun installed(pkg: String): InstalledApp? =
        apps?.installed()?.firstOrNull { it.packageName.equals(pkg, ignoreCase = true) }

    private fun findApps(text: String): List<InstalledApp> {
        val all = apps?.installed().orEmpty()
        val exact = all.filter { normalize(it.label) == text || it.packageName.lowercase() == text }
        return exact.ifEmpty { all.filter { normalize(it.label).contains(text) } }.ifEmpty { all.filter { it.packageHas(text) } }.ifEmpty {
            // Nobody's app has to be called "Music" for "open Music" to mean something. Of several it is the one they look at, or use.
            val kind = AppKind.called(text) ?: return emptyList()
            val those = all.filter { it.kind == kind }
            val shown = view()?.panes?.filter { it.visible }.orEmpty().mapNotNull { (it.content as? PaneContent.App)?.packageName }
            those.singleOrNull { it.packageName in shown }?.let(::listOf) ?: those.filter { it.packageName == apps?.usual(kind) }.ifEmpty { those }
        }
    }

    /** "YouTube Music" is called "YT Music" under its icon, and by its full name in its package. One word alone would fit too many. */
    private fun InstalledApp.packageHas(text: String): Boolean {
        val words = text.split(' ').filter { it.isNotEmpty() }
        return words.size > 1 && packageName.lowercase().split('.', '_').containsAll(words)
    }

    /** Those of [among] whose app is of the kind that [text] names. */
    private fun <T> ofKind(text: String, among: List<T>, content: (T) -> PaneContent): List<T> {
        val kind = AppKind.called(text) ?: return emptyList()
        val those = apps?.installed().orEmpty().filter { it.kind == kind }.map { it.packageName }
        return among.filter { (content(it) as? PaneContent.App)?.packageName in those }
    }

    private fun candidates(items: List<ResultItem>) = items.map { Candidate(it.id, label(it)) }

    private fun paneCandidates(panes: List<PaneView>) = panes.map { Candidate(it.id.value, it.label) }

    private enum class Edge { LEFT, RIGHT, TOP, BOTTOM }

    companion object {
        private const val LAST = -1
        private val NOT_FOR_A_WINDOW = Resolution.Invalid("That can't be shown in a window.")
        private val PANE_ID_SHAPE = Regex("p[0-9]+|[a-z]")

        fun bestMode(app: InstalledApp): HostingMode =
            listOf(HostingMode.EMBEDDED, HostingMode.SYSTEM_SPLIT, HostingMode.MIRROR, HostingMode.SHORTCUT)
                .firstOrNull { it in app.hostingModes } ?: HostingMode.SHORTCUT

        /** The human label of an item: its name, title or label field. */
        fun label(item: ResultItem): String =
            listOf("name", "title", "label").firstNotNullOfOrNull { (item.fields[it] as? JsonPrimitive)?.content }
                ?: item.id

        private val SELECTION_WORDS =
            setOf("that", "that one", "it", "this", "this one", "selected", "selection", "same")
        private val THIS_WORDS = setOf("this", "this one")
        private val OTHER_WORDS = setOf("other", "other one", "another one")
        private val FOCUS_WORDS = setOf("focused", "focus", "current", "active", "focused pane", "current pane")
        private val OPPOSITE_WORDS = setOf("other side", "opposite", "opposite side", "other pane", "other half")
        private val POSITIONS = mapOf(
            "left" to Edge.LEFT, "start" to Edge.LEFT, "left side" to Edge.LEFT,
            "right" to Edge.RIGHT, "end" to Edge.RIGHT, "right side" to Edge.RIGHT,
            "top" to Edge.TOP, "upper" to Edge.TOP, "bottom" to Edge.BOTTOM, "lower" to Edge.BOTTOM,
        )
        private val THIS_SET = setOf("this", "current", "this one", "it")
        private val OTHER_SET = setOf("other", "other one")
        private val LIST = Regex("\\s*,\\s*(?:and\\s+)?|\\s+and\\s+", RegexOption.IGNORE_CASE)

        /** "Maps and Spotify", for a choice between sets. */
        fun SetView.said(): String = said(apps.map { it.label })

        /** "Maps, Spotify and Notes". */
        fun said(names: List<String>): String =
            if (names.size < 2) names.firstOrNull() ?: "nothing" else names.dropLast(1).joinToString(", ") + " and " + names.last()

        private val ORDINALS =
            listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")
        private val ORDINAL_DIGITS = Regex("(?:#|number |no )?([0-9]{1,2})(?:st|nd|rd|th)?")

        private val ACCENTS = Regex("\\p{Mn}+")

        /** What was said and the name it is compared with, both this way: "The Weather Channel" and "Música (Beta)" too. */
        fun normalize(text: String): String {
            var s = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(ACCENTS, "")
                .replace(Regex("[^\\p{L}\\p{N}:._# -]"), " ").replace(Regex("\\s+"), " ").trim()
            for (prefix in listOf("the ", "my ", "on the ", "to the ")) if (s.startsWith(prefix)) s =
                s.removePrefix(prefix)
            for (suffix in listOf(" pane", " result", " item", " option", " place", " app")) {
                if (s.endsWith(suffix) && s.length > suffix.length) s = s.removeSuffix(suffix)
            }
            if (s.endsWith(" one") && s != "that one" && s != "this one" && s != "other one" && s != "another one") s =
                s.removeSuffix(" one")
            return Normalizer.normalize(s.trim(), Normalizer.Form.NFC)
        }

        /** "This place", which can also be the one where somebody is. "That one" can't. */
        fun saysThis(text: String): Boolean = normalize(text) in THIS_WORDS

        /** The one of [all] that "the second one" or "the last one" means; null when [text] says nothing like that. */
        fun <T : Any> nth(text: String, all: List<T>): T? = ordinal(normalize(text))?.let { if (it == LAST) all.lastOrNull() else all.getOrNull(it) }

        /** The words for the one at [index], which [ordinal] understands. */
        fun wordsFor(index: Int): String = ORDINALS.getOrNull(index)?.let { "the $it one" } ?: "number ${index + 1}"

        /** Zero-based index, [LAST], or null when [n] is not an ordinal. */
        fun ordinal(n: String): Int? {
            if (n == "last") return LAST
            ORDINALS.indexOf(n).takeIf { it >= 0 }?.let { return it }
            ORDINAL_DIGITS.matchEntire(n)?.let { m -> return m.groupValues[1].toInt().takeIf { it > 0 }?.minus(1) }
            return null
        }
    }
}
