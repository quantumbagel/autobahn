// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.core.Clock

/** What a walk through an app sees and does. Whoever implements it judges every press as it judges a single one, and asks. */
internal interface AppHands {
    /** The app as it is now; null when the run is over ([over] says why). */
    suspend fun look(): AppScreen?

    /** Waits until something in the app changed since the last [look], for at most [withinMs]. */
    suspend fun changed(withinMs: Long): Boolean

    /** Does [kind] on [node] (null for Back) of [screen]. [anyway]: also where the app offers nothing of the kind. */
    suspend fun use(kind: UiActionKind, node: UiNode?, text: String?, screen: AppScreen, said: String, anyway: Boolean = false): Used

    /** Waits [ms], as the model asked for: a game that loads says nothing about it. */
    suspend fun pause(ms: Long)

    /** Presses [place], for which the model has to have been shown a picture. Null where it wasn't. */
    suspend fun touch(place: AppStep.Place, screen: AppScreen): Used?

    /** This app took a [UiActionKind.SEARCH] and showed nothing for it, while its own search found something. */
    fun searchLedNowhere()

    /** What the app's own player says; null where it can't be seen. */
    fun playing(): PlaybackState?

    /** Whether the message that was sent last is to be read on the page; null when none was. */
    val sent: Boolean?

    /** How long the person was asked something meanwhile. */
    val waitedMs: Long

    /** The end of the run, once there is one. */
    fun over(): ToolResult

    enum class Used { DONE, STALE, REFUSED, OVER, CIRCLE }
}

/** How far a walk came. [candidates]: ids of what a step could have meant. [ended]: the run was over before the steps were. */
internal class Walked(
    val done: List<Took>, val stop: Stop?, val candidates: List<String>, val screen: AppScreen?, val ended: ToolResult?, val goal: Boolean?, val playing: String?,
    /** Several had the name of what was to be played, and this one was taken. */
    val picked: String? = null,
    /** What was looked up, if the last step did that. */
    val searched: String? = null,
    /** Nothing in the app changed after the last press, so nobody can say that it did anything. */
    val unseen: Boolean = false,
) {
    class Took(val said: String, val ms: Long)

    enum class Stop(val words: String) {
        NOT_THERE("nothing here has that name"),
        SEVERAL("several here have that name: use the id of one, such as \"tap #0.1\""),
        NO_FIELD("there is no field to type in"),
        NOT_TYPED("the text didn't arrive in the field"),
        REFUSED("the app didn't take it"),
        NOTICE("the app says something instead: if that answers the request, tell the person what it says"),
        CIRCLE("this was done from this screen before and led back here: try another way"),
        NOT_PLAYING("everything was opened, but nothing plays yet"),
        PLAYS_OTHER("something else plays than what was asked for"),
        TOO_LONG("the time for one call was up: go on with the rest"),
        NO_STEP("that is no step. Steps begin with tap, type, enter, back, scroll to, wait for or play, and a place in a picture needs what is there: \"tap 50% 89% Claim\""),
        NO_PICTURE("a place needs a picture, and there was none: go by the names"),
        NEXT_PICTURE("the app looks different after a press: go on from this picture"),
    }
}

/**
 * Goes through a list of steps at the speed of the app. Before each one it waits until a control that fits its name is there, and uses it at
 * once. It doesn't wait for the screen to be quiet, unless what it found was there before the last step: then that may be the old
 * screen. It stops at the first step it can't place, so that whoever wrote the list can write the rest from what is really there.
 */
internal class StepWalk(private val hands: AppHands, private val clock: Clock) {
    private val done = ArrayList<Walked.Took>()
    private var candidates = emptyList<String>()
    private var picked: String? = null

    /** What was tapped last for being called like what is to be played. */
    private var result: UiNode? = null

    /** The screen the last press was made on, unless something else was done since. */
    private var pressedOn: AppScreen? = null
    private var last: AppScreen? = null

    /** The screen a step was taken from, when, and whether that was typing. */
    private var before: AppScreen? = null
    private var usedAt = 0L
    private var typed = false

    /** The field to press Enter in, if what was typed there brings nothing by itself. */
    private var enters: UiNode? = null

    /** The control that was to be used last was another one by then. */
    private var stale = false

    /** The last press, while it may still be that the app took no notice of it. */
    private var unheard: UiNode? = null

    /** What was tapped last. A button that shows one of several opens a list of them, and there it has to be tapped once more. */
    private var tapped: AppName? = null

    /** What opened the app's search. It often stays on the page, and isn't the button that sends off what was typed. */
    private var opener: String? = null

    /** The app's search was opened, and its field may take a moment to come. */
    private var searching = false
    private val startedAt = clock.nowMillis()
    private val played = hands.playing()

    private class Halt(val why: Walked.Stop?) : Exception(null, null, false, false)

    suspend fun go(steps: List<AppStep>, goal: AppGoal?): Walked {
        var vain = false
        val why = try {
            while (done.size < steps.size) {
                val step = steps[done.size]
                val began = clock.nowMillis()
                if (began - startedAt - hands.waitedMs > MOST_MS) halt(Walked.Stop.TOO_LONG)
                val search = searchIn(steps.drop(done.size))
                if (search != null && !vain) {
                    val shows = searchedFor(search.first, step.said)
                    if (shows != true) vain = shows == false
                    else {
                        steps.subList(done.size, done.size + search.second).map { Walked.Took(it.said, clock.nowMillis() - began) }.let { done += it }
                        continue
                    }
                }
                take(step)
                done += Walked.Took(step.said, clock.nowMillis() - began)
            }
            if (vain) hands.searchLedNowhere()
            null
        } catch (h: Halt) {
            if (h.why == null) return Walked(done, null, emptyList(), last, hands.over(), null, null)
            h.why
        }
        val aim = goal ?: AppGoal.Plays(null).takeIf { steps.last() is AppStep.Play }
        val met = if (why == null) aim?.let { met(it) } else null
        // What plays never stands still, and the player has said what it is.
        val screen = if (why != null) last else if (met == true && aim is AppGoal.Plays) hands.look() else rest()
        return Walked(
            done, why, candidates, screen, if (screen == null) hands.over() else null, met, hands.playing()?.takeIf(::isNew)?.title, picked,
            searched = lastText.takeIf { why == null && typed },
            unseen = why == null && met != true && pressedOn != null && screen == pressedOn,
        )
    }

    private fun halt(why: Walked.Stop?): Nothing = throw Halt(why)

    private suspend fun look(): AppScreen = (hands.look() ?: halt(null)).also { last = it }

    private suspend fun take(step: AppStep) {
        when (step) {
            is AppStep.Tap -> tap(step.name, step.said)
            is AppStep.Nth -> nth(step)
            is AppStep.Type -> type(step.text, step.into ?: aimed, step.said).also { aimed = null }
            is AppStep.Enter -> {
                val screen = look()
                val field = fields(screen).let { all -> all.firstOrNull { it.label?.trim() == lastText } ?: all.singleOrNull() } ?: halt(Walked.Stop.NO_FIELD)
                use(UiActionKind.SUBMIT, field, null, screen, step.said, anyway = true)
            }

            is AppStep.Back -> use(UiActionKind.BACK, null, null, look(), step.said)
            is AppStep.Scroll -> if (step.to != null) find(step.to) else {
                val screen = look()
                val kind = if (step.down) UiActionKind.SCROLL_FORWARD else UiActionKind.SCROLL_BACKWARD
                use(kind, scroller(screen, kind) ?: halt(Walked.Stop.REFUSED), null, screen, step.said)
            }

            is AppStep.Wait -> find(step.name, scrolls = false)
            is AppStep.Hold -> on(step.name) { node, screen -> use(UiActionKind.HOLD, node, null, screen, step.said, anyway = true) }
            is AppStep.Set -> {
                var slider: UiNode? = null
                if (!within(GIVE_UP_MS) { slider(look(), step.name).also { slider = it } != null }) halt(Walked.Stop.NOT_THERE)
                if (!use(UiActionKind.SET, slider, "${step.percent}", last!!, step.said, anyway = true)) halt(Walked.Stop.REFUSED)
            }
            is AppStep.Drag -> {
                fun shows(screen: AppScreen, name: AppName) = screen.nodes.any { !it.behind && name.fits(it) in 0..1 }
                var meant = step.readings.first()
                if (step.readings.size > 1) within(GIVE_UP_MS) { look().let { s -> step.readings.firstOrNull { shows(s, it.first) && shows(s, it.second) } }?.also { meant = it } != null }
                drag(meant.first, meant.second, step.said)
            }
            is AppStep.None -> {
                look()
                halt(Walked.Stop.NO_STEP)
            }
            is AppStep.Pause -> hands.pause(step.ms)
            is AppStep.Place -> {
                // Where things are is only known from the picture, and that is out of date with the first press.
                if (touched) halt(Walked.Stop.NEXT_PICTURE)
                when (hands.touch(step, look())) {
                    null -> halt(Walked.Stop.NO_PICTURE)
                    AppHands.Used.OVER -> halt(null)
                    AppHands.Used.DONE -> Unit
                    else -> halt(Walked.Stop.REFUSED)
                }
                touched = true
                before = null
                usedAt = clock.nowMillis()
            }
            is AppStep.Play -> play(step)
        }
    }

    // ------------------------------------------------------------------ single steps

    private suspend fun tap(name: AppName, said: String, first: Boolean = false, near: Boolean = false) {
        // Typing presses a field by itself where that is needed, so there is nothing to do yet. Only what a field is for counts here: what
        // stands in it is what was typed, and that is often the name of the next thing to tap.
        aimed = null
        if (fields(look()).any { name.isField(it) || name.id == it.id }) {
            // A page in a browser can have a search of its own, which isn't meant then.
            aimed = name
            return
        }
        if (name.isFieldName && !name.isAddressBar) look().let { now -> opener(now)?.let { if (use(UiActionKind.CLICK, it, null, now, said)) return } }
        if (name.isAddressBar && opensAddressBar(said) && within(GIVE_UP_MS) { fields(look()).any(name::isField) }) return
        // Once more when the control changed between being found and being pressed.
        repeat(3) {
            // Whatever is called "Play all" plays it all, also when it stands there twice.
            val (node, screen) = find(listOf(name), first = first || STARTS.any { it.equals(name.said.trim(), ignoreCase = true) }, near = near)
            if (use(UiActionKind.CLICK, node, null, screen, said, anyway = UiActionKind.CLICK !in node.actions)) {
                tapped = name
                result = node
                return
            }
        }
        halt(Walked.Stop.REFUSED)
    }

    /** Both have to be there at once: a list doesn't scroll under a finger that nobody moves. */
    private suspend fun drag(name: AppName, onto: AppName, said: String) = on(name) { node, _ ->
        val (to, screen) = find(onto, scrolls = false)
        screen.nodes.any { it.id == node.id && it.label == node.label } && use(UiActionKind.DRAG, node, to.id, screen, said, anyway = true)
    }

    /** Does [act] on the control called [name], once more when it changed between being found and that. */
    private suspend fun on(name: AppName, act: suspend (UiNode, AppScreen) -> Boolean) {
        repeat(3) {
            val (node, screen) = find(name)
            if (act(node, screen)) return
        }
        halt(Walked.Stop.REFUSED)
    }

    /** The slider called [name]. Many have no name of their own, and it stands before them. */
    private fun slider(screen: AppScreen, name: AppName): UiNode? {
        val nodes = screen.nodes.filter { !it.behind }
        val all = nodes.filter { it.role == InAppActions.SLIDER }
        all.filter { name.fits(it) != null }.minByOrNull { name.fits(it)!! }?.let { return it }
        val text = nodes.indexOfFirst { name.fits(it) in 0..1 }.takeIf { it >= 0 } ?: return null
        // Another text between them would be another one's name.
        return nodes.drop(text + 1).takeWhile { it.role == InAppActions.SLIDER || it.label == null }.firstOrNull { it.role == InAppActions.SLIDER }
    }

    /** A page can push a browser's address bar out of sight, and nothing on it brings it back. False where it can't be opened. */
    private suspend fun opensAddressBar(said: String): Boolean {
        val screen = look()
        return screen.nodes.any { it.web } && use(UiActionKind.ADDRESS_BAR, null, null, screen, said)
    }

    /** The field that a step named, for the text of the next one. */
    private var aimed: AppName? = null
    private var lastText: String? = null

    /** A place in the picture was pressed. */
    private var touched = false

    private suspend fun type(text: String, into: AppName?, said: String) {
        val began = clock.nowMillis()
        val address = into?.isAddressBar ?: (SpokenAddress.of(text) != null)
        var opened = false
        while (true) {
            val screen = look()
            val all = fields(screen)
            val one = if (into != null) all.firstOrNull(into::isField) ?: (AppChoice.of(screen, into) { it in all } as? AppChoice.One)?.node
            else all.firstOrNull { it.role in InAppActions.LOOKS_UP } ?: all.singleOrNull()
            if (one != null) return put(one, screen, text, said)
            if (address && !opened) {
                opened = true
                if (opensAddressBar(said)) continue
            }
            val search = opener(screen)
            if (pressedAgain(screen, moved = false, said)) continue
            if (!searching && into == null && all.isEmpty() && search != null && clock.nowMillis() - maxOf(began, usedAt) >= UNMOVED_MS) {
                use(UiActionKind.CLICK, search, null, screen, said)
            } else if (!hands.changed(TICK_MS) && clock.nowMillis() - maxOf(began, usedAt) > GIVE_UP_MS) {
                candidates = all.map { it.id }
                halt(if (all.size > 1) Walked.Stop.SEVERAL else Walked.Stop.NO_FIELD)
            }
        }
    }

    private suspend fun put(node: UiNode, screen: AppScreen, text: String, said: String) {
        val forSearch = searching
        if (!use(UiActionKind.TYPE, node, text, screen, said)) halt(Walked.Stop.REFUSED)
        lastText = text.trim()
        val began = clock.nowMillis()
        while (true) {
            val now = look()
            if (fields(now).any { it.label?.trim() == lastText }) {
                typed = true
                // Many fields bring results while something is typed, and Enter would lead away from them. So in one that only the way to it
                // shows to be a search, Enter is for when nothing comes. In any other field Enter could send what was typed.
                if (node.role in InAppActions.LOOKS_UP && !(forSearch && node.byKey)) goes(now, text, node, opener)?.let { (go, by) -> use(by, go, null, now, said) }
                else if (forSearch) enters = node
                else {
                    // Writing something takes nothing on the page away: what stood there can be used at once.
                    before = null
                    typed = false
                }
                return
            }
            if (!hands.changed(TICK_MS) && clock.nowMillis() - began > ARRIVES_MS) halt(Walked.Stop.NOT_TYPED)
        }
    }

    private suspend fun play(step: AppStep.Play) {
        val title = AppName(step.title)
        val season = step.season?.let { AppName("Season $it") }
        val episode = step.episode?.let { AppName("Episode $it") }
        val whole = season == null && episode == null
        // From where the app is: its page of this title may be open already.
        val open = look()
        val here = (open.title?.let { title.fits(UiNode("", "", it, emptySet())) } ?: open.nodes.filter { !it.behind && pressed(it) }.minOfOrNull { title.fits(it) ?: MISSES }) in 0..1
        // "Skylark, S1:E8" under "Continue watching" is no page with a season 1 on it.
        val there = here && if (season != null) open.nodes.any { !it.behind && pressed(it) && season.fits(it) in 0..1 } else start(open) != null
        val waits = whole && played?.status != PlaybackStatus.PLAYING && NameWords.of(played?.title).containsAll(NameWords.of(step.title)) && start(open) != null
        if (!there && !waits) {
            val shows = searchedFor(step.title, step.said)
            if (shows != true) {
                openSearch(look(), step.said)
                type(step.title, null, step.said)
            }
            // A search that finds several of that name puts what is meant most often first.
            tap(title, step.said, first = true, near = whole)
            if (shows == false) hands.searchLedNowhere()
        }
        if (season != null) {
            // A series with one season often doesn't name it.
            val only = step.season == 1 && episode != null
            if (only) find(listOf(season, episode!!))
            if (!only || AppChoice.of(look(), season, ::pressed) is AppChoice.One) tap(season, step.said)
        }
        if (episode != null) tap(episode, step.said)
        // One tap may play it, or open a page of its own on which "Play" is: whatever comes first.
        val began = clock.nowMillis()
        var pressedPlay = false
        val tried = hashSetOf(result?.label)
        while (hands.playing()?.let { isNew(it) && !goesOn(it, step.title) } != true) {
            val now = look()
            val start = start(now)?.takeIf { s -> !pressedPlay && (before?.nodes?.none { it.id == s.id && it.label == s.label } != false || clock.nowMillis() - began > PLAYS_BY_ITSELF_MS) }
            if (start != null) {
                pressedPlay = true
                use(UiActionKind.CLICK, start, null, now, step.said)
            } else if (whole && !waits) {
                // What was pressed can have been a suggestion that only leads to the results, or a result that takes a press and does nothing.
                // A page that stays without a player, and has more of that name, is no answer.
                val gone = result?.let { r -> now.nodes.none { it.id == r.id && it.label == r.label } } != false
                val patience = if (gone && !now.loading) LOOKS_MS else UNANSWERED_MS
                val next = if (clock.nowMillis() - usedAt < patience || tried.size > MOST_RESULTS || plays(now) && before?.let(::plays) != true) null
                else AppChoice.all(now, title, ::pressed).firstOrNull { it.label !in tried && !isAd(it, now) && !isShort(it, now, title) && !opensSearch(it) && it.role != InAppActions.SEARCH }
                    ?: nearest(now, title, tried)
                if (next != null) {
                    tried += next.label
                    result = next
                    picked = next.label
                    use(UiActionKind.CLICK, next, null, now, step.said)
                }
            }
            if (!hands.changed(TICK_MS) && clock.nowMillis() - usedAt > STARTS_MS) halt(Walked.Stop.NOT_PLAYING)
        }
        // The app says which one it is, and may have started another: the row of episodes can run on into the next season.
        val wanted = listOfNotNull(step.title, step.season?.let { "Season $it" }, step.episode?.let { "Episode $it" }).joinToString(" ")
        if (isWhat(wanted) == false) halt(Walked.Stop.PLAYS_OTHER)
    }

    /** What played before only goes on, and isn't called [title]. A small player over the results has a "Play" too. */
    private fun goesOn(now: PlaybackState, title: String): Boolean = now.title != null && now.title == played?.title && !NameWords.of(now.title).containsAll(NameWords.of(title))

    /** The words that the first of [steps] look up in the app's search, and how many of them do nothing but that. */
    private fun searchIn(steps: List<AppStep>): Pair<String, Int>? {
        val opens = (steps[0] as? AppStep.Tap)?.name?.let { it.isFieldName && !it.isAddressBar } == true
        val type = steps.getOrNull(if (opens) 1 else 0) as? AppStep.Type ?: return null
        if (type.into?.let { !it.isFieldName || it.isAddressBar } ?: (!opens || SpokenAddress.of(type.text) != null)) return null
        val n = if (opens) 2 else 1
        return type.text to if (steps.getOrNull(n) is AppStep.Enter) n + 1 else n
    }

    /**
     * Has the app itself search for [text]. True once it shows the words, over its results or in one of them: how long those take doesn't matter then.
     * False when it showed nothing for them, and null when it takes no such search.
     */
    private suspend fun searchedFor(text: String, said: String): Boolean? {
        val open = look()
        if (!use(UiActionKind.SEARCH, null, text, open, said)) return null
        val words = NameWords.of(text)
        val old = open.nodes.map { it.id to it.label }.toSet()
        lastText = text.trim()
        return within(ANSWERS_MS) { look().nodes.any { !it.behind && (it.id to it.label) !in old && NameWords.of(it.label).containsAll(words) } }
    }

    /**
     * Counts through the page's list, from where it is, and presses the entry it comes to. A page of results often shows one or two at a time. A web page is
     * no such list: what stands on it can be anything, so the model gets it to say which one it is.
     */
    private suspend fun nth(step: AppStep.Nth) {
        val seen = LinkedHashSet<String>()
        var quietSince = clock.nowMillis()
        var pages = 0
        var missed = 0
        var arrivedAt = quietSince
        while (true) {
            val screen = look()
            // Some pages never stand still.
            if (!screen.loading && clock.nowMillis() - quietSince >= SETTLED_MS || clock.nowMillis() - arrivedAt > RESULTS_MS) {
                if (screen.nodes.any { it.web && !it.behind }) halt(Walked.Stop.NOT_THERE)
                val (list, entries) = entries(screen) ?: (null to emptyList())
                for (e in entries) if (seen.add(e.label!!) && seen.size == step.n) {
                    result = e
                    picked = e.label
                    if (use(UiActionKind.CLICK, e, null, screen, step.said)) return
                    if (!stale || ++missed > MOST_MISSES) halt(Walked.Stop.REFUSED)
                    // Found again, it is counted again.
                    seen -= e.label
                    break
                }
                if (stale) stale = false
                else if (list != null && UiActionKind.SCROLL_FORWARD in list.actions && pages < MOST_PAGES) {
                    pages++
                    if (!use(UiActionKind.SCROLL_FORWARD, list, null, screen, step.said)) {
                        if (!stale || ++missed > MOST_MISSES) halt(Walked.Stop.NOT_THERE)
                        continue
                    }
                    // Not every app says that it changed.
                    if (!hands.changed(FIRST_MS) && look() == screen) halt(Walked.Stop.NOT_THERE)
                    quietSince = clock.nowMillis()
                    arrivedAt = quietSince
                    continue
                }
                if (clock.nowMillis() - arrivedAt > GIVE_UP_MS) halt(Walked.Stop.NOT_THERE)
            }
            if (hands.changed(TICK_MS)) quietSince = clock.nowMillis()
            if (clock.nowMillis() - startedAt - hands.waitedMs > MOST_MS) halt(Walked.Stop.TOO_LONG)
        }
    }

    /** The first result that has all the words of [name] that say something. "The trailer of Low Tide" is called "Low Tide | Official Trailer" there. */
    private fun nearest(screen: AppScreen, name: AppName, but: Set<String?> = emptySet()): UiNode? {
        val wanted = NameWords.of(name.said).filter { it !in LITTLE }.ifEmpty { return null }
        return entries(screen)?.second?.firstOrNull { it.label !in but && !isShort(it, screen, name) && NameWords.of(it.label).containsAll(wanted) }
    }

    /** In a clip of a few seconds that repeats itself, for a phone held upright. Its player tells nobody that it plays. Only for whoever asks for one. */
    private fun isShort(node: UiNode, screen: AppScreen, wanted: AppName): Boolean = !wanted.mentions("short") && !wanted.mentions("shorts") &&
            isIn(node, screen) { it.label?.let(SHORT::containsMatchIn) == true }

    /** An advertisement, or a part of one: they have a "Watch" of their own. */
    private fun isAd(node: UiNode, screen: AppScreen): Boolean = isIn(node, screen) { InAppWords.isAd(it.label) || InAppWords.isAd(it.around) }

    /** Whether [node] or anything around it is [what]. */
    private fun isIn(node: UiNode, screen: AppScreen, what: (UiNode) -> Boolean): Boolean =
        screen.nodes.any { (it.id == node.id || node.id.startsWith(it.id + ".")) && what(it) }

    /** The list that has most entries, and those: what stands first in each, without advertisements and without rows that scroll by themselves. */
    private fun entries(screen: AppScreen): Pair<UiNode, List<UiNode>>? {
        val front = screen.nodes.filter { !it.behind }
        val lists = front.filter { UiActionKind.SCROLL_FORWARD in it.actions || UiActionKind.SCROLL_BACKWARD in it.actions }
            .associateWith { list -> front.filter { it.id.startsWith(list.id + ".") }.groupBy { it.id.removePrefix(list.id + ".").substringBefore('.') }.values }
        fun first(all: List<UiNode>): UiNode? = all.firstOrNull { pressed(it) && UiActionKind.CLICK in it.actions && it.label != null }
            ?.takeUnless { InAppWords.isAd(it.label) || InAppWords.isAd(it.around) || all.any(lists::containsKey) }
        // A list in an entry of another is that entry's. Around one alone there can be pages to swipe through.
        return lists.filterKeys { inner -> lists.none { (outer, all) -> inner.id.startsWith(outer.id + ".") && all.size > 1 } }
            .map { (list, all) -> list to all.mapNotNull(::first) }.maxByOrNull { it.second.size }
    }

    /** Opens the app's search from [open]. A player often lies over everything else and has none, so it is left first. */
    private suspend fun openSearch(open: AppScreen, said: String) {
        var screen = open
        for (back in 0..MOST_BACKS) {
            within(LOOKS_MS) { look().let { s -> screen = s; searches(s) } }
            if (fields(screen).any { it.role in InAppActions.LOOKS_UP }) return
            opener(screen)?.let { use(UiActionKind.CLICK, it, null, screen, said); return }
            val status = hands.playing()?.status
            if (back == MOST_BACKS || !plays(screen) && status != PlaybackStatus.PLAYING && status != PlaybackStatus.PAUSED) break
            use(UiActionKind.BACK, null, null, screen, said)
            hands.changed(FIRST_MS)
        }
        val (node, there) = find(SEARCHES.map(::AppName))
        use(UiActionKind.CLICK, node, null, there, said, anyway = UiActionKind.CLICK !in node.actions)
    }

    private fun searches(screen: AppScreen) = fields(screen).any { it.role in InAppActions.LOOKS_UP } || opener(screen) != null

    /** What opens the app's search: a button that is called so, else the bar itself, which often says what was looked up last. */
    private fun opener(screen: AppScreen): UiNode? = screen.nodes.filter { !it.behind && UiActionKind.CLICK in it.actions && opensSearch(it) }
        .let { all -> all.firstOrNull { n -> SEARCHES.any { AppName(it).fits(n) == 0 } } ?: all.firstOrNull() }

    /** A player is on [screen], also one that shows an advertisement first. */
    private fun plays(screen: AppScreen) = screen.nodes.any { n -> !n.behind && PLAYER.any { AppName(it).fits(n)?.let { f -> f <= 1 } == true } }

    /** The button that starts what a page is about. */
    private fun start(screen: AppScreen): UiNode? =
        screen.nodes.firstOrNull { n -> !n.behind && UiActionKind.CLICK in n.actions && !isSmallPlayers(n, screen) && !isAd(n, screen) && STARTS.any { AppName(it).fits(n)?.let { f -> f <= 1 } == true } }

    /** A small player of what was on before lies over the page. What closes it stands beside its buttons. */
    private fun isSmallPlayers(node: UiNode, screen: AppScreen): Boolean = node.id.substringBeforeLast('.', "").let { row ->
        row.isNotEmpty() && screen.nodes.any { it.id != node.id && it.id.substringBeforeLast('.', "") == row && SMALL.containsMatchIn(it.label ?: it.name.orEmpty()) }
    }

    // ------------------------------------------------------------------ finding

    private suspend fun find(name: AppName, scrolls: Boolean = true) = find(listOf(name), scrolls)

    /** The control that one of [names] means, once it is there. */
    private suspend fun find(names: List<AppName>, scrolls: Boolean = true, first: Boolean = false, near: Boolean = false): Pair<UiNode, AppScreen> {
        val began = clock.nowMillis()
        var quietSince = began
        var moved = before == null
        val lists = Lists()
        val opened = HashSet<String>()
        while (true) {
            val screen = look()
            val now = clock.nowMillis()
            val old = before?.nodes?.filter { !it.behind }?.map { it.id to it.label }?.toSet().orEmpty()
            fun isOld(n: UiNode) = (n.id to n.label) in old
            val quiet = now - quietSince
            var there = false
            for (name in names) {
                // Something to buy that is called like the film is no result, also while it is the only one there.
                fun can(n: UiNode) = pressed(n) && !(first && isAd(n, screen)) && !(near && isShort(n, screen, name))
                val new = if (typed) AppChoice.of(screen, name) { can(it) && !isOld(it) } else AppChoice.None
                when (val choice = if (new != AppChoice.None) new else AppChoice.of(screen, name, ::can)) {
                    is AppChoice.One -> {
                        val trusted = !isOld(choice.node) || when {
                            // Results come from far away, and until then something of the same name can stand on the page before them.
                            typed -> now - usedAt > RESULTS_MS && quiet >= SETTLED_MS
                            moved -> quiet >= SETTLED_MS
                            // The last step changed nothing that can be seen, or it is a page on which that is so.
                            else -> now - usedAt > UNMOVED_MS
                        }
                        if (trusted) return choice.node to screen
                        there = true
                    }

                    is AppChoice.Several -> if (quiet >= SETTLED_MS) {
                        if (first) choice.nodes.first().let {
                            picked = it.label
                            return it to screen
                        }
                        candidates = choice.nodes.map { it.id }
                        halt(Walked.Stop.SEVERAL)
                    }

                    AppChoice.None -> if (screen.notice && quiet >= SETTLED_MS) halt(Walked.Stop.NOTICE)
                }
            }
            if (near && !there && !screen.loading && quiet >= LOOKS_MS) nearest(screen, names.first())?.let {
                picked = it.label
                return it to screen
            }
            if (now - began > MOST_FOR_ONE_MS) halt(Walked.Stop.NOT_THERE)
            val field = enters
            if (field != null && now - usedAt > COMES_WHILE_TYPING_MS && quiet >= SETTLED_MS) {
                enters = null
                // Where it can't be pressed either, what is there is all there is. A "no" to it is a no.
                val entered = hands.use(UiActionKind.SUBMIT, screen.nodes.firstOrNull { it.id == field.id && UiActionKind.TYPE in it.actions } ?: field, null, screen, "enter", true)
                if (entered == AppHands.Used.OVER) halt(null)
                usedAt = clock.nowMillis()
                quietSince = usedAt
                continue
            }
            if (!there && pressedAgain(screen, moved, names.first().said)) {
                quietSince = clock.nowMillis()
                continue
            }
            // What the last step leads to has to come first, or for nothing to come.
            val waits = screen.loading || before != null && !moved && now - usedAt < FIRST_MS
            if (!there && !waits && quiet >= SETTLED_MS) {
                // In the list that opened it stands beside the others of its kind. On a page alone it is the button that was changed by it.
                val again = tapped?.takeIf { t -> screen.nodes.any { !it.behind && t.isSibling(it) } }
                    ?.let { AppChoice.of(screen, it) { n -> UiActionKind.CLICK in n.actions && !isOld(n) } as? AppChoice.One }?.node
                    ?: names.firstNotNullOfOrNull { opensToo(screen, it) }?.takeIf { opened.add("${it.id} ${it.label}") }
                if (again != null) {
                    tapped = null
                    if (use(UiActionKind.CLICK, again, null, screen, names.first().said)) {
                        quietSince = clock.nowMillis()
                        moved = false
                        continue
                    }
                }
            }
            val patience = if (lists.pages == 0) LOOKS_MS else SETTLED_MS
            val list = if (scrolls && !there && !waits && quiet >= patience) names.firstNotNullOfOrNull { lists.beside(screen, it) } ?: lists.next(screen) else null
            if (list != null) {
                val (node, way) = list
                if (use(way, node, null, screen, "scroll")) {
                    before = null
                    typed = false
                    // Until it moves, the list is the same, and would be scrolled past what is wanted.
                    hands.changed(FIRST_MS)
                    quietSince = clock.nowMillis()
                } else if (stale) lists.again(node, way) else lists.done(node, way)
            }
            if (hands.changed(TICK_MS)) {
                moved = true
                quietSince = clock.nowMillis()
            } else if (!there && !screen.loading && clock.nowMillis() - quietSince > GIVE_UP_MS && (!scrolls || !lists.more(screen))) {
                halt(Walked.Stop.NOT_THERE)
            }
        }
    }

    /**
     * A page often shows only the season it is at, on a button that opens the list of them. The only other one of its kind is that button.
     * An episode is no such thing: tapping another one would play it.
     */
    private fun opensToo(screen: AppScreen, name: AppName): UiNode? =
        if (name.kind != "season") null else screen.nodes.filter { !it.behind && UiActionKind.CLICK in it.actions && name.isSibling(it) }.singleOrNull()

    /**
     * What there is to scroll on the way to something: the row its neighbors are in, towards it, else the page to its end and then back to its
     * beginning, for it may have been scrolled already.
     */
    private class Lists {
        private val turned = HashMap<String, Int>()
        private var ended = false
        private var last: Pair<String, AppScreen>? = null
        private val done = HashSet<String>()
        private val missed = HashMap<String, Int>()
        var pages = 0
            private set

        /** "Episode 5" is further along the row that shows episodes 1 to 3. */
        fun beside(screen: AppScreen, name: AppName): Pair<UiNode, UiActionKind>? {
            val near = screen.nodes.filter { !it.behind && name.isSibling(it) }.ifEmpty { return null }
            val way = if (name.numberOf(near.last()) < name.number!!) UiActionKind.SCROLL_FORWARD else if (name.numberOf(near.first()) > name.number) UiActionKind.SCROLL_BACKWARD else return null
            val row = screen.nodes.filter { !it.behind && way in it.actions && near.first().id.startsWith(it.id + ".") }.maxByOrNull { it.id.length } ?: return null
            // One alone on the page itself is no row.
            if (near.size == 1 && row == screen.nodes.first { !it.behind && way in it.actions }) return null
            return taken(screen, row, way)
        }

        fun next(screen: AppScreen): Pair<UiNode, UiActionKind>? {
            // The one that holds the others stands first in the tree.
            if (!ended) screen.nodes.firstOrNull { !it.behind && UiActionKind.SCROLL_FORWARD in it.actions }?.let { page -> taken(screen, page, UiActionKind.SCROLL_FORWARD)?.let { return it } }
            ended = true
            return screen.nodes.firstOrNull { !it.behind && UiActionKind.SCROLL_BACKWARD in it.actions }?.takeIf { pages > 0 }?.let { taken(screen, it, UiActionKind.SCROLL_BACKWARD) }
        }

        fun more(screen: AppScreen): Boolean = screen.nodes.any { !it.behind && (!ended && UiActionKind.SCROLL_FORWARD in it.actions && "${UiActionKind.SCROLL_FORWARD} ${it.id}" !in done || pages in 1 until MOST_PAGES * 2 && UiActionKind.SCROLL_BACKWARD in it.actions && "${UiActionKind.SCROLL_BACKWARD} ${it.id}" !in done) }

        private fun taken(screen: AppScreen, list: UiNode, way: UiActionKind): Pair<UiNode, UiActionKind>? {
            val key = "$way ${list.id}"
            // It says that it scrolls, and shows the same.
            if (last?.first == key && last?.second == screen) done += key
            if (key in done || (turned[key] ?: 0) >= MOST_PAGES) return null.also { done += key }
            turned.merge(key, 1, Int::plus)
            pages++
            last = key to screen
            return list to way
        }

        fun done(node: UiNode, way: UiActionKind) {
            done += "$way ${node.id}"
        }

        /** The list was being filled anew just then, and hasn't moved. */
        fun again(node: UiNode, way: UiActionKind) {
            last = null
            pages--
            if (missed.merge("$way ${node.id}", 1, Int::plus)!! > MOST_MISSES) done(node, way)
        }
    }

    /**
     * An app that has only just started shows its page before it takes a touch. So a press that nothing at all came of is done once more, if it
     * is one that can't count twice. True when it was.
     */
    private suspend fun pressedAgain(screen: AppScreen, moved: Boolean, said: String): Boolean {
        val node = unheard ?: return false
        if (moved || screen != before || clock.nowMillis() - usedAt < FIRST_MS) return false
        return use(UiActionKind.CLICK, node, null, screen, said).also { unheard = null }
    }

    /** Anything but a field: what stands in one is what was typed. */
    /** Something to press by its name. The search itself shows what was looked up, and is none of its results. */
    private fun pressed(node: UiNode) = UiActionKind.TYPE !in node.actions && !(node.role == InAppActions.SEARCH && lastText != null && node.label?.trim().equals(lastText, ignoreCase = true))

    private fun fields(screen: AppScreen) = screen.nodes.filter { !it.behind && UiActionKind.TYPE in it.actions && it.sensitive == null }

    /** Not the ones beside it: one listens, and asks for the microphone, and one empties the field. */
    private fun opensSearch(node: UiNode) =
        (node.role == InAppActions.SEARCH || SEARCHES.any { AppName(it).fits(node) == 0 }) && !BESIDE_SEARCH.containsMatchIn(node.label ?: node.name.orEmpty())

    /** The list that takes up the page: the one with the most in it, which stands first in the tree. */
    private fun scroller(screen: AppScreen, way: UiActionKind): UiNode? = screen.nodes.firstOrNull { !it.behind && way in it.actions }

    /** False: the control was another one by then, and has to be looked for again. */
    private suspend fun use(kind: UiActionKind, node: UiNode?, text: String?, screen: AppScreen, said: String, anyway: Boolean = false): Boolean {
        val used = hands.use(kind, node, text, screen, said, anyway)
        stale = used == AppHands.Used.STALE
        if (used == AppHands.Used.DONE) {
            unheard = node?.takeIf { kind == UiActionKind.CLICK && it != unheard && (InAppActions.mayRepeat(it) || opensSearch(it) && InAppActions.consequenceOf(it) == null) }
            enters = null
            searching = kind == UiActionKind.CLICK && node != null && opensSearch(node)
            if (searching) opener = node?.label
            before = screen
            pressedOn = screen.takeIf { kind == UiActionKind.CLICK }
            usedAt = clock.nowMillis()
            typed = kind == UiActionKind.TYPE || kind == UiActionKind.SEARCH || typed && kind == UiActionKind.SUBMIT
        }
        return when (used) {
            AppHands.Used.DONE -> true
            AppHands.Used.STALE -> false
            AppHands.Used.REFUSED -> if (kind in MAY_BE_REFUSED) false else halt(Walked.Stop.REFUSED)
            AppHands.Used.CIRCLE -> halt(Walked.Stop.CIRCLE)
            AppHands.Used.OVER -> halt(null)
        }
    }

    // ------------------------------------------------------------------ the end

    /** The app once it stopped changing: what the model answers from. */
    private suspend fun rest(): AppScreen? {
        // What the last step leads to has to begin first.
        if (before != null && hands.look() == before) hands.changed(FIRST_MS)
        // An app that was asked for something shows an empty page at once, and the results a moment later.
        if (typed && lastText != null) {
            val old = before?.nodes?.map { it.id to it.label }?.toSet().orEmpty()
            within(RESULTS_MS) { hands.look()?.let { s -> !s.loading && s.nodes.any { !it.behind && pressed(it) && it.label != null && (it.id to it.label) !in old } } != false }
        }
        val began = clock.nowMillis()
        hands.look() ?: return null
        while (hands.changed(SETTLED_MS) && clock.nowMillis() - began < RESTS_MS) hands.look() ?: return null
        return hands.look()?.also { last = it }
    }

    private fun isNew(now: PlaybackState) = now.status == PlaybackStatus.PLAYING && (played?.status != PlaybackStatus.PLAYING || played.title != now.title)

    private suspend fun plays(withinMs: Long): Boolean = within(withinMs) { hands.playing()?.let(::isNew) == true }


    private suspend fun met(goal: AppGoal): Boolean? = when (goal) {
        AppGoal.Sent -> hands.sent
        is AppGoal.Plays -> if (hands.playing().let { it == null || it.status == PlaybackStatus.UNKNOWN }) null else plays(STARTS_MS).let { if (it) isWhat(goal.what) else false }
        // Often it is a description ("shows NASA's website"), and that nothing is called so proves nothing.
        // "Shows results for tram videos" is so once the page has the words that were looked up.
        is AppGoal.Shows -> if (lastText?.let { t -> goal.name.mentions(t) && hands.look()?.nodes?.any { !it.behind && it.label?.trim().equals(t, ignoreCase = true) } == true } == true) true else within(GIVE_UP_MS) { hands.look()?.let { s -> s.nodes.any { goal.name.fits(it) != null } || s.title?.let { t -> goal.name.fits(UiNode("", "", t, emptySet())) } != null } == true }.takeIf { it }
        is AppGoal.Gone -> within(GIVE_UP_MS) { hands.look()?.nodes?.none { goal.name.fits(it) != null } == true }
    }

    /** Whether the player shows [what]: null where its title says neither that nor something else, such as an episode's name alone. */
    private suspend fun isWhat(what: String?): Boolean? {
        val wanted = NameWords.of(what).ifEmpty { return true }
        fun says() = hands.playing()?.let { NameWords.of("${it.title.orEmpty()} ${it.artist.orEmpty()}") }.orEmpty()
        fun numbers(words: List<String>) = words.zipWithNext().filter { it.first in setOf("season", "episode") && it.second.all(Char::isDigit) }.toMap()
        // Players show the title first and the rest a moment later.
        within(TITLED_MS) { says().any { it in wanted } }
        val shown = numbers(says())
        if (numbers(wanted).any { (kind, n) -> shown[kind]?.let { it != n } == true }) return false
        return if (says().any { it in wanted }) true else null
    }

    private suspend fun within(ms: Long, holds: suspend () -> Boolean): Boolean {
        val began = clock.nowMillis()
        while (!holds()) {
            if (clock.nowMillis() - began > ms) return false
            hands.changed(TICK_MS)
        }
        return true
    }

    companion object {
        /**
         * What sends off [text], just typed into [field], which looks something up: Enter in it, else the button beside it that does it. In an
         * address bar also the suggestion that is exactly this address; in a search something of that name is a result, and opening it is a step
         * of its own. [opener]: what opened the search.
         */
        fun goes(screen: AppScreen, text: String, field: UiNode, opener: String? = null): Pair<UiNode, UiActionKind>? {
            val here = screen.nodes.filter { !it.behind && it.sensitive == null && it.consequence == null }
            here.firstOrNull { it.role in InAppActions.LOOKS_UP && UiActionKind.SUBMIT in it.actions && it.label?.trim().equals(text.trim(), ignoreCase = true) }
                ?.let { return it to UiActionKind.SUBMIT }
            val pressed = here.filter { UiActionKind.CLICK in it.actions && it.role !in InAppActions.LOOKS_UP }
            fun around(node: UiNode) = node.id.substringBeforeLast('.', "")
            // The app's own bar has a "Search" among its pages, and that leads to the empty search again.
            fun inBar(node: UiNode) = node.role == InAppActions.TAB || node.label == opener && opener != null ||
                    around(node) != around(field) && pressed.count { it != node && it.label != null && around(it) == around(node) } >= 2
            pressed.singleOrNull { InAppWords.goes(it.label ?: it.name) && !inBar(it) }?.let { return it to UiActionKind.CLICK }
            val address = SpokenAddress.of(text)?.takeIf { field.role == InAppActions.ADDRESS_FIELD } ?: return null
            return pressed.firstOrNull { SpokenAddress.of(InAppWords.parts(it.label).firstOrNull()) == address }?.let { it to UiActionKind.CLICK }
        }

        private val SEARCHES = listOf("Search", "Suche", "Suchen", "Rechercher", "Recherche", "Buscar", "Cerca", "Pesquisar", "Zoeken")
        private val STARTS = listOf(
            "Play", "Resume", "Watch", "Watch now", "Abspielen", "Fortsetzen", "Lire", "Lecture", "Reprendre", "Reproducir", "Reanudar", "Riproduci", "Assistir", "Afspelen",
            "Play video", "Video abspielen", "Lire la vidéo", "Reproducir video", "Riproduci video", "Play all", "Alle abspielen", "Tout lire", "Reproducir todo", "Riproduci tutto", "Reproduzir tudo", "Alles afspelen",
        )

        /** Only a page with a player has these. */
        private val PLAYER = listOf("Video player", "Pause", "Pause video", "Skip ad", "Skip ads", "Minimize", "Enter fullscreen", "Videoplayer", "Pausieren", "Werbung überspringen", "Lecteur vidéo", "Reproductor de video", "Omitir anuncio")
        /** Say little about what something is called. */
        private val LITTLE = """the a an of for to from by about in on at and with some any my video videos clip clips movie film song music show der die das ein eine von vom zu uber fur mit und
            le la les un une de du des sur et el los las una del sobre y il lo gli i di su e o os as um uma do da het een van over en""".trim().split(Regex("\\s+")).toSet()
        private val SHORT = Regex("\\b(?:play|lire|regarder|reproducir|guarda|reproduzir) (?:le |el |lo |o )?Short$|\\bShort (?:abspielen|wiedergeben|ansehen|afspelen)$")
        private val SMALL = Regex("\\bmini", RegexOption.IGNORE_CASE)
        private val BESIDE_SEARCH = Regex("voice|sprach|vocal|\\bvoz\\b|vocale|spraak|\\bmic|clear|löschen|effacer|borrar|cancella|limpar|wissen", RegexOption.IGNORE_CASE)
        /** What only the steps of a list can say. */
        val ONLY_AS_STEPS = setOf(UiActionKind.ADDRESS_BAR, UiActionKind.SEARCH, UiActionKind.HOLD, UiActionKind.SET, UiActionKind.DRAG)
        private val MAY_BE_REFUSED = setOf(UiActionKind.SCROLL_FORWARD, UiActionKind.SCROLL_BACKWARD, UiActionKind.ADDRESS_BAR, UiActionKind.SEARCH)

        /** How long to wait for a change before looking again. Players and some apps that draw themselves tell of none. */
        private const val TICK_MS = 150L

        /** Without a change for so long, a screen that was just being built is there: an animation's frames come far closer together. */
        private const val SETTLED_MS = 250L

        /** A press that showed no effect by then has none that could still take the next control away. */
        private const val UNMOVED_MS = 700L

        /** An app that is asked to search shows at least the words by then. It costs this once for an app that doesn't. */
        private const val ANSWERS_MS = 2_000L

        /** A search over the network answers by then, or with nothing. */
        private const val RESULTS_MS = 2_500L

        /** Before a list is scrolled it gets the time to load its first page. Scrolled too early, what is wanted would appear above. */
        private const val LOOKS_MS = 700L

        /** On a screen on which nothing happens, a control that isn't there by then doesn't come. */
        private const val GIVE_UP_MS = 2_500L
        private const val ARRIVES_MS = 1_500L

        /** An episode that plays on one tap has begun by then; one that opens a page of its own waits for "Play". */
        private const val PLAYS_BY_ITSELF_MS = 3_000L

        /** A result that opens something has taken the list away by then. */
        private const val UNANSWERED_MS = 2_000L

        /** So many more results are tried where one does nothing, and so often a player is left to get to a search. */
        private const val MOST_RESULTS = 3
        private const val MOST_BACKS = 2

        /** Loading a film over a slow line. */
        private const val STARTS_MS = 10_000L

        /** As long as an app may take to show that it was pressed at all. */
        private const val FIRST_MS = 1_200L

        /** Results that come while typing are there by then, from a server too. */
        private const val COMES_WHILE_TYPING_MS = 2_000L

        /** More than any [AppName.fits]. */
        private const val MISSES = 99

        /** A player that shows its title in parts has shown them all by then. */
        private const val TITLED_MS = 1_000L

        /** A page can move for ever (a carousel, a player), so the end doesn't wait for more than this. */
        private const val RESTS_MS = 1_000L
        private const val MOST_PAGES = 8

        /** So often a control may have changed between being seen and being used. */
        private const val MOST_MISSES = 3
        private const val MOST_FOR_ONE_MS = 15_000L

        /** One call ends before the person wonders, and says how far it came. */
        private const val MOST_MS = 45_000L
    }
}
