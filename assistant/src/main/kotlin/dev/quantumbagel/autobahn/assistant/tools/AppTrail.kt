// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.AppScreen
import dev.quantumbagel.autobahn.assistant.port.UiNode

/**
 * Where one request has been in an app: the screens it saw and the steps it took from each. It goes on when a run ends and
 * another one begins, so that a model that starts over doesn't start its circle over too.
 *
 * That an app changed is no progress: a new screen is, or a control with a name that wasn't used there yet, or new text. A step
 * that would only repeat is not taken ([circling]), and after [MOST_IDLE] steps in a row that led nowhere it is [stuck].
 */
internal class AppTrail(val request: Long?, val app: String, startedAtMs: Long) {
    private class Visit(val place: Int, val step: String, val typed: Int)

    /** What each screen shows, without what changes by itself: times, counts, positions. */
    private val places = ArrayList<Set<String>>()
    private val visits = ArrayList<Visit>()
    private val looks = ArrayList<Visit>()
    private val typed = LinkedHashSet<String>()

    /** The steps this request took in the app, as they were written. */
    val did = ArrayList<String>()

    /** How often a circle was noticed. */
    var circles = 0
        private set

    /** Steps in a row that led nowhere new. */
    private var idle = 0

    /** When it last got somewhere new. The time a question takes is the person's, and is added. */
    var movedAtMs = startedAtMs

    /** This request used up what it may do in the app. */
    var over: RunEnd? = null

    val stuck: Boolean get() = idle >= MOST_IDLE

    /**
     * Whether [step] on [screen] would go round again: it was taken from here before, with other steps in between and nothing new
     * typed since. Twice in a row is none (scrolling on, a plus button). Counts it if so.
     */
    fun circling(screen: AppScreen, step: String): Boolean {
        val here = place(screen)
        val last = visits.indexOfLast { it.place == here && it.step == plain(step) }
        if (last < 0 || last == visits.lastIndex || typed.size > visits[last].typed) return false
        circles++
        return true
    }

    /** [text]: what the step typed. [named]: the control has a name, so that it is known what was tried. */
    fun took(before: AppScreen, step: String, named: Boolean, text: String?, after: AppScreen, atMs: Long) {
        looks.clear()
        val from = place(before)
        val known = places.size
        val to = place(after)
        val untried = named && visits.none { it.place == from && it.step == plain(step) }
        val new = to >= known || text != null && typed.add(text.trim().lowercase()) || untried && after != before
        idle = if (new) 0 else idle + 1
        if (new) movedAtMs = atMs
        visits += Visit(from, plain(step), typed.size)
    }

    private val touches = HashMap<String, Int>()

    /** The app shows something new, which only its picture says. */
    fun drewAnew(atMs: Long) {
        looks.clear()
        movedAtMs = atMs
    }

    /**
     * [name] was pressed at a place in a picture. The app's controls say nothing about what came of it, so it counts by its name: pressed again and
     * again it leads nowhere. Boxes to open one after the other are allowed a few.
     */
    fun touched(name: String, atMs: Long) {
        looks.clear()
        val new = touches.merge(plain(name), 1, Int::plus)!! <= MOST_TOUCHES
        idle = if (new) 0 else idle + 1
        if (new) movedAtMs = atMs
    }

    /** What was done from [screen] before, for the model: it doesn't recognize a screen by itself. Null for a new one. */
    fun tried(screen: AppScreen): String? {
        val here = place(screen)
        return visits.filter { it.place == here }.map { it.step }.distinct().takeLast(MOST_TOLD).ifEmpty { null }?.joinToString("; ")
    }

    /** Whether [screen] was looked at like this already, with nothing done and nothing changed since. */
    fun looked(screen: AppScreen, find: String?): Boolean {
        val look = Visit(place(screen), plain(find.orEmpty()), typed.size)
        if (looks.lastOrNull()?.place != look.place) looks.clear()
        looks += look
        return looks.count { it.step == look.step } > 1
    }

    /** It only looks, again and again. */
    val staring: Boolean get() = looks.size > MOST_LOOKS

    private fun place(screen: AppScreen): Int {
        val marks = screen.nodes.filter { !it.behind }.map(::mark).toSet() + listOfNotNull(screen.title?.let { "title ${plain(it)}" })
        places.indexOfFirst { alike(it, marks) }.let { if (it >= 0) return it }
        places += marks
        return places.lastIndex
    }

    /** A control without a name is only known by where it stands. */
    private fun mark(node: UiNode): String = "${node.role} ${plain(node.label ?: node.name ?: node.id)}"

    private fun alike(a: Set<String>, b: Set<String>): Boolean {
        val both = a.count { it in b }
        return both >= ALIKE * (a.size + b.size - both)
    }

    private fun plain(text: String): String = if (ID.matches(text)) text else NUMBER.replace(text.lowercase(), "#")

    private companion object {
        const val ALIKE = 0.8
        const val MOST_IDLE = 4
        const val MOST_TOLD = 6
        const val MOST_TOUCHES = 5

        /** So often a request may look at a screen on which nothing changes and nothing is done. */
        const val MOST_LOOKS = 4
        val NUMBER = Regex("\\d+([.:,]\\d+)*")

        /** How a control's place in the app's tree is written: "0.2.0.1". */
        val ID = Regex("\\d+(\\.\\d+)+")
    }
}
