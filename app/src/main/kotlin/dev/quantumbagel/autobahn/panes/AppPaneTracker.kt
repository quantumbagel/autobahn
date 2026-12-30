// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.pane.ContentIdentity
import dev.quantumbagel.autobahn.core.pane.Generation
import dev.quantumbagel.autobahn.core.pane.LeaveVerdict
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.pane.PaneRuntime
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState

/**
 * One app pane as every host draws it: `:windows`' pane id ([number]) and the current attempt ([generation]), plus the
 * state and reason of `:core`'s [PaneRuntime]. Number and generation name the running app, not the window: they go with
 * it when a layout change shows the same app in another window.
 */
data class AppPaneSlot(
    val pane: PaneId,
    val number: Int,
    val generation: Int,
    val content: PaneContent.App,
    val state: PaneState,
    val reason: String?,
    /** `:windows`' typed reason when the last attempt failed there; null otherwise. */
    val failure: PaneFailure? = null,
    /**
     * The app opened another screen over itself (its own, another app's, or a surface such as Settings that the companion
     * keeps input out of): it is still running underneath and Back returns to it. Null while it is on top.
     */
    val covered: AppLeftReason? = null,
    /** The app runs, but on a screen it forbids showing here, so the window is black. */
    val protected: Boolean = false,
) {
    val label: String get() = content.label ?: content.packageName
}

/** Whose current layout a window is in: a [PaneId] is unique within one layout only. */
enum class AppDisplay {
    PHONE, CAR;

    companion object {
        fun of(onCar: Boolean): AppDisplay = if (onCar) CAR else PHONE
    }
}

/** One window of the current layout [on] a display. */
data class AppWindow(val on: AppDisplay, val pane: PaneId)

/** A pane observation to hand to `ScreenEditor.report` for [requestId], of the editor of the display it is [on]. */
data class PaneReport(
    val requestId: String, val pane: PaneId, val observation: PaneObservation, val on: AppDisplay = AppDisplay.PHONE,
)

/**
 * Real app panes ([HostingMode.EMBEDDED]) between `:core` and `:windows`: follows the live layout into `:core`'s
 * [PaneRuntime] (a new generation for each new or changed app pane, a close for each one that went away), maps
 * `AppPane` events onto the runtime (attached, frame observed, identity observed, failed, closed, app left), and turns
 * the runtime's observation into reports for the edit that put the pane there, so the edit's outcome resolves to
 * appeared or saved-but-failed.
 *
 * **Two displays.** The phone and the car have a current layout each ([follow]). An app that is in both runs once: the
 * two windows have one number and one attempt, so `:windows` hands it from view to view, and it goes on in the window that
 * is left when the other one goes. Which display shows it is the hosts' decision ([shared]). Inside, everything is kept by
 * a key per running app: the phone's window id, or for an app only the car has an id of its own.
 *
 * Not thread-safe, like [PaneRuntime] and the editor it reports to: call it from the editor's worker only.
 */
class AppPaneTracker(
    clock: Clock,
    /** The phone's lock or its dark screen keeps apps in windows on the car or on the phone from running at this moment ([PhoneLockWatch]). */
    private val appsHidden: (onCar: Boolean) -> Boolean = { false },
) {
    val runtime: PaneRuntime = PaneRuntime(clock)
    private val numbers = LinkedHashMap<PaneId, Int>()
    private var nextNumber = 1

    /**
     * Panes that show an app which was running in another window: the runtime's own attempt there, and the generation
     * `:windows` knows the app by. Every later attempt has one number for both again.
     */
    private val moved = HashMap<PaneId, Pair<Long, Int>>()
    private val waiting = HashMap<AppWindow, String>()
    private val failures = HashMap<Pair<PaneId, Long>, PaneFailure>()

    /** Panes whose app is covered, with the generation it happened in (a new attempt is never covered). */
    private val covered = HashMap<PaneId, Pair<Long, AppLeftReason>>()

    /** Panes whose app forbids showing its present screen, with the attempt. */
    private val protected = HashMap<PaneId, Long>()

    /** Attempts that failed or lost their app from sight while [appsHidden]: not the app's doing. */
    private val interrupted = HashMap<PaneId, Long>()
    private var current: Map<PaneId, AppPaneSlot> = emptyMap()

    /** The app windows of each display's current layout, and the key each one's app runs under. */
    private val layouts = HashMap<AppDisplay, Map<PaneId, PaneContent.App>>()
    private var keys: Map<AppWindow, PaneId> = emptyMap()
    private val carKeys = HashMap<PaneId, PaneId>()
    private var focusOn: AppDisplay? = null

    /** Every app pane on the phone's live screen now. */
    val slots: Map<PaneId, AppPaneSlot> get() = slots(AppDisplay.PHONE)

    /** Every app pane of the current layout [on] that display. */
    fun slots(on: AppDisplay): Map<PaneId, AppPaneSlot> = layouts[on].orEmpty().mapNotNull { (pane, content) ->
        slot(pane, on)?.let { pane to it.copy(pane = pane, content = content) }
    }.toMap()

    private fun key(pane: PaneId, on: AppDisplay): PaneId? = keys[AppWindow(on, pane)]

    private fun slot(pane: PaneId, on: AppDisplay): AppPaneSlot? = key(pane, on)?.let(current::get)

    /** The app under [key] has a window in the car's layout. While there is a car, that is where it runs. */
    private fun onCar(key: PaneId): Boolean = keys.any { (window, k) -> window.on == AppDisplay.CAR && k == key }

    /** The windows of the phone's layout whose app is in the car's too. */
    val shared: Set<PaneId>
        get() {
            val onCar = keys.filterKeys { it.on == AppDisplay.CAR }.values.toSet()
            return keys.filter { (window, key) -> window.on == AppDisplay.PHONE && key in onCar }.keys.map { it.pane }.toSet()
        }

    /** The phone's pane that holds keyboard focus (an interactive app pane the person touched last), or null. */
    val focused: PaneId? get() = focused(AppDisplay.PHONE)

    /** The same for the window that was touched [on] that display; at most one app has focus on both together. */
    fun focused(on: AppDisplay): PaneId? = runtime.focused?.takeIf { focusOn == on }
        ?.let { key -> keys.entries.firstOrNull { it.key.on == on && it.value == key }?.key?.pane }

    /** The `:windows` id of the app under [key]. It never comes back for another app in this process. */
    private fun number(key: PaneId): Int = numbers.getOrPut(key) { nextNumber++ }

    private fun keyOf(number: Int): PaneId? = numbers.entries.firstOrNull { it.value == number }?.key

    /** Every app with a window in either layout: its `:windows` id and the attempt it is at. */
    val runningApps: Map<Int, Int> get() = current.values.associate { it.number to it.generation }

    /** The app with this `:windows` id, while a layout has a window for it. */
    fun running(number: Int): AppPaneSlot? = keyOf(number)?.let(current::get)

    /**
     * Follows [doc], what is open [on] that display: on screen, in another set or resting; null when it has none any more.
     * [closing] was closed a moment ago and is kept until that can't be undone any more. Returns whether the slots changed
     * (`:core` settles superseded panes itself, so no report becomes due).
     */
    fun follow(doc: ScreenDocument?, on: AppDisplay = AppDisplay.PHONE, closing: List<Pane> = emptyList()): Boolean {
        val open = doc?.openPanes.orEmpty()
        layouts[on] = (open + closing.filter { c -> open.none { it.id == c.id || it.content == c.content } }).mapNotNull { p ->
            (p.content as? PaneContent.App)?.takeIf { it.mode == HostingMode.EMBEDDED }?.let { p.id to it }
        }.toMap()
        val before = slots(on)
        val keysBefore = keys
        val apps = LinkedHashMap(layouts[AppDisplay.PHONE].orEmpty())
        val next = apps.keys.associateByTo(HashMap()) { AppWindow(AppDisplay.PHONE, it) }
        for ((pane, app) in layouts[AppDisplay.CAR].orEmpty()) {
            val key = apps.entries.firstOrNull { same(it.value, app) }?.key ?: carKey(pane)
            next[AppWindow(AppDisplay.CAR, pane)] = key
            apps.putIfAbsent(key, app)
        }
        keys = next
        waiting.keys.retainAll(next.keys)
        val changed = follow(apps) { from, key ->
            // A window that showed the app and still does: only the other display's window came or went.
            keysBefore.any { (window, was) -> was == from && next[window] == key }
        }
        return changed || slots(on) != before
    }

    /** An id for the app of the car's [pane]. The phone's layout may use the same one for something else. */
    private fun carKey(pane: PaneId): PaneId = carKeys.getOrPut(pane) { PaneId("car_" + (carKeys.size + 1)) }

    private fun same(a: PaneContent.App?, b: PaneContent.App) = a != null && a.packageName == b.packageName && a.mode == b.mode

    private fun follow(apps: Map<PaneId, PaneContent.App>, stayed: (from: PaneId, to: PaneId) -> Boolean): Boolean {
        val stays = stillRunning(apps)
        val focused = runtime.focused
        current.keys.filter { it !in apps }.forEach(runtime::close)
        stays.values.forEach { numbers.remove(it.pane) }
        for ((pane, content) in apps) {
            val st = runtime.status(pane)
            val from = stays[pane]
            if (from != null) {
                val attempt = runtime.request(pane, content)
                numbers[pane] = from.number
                moved[pane] = attempt.value to from.generation
                from.covered?.let { covered[pane] = attempt.value to it }
                if (from.protected) protected[pane] = attempt.value
                if (interrupted.remove(from.pane) != null) interrupted[pane] = attempt.value
                // In the same window nothing happens that would be reported again. In another one it is seen anew.
                if (from.pane == pane || stayed(from.pane, pane)) {
                    seenAlready(pane, attempt, from)
                    if (from.pane == focused) runtime.focus(pane)
                }
            } else if (st == null || st.expected != content || st.state == PaneState.CLOSED) {
                runtime.request(pane, content)
            }
        }
        return rebuild(apps)
    }

    /**
     * The panes of [apps] whose content is new to them but whose app runs already, and where: a layout switch put it in
     * another window, or gave it another name. It goes on there instead of being closed and started again.
     */
    private fun stillRunning(apps: Map<PaneId, PaneContent.App>): Map<PaneId, AppPaneSlot> {
        val free = current.values.filter { it.state !in OVER }.toMutableList()
        val renamed = apps.filter { (pane, app) -> same(current[pane]?.content, app) }.keys
        free.removeAll { it.pane in renamed && it.content == apps[it.pane] }
        val out = LinkedHashMap<PaneId, AppPaneSlot>()
        // A window that keeps its app comes before another one that wants the same.
        for ((pane, app) in apps.entries.sortedBy { it.key !in renamed }) {
            if (current[pane]?.content == app) continue
            val from = free.firstOrNull { it.pane == pane && same(it.content, app) }
                ?: free.firstOrNull { it.pane !in renamed && same(it.content, app) } ?: continue
            free.remove(from)
            out[pane] = from
        }
        return out
    }

    private fun seenAlready(pane: PaneId, attempt: Generation, slot: AppPaneSlot) {
        if (slot.state == PaneState.REQUESTED) return
        runtime.attached(pane, attempt)
        if (slot.state == PaneState.VISIBLE || slot.state == PaneState.INTERACTIVE) runtime.frameObserved(pane, attempt)
        if (slot.state == PaneState.INTERACTIVE) {
            runtime.identityObserved(pane, attempt, ContentIdentity.RunningApp(slot.content.packageName))
        }
    }

    /** `:core`'s attempt behind generation [generation] of [pane] as `:windows` counts it. */
    private fun attempt(pane: PaneId, generation: Int): Generation {
        val (core, known) = moved[pane] ?: return Generation(generation.toLong())
        return Generation(if (known == generation) core else generation.toLong())
    }

    /**
     * An edit [requestId] put app content into [panes]: their observation is reported for it. Returns what is already
     * known (an app that was attached before the edit's id reached here).
     */
    fun awaiting(requestId: String, panes: Collection<PaneId>, on: AppDisplay = AppDisplay.PHONE): List<PaneReport> =
        panes.flatMap { pane ->
            val key = key(pane, on) ?: return@flatMap emptyList()
            waiting[AppWindow(on, pane)] = requestId
            due(key)
        }

    /** Retry for [pane] under [requestId]: a new attempt (generation) of the same content. */
    fun retry(requestId: String, pane: PaneId, on: AppDisplay = AppDisplay.PHONE): Boolean {
        val slot = slot(pane, on) ?: return false
        runtime.request(slot.pane, slot.content)
        waiting[AppWindow(on, pane)] = requestId
        rebuild()
        return true
    }

    /** The app in [pane] failed and stays so until it is tried again. */
    fun hasFailed(pane: PaneId, on: AppDisplay = AppDisplay.PHONE): Boolean = slot(pane, on)?.state == PaneState.FAILED

    /** Choosing [content] for [pane] is choosing the app that failed there once more. */
    fun isRetry(pane: PaneId, content: PaneContent, on: AppDisplay = AppDisplay.PHONE): Boolean {
        val app = content as? PaneContent.App ?: return false
        return same(slot(pane, on)?.content, app) && hasFailed(pane, on)
    }

    /** A new attempt of the same content that no edit waits for. */
    fun again(pane: PaneId, on: AppDisplay = AppDisplay.PHONE): Boolean {
        val slot = slot(pane, on) ?: return false
        runtime.request(slot.pane, slot.content)
        return rebuild()
    }

    /**
     * The app in [pane] is opened on the phone because it may not be shown here. It leaves the window with that, which
     * is no reason to fetch it back: the window waits until somebody tries it again. False when it can be shown.
     */
    fun leftToPhone(pane: PaneId): Boolean {
        val key = slot(pane, AppDisplay.PHONE)?.takeIf { it.protected }?.pane ?: return false
        val gen = runtime.status(key)?.generation ?: return false
        failures[key to gen.value] = PaneFailure.PROTECTED
        runtime.failed(key, gen, "This app can't be shown in a window.")
        return rebuild()
    }

    /**
     * The phone is open again: a window of each app to try again because of it. Until [settled] only those that failed; an
     * app that was out of sight comes back by itself, and is started again only if it has not by then.
     */
    fun toRepair(settled: Boolean, onCarOnly: Boolean = false): List<AppWindow> = interrupted
        .filter { (key, gen) ->
            runtime.status(key)?.generation?.value == gen && (settled || current[key]?.state == PaneState.FAILED) &&
                    (!onCarOnly || onCar(key))
        }
        .keys.mapNotNull { key -> keys.entries.filter { it.value == key }.minByOrNull { it.key.on }?.key }

    /** App windows came (back) on: panes that failed or were suspended while it was off get a new attempt. */
    fun modeTurnedOn(): Boolean {
        var any = false
        for ((pane, slot) in current) {
            if (slot.state == PaneState.FAILED || slot.state == PaneState.SUSPENDED) {
                runtime.request(pane, slot.content)
                any = true
            }
        }
        return any && rebuild()
    }

    /** One `AppPane` event. Events of a generation that is no longer current are dropped by the runtime. */
    fun onEvent(event: PaneEvent): List<PaneReport> {
        val pane = keyOf(event.paneId) ?: return emptyList()
        val gen = attempt(pane, event.generation)
        when (event) {
            is PaneEvent.StateChanged -> when (val s = event.state) {
                HostState.Requested -> Unit
                is HostState.Attached -> runtime.attached(pane, gen)
                is HostState.FrameSeen -> runtime.frameObserved(pane, gen)
                is HostState.AppConfirmed -> {
                    uncover(pane, gen)
                    confirmed(pane, gen, s.component)
                }

                is HostState.Interactive -> {
                    uncover(pane, gen)
                    confirmed(pane, gen, s.component)
                }
                // The app keeps its task while the pane has no surface; it comes back with its next frame.
                is HostState.Suspended -> Unit
                // Still the same app, still interactive for the runtime: only its window settles on a new size.
                is HostState.Settling -> Unit
                is HostState.Failed -> {
                    failures[pane to gen.value] = s.failure
                    // `:windows` knows the app by its package only, and this is read out.
                    val app = current[pane]?.content
                    runtime.failed(pane, gen, app?.label?.let { s.reason.replace(app.packageName, it) } ?: s.reason)
                    if (runtime.status(pane)?.generation == gen && appsHidden(onCar(pane))) interrupted[pane] = gen.value
                }
                // The host let go of the pane (it left the composition: Settings opened, or the car picture took
                // the app over). Still on screen: a new attempt, which the next host that draws it binds.
                HostState.Closed -> if (runtime.status(pane)?.generation == gen) {
                    runtime.close(pane)
                    current[pane]?.let { runtime.request(pane, it.content) }
                }
            }

            // Only an app that is gone is started again. One that opened another screen over itself (Clock's
            // notification banner opens Settings in the pane) keeps its generation: Back returns to it, and the pane
            // becomes interactive again by itself.
            is PaneEvent.AppLeft -> when (event.reason) {
                AppLeftReason.CLOSED -> if (runtime.status(pane)?.generation == gen && appsHidden(onCar(pane))) {
                    // Behind the lock every app is out of sight. Starting it again now could not work either, and
                    // three such leaves would stop it for good.
                    interrupted[pane] = gen.value
                } else if (runtime.appLeft(pane, gen) == LeaveVerdict.RELAUNCH) {
                    current[pane]?.let { runtime.request(pane, it.content) }
                }

                AppLeftReason.COVERED, AppLeftReason.DENIED_SURFACE ->
                    if (runtime.status(pane)?.generation == gen) covered[pane] = gen.value to event.reason
            }

            is PaneEvent.Protected -> if (event.on && runtime.status(pane)?.generation == gen) protected[pane] = gen.value
            else if (protected[pane] == gen.value) protected.remove(pane)

            is PaneEvent.TopChanged, is PaneEvent.Resized, is PaneEvent.Error -> Unit
        }
        rebuild()
        return due(pane)
    }

    /** A touch in [pane]: keyboard focus follows it when the pane is interactive. */
    fun touched(pane: PaneId, on: AppDisplay = AppDisplay.PHONE): Boolean {
        val focused = key(pane, on)?.let(runtime::focus) == true
        if (focused) focusOn = on
        return focused
    }

    /** Focus leaves the app that was touched [on] that display; one on the other display keeps it. */
    fun clearFocus(on: AppDisplay = AppDisplay.PHONE) {
        if (focusOn == on) runtime.clearFocus()
    }

    private fun uncover(pane: PaneId, gen: Generation) {
        if (covered[pane]?.first == gen.value) covered.remove(pane)
    }

    private fun confirmed(pane: PaneId, gen: Generation, component: String) {
        if (interrupted[pane] == gen.value) interrupted.remove(pane)
        // The machine only confirms after a real frame; the runtime is told both, in order.
        runtime.frameObserved(pane, gen)
        runtime.identityObserved(pane, gen, ContentIdentity.RunningApp(component.substringBefore('/')))
    }

    private fun due(key: PaneId): List<PaneReport> {
        val observation = runtime.observation(key) ?: return emptyList()
        return waiting.keys.filter { keys[it] == key }
            .map { window -> PaneReport(checkNotNull(waiting.remove(window)), window.pane, observation, window.on) }
    }

    /** Failures still remembered: at most one per app pane on screen (those of its current attempt). */
    internal val rememberedFailures: Int get() = failures.size

    private fun rebuild(apps: Map<PaneId, PaneContent.App> = current.mapValues { it.value.content }): Boolean {
        // Only the current attempt's failure is ever shown; older attempts' and gone panes' are dropped (audit U3).
        failures.keys.retainAll { (pane, gen) -> pane in apps && runtime.status(pane)?.generation?.value == gen }
        interrupted.keys.retainAll(apps.keys)
        protected.keys.retainAll(apps.keys)
        moved.entries.removeAll { (pane, m) -> pane !in apps || runtime.status(pane)?.generation?.value != m.first }
        val next = apps.mapNotNull { (pane, content) ->
            val st = runtime.status(pane) ?: return@mapNotNull null
            val failure = failures[pane to st.generation.value]?.takeIf { st.state == PaneState.FAILED }
            val over = covered[pane]?.takeIf { it.first == st.generation.value && st.state !in OVER }?.second
            pane to AppPaneSlot(
                pane,
                number(pane),
                moved[pane]?.second ?: st.generation.value.toInt(),
                content,
                st.state,
                st.reason,
                failure,
                over,
                protected[pane] == st.generation.value && st.state !in OVER,
            )
        }.toMap()
        val changed = next != current
        current = next
        return changed
    }

    private companion object {
        /** Attempts that are over: nothing of theirs is covered any more. */
        val OVER = setOf(PaneState.FAILED, PaneState.CLOSED)
    }
}

/**
 * Acts on a composed app pane by its `:windows` id: Back into it, and keyboard focus to its app. The app posts these
 * to the main thread, where `:windows`' pane controllers live; tests record them.
 */
interface AppPaneControl {
    fun back(number: Int)

    fun focus(number: Int)

    companion object {
        val NONE: AppPaneControl = object : AppPaneControl {
            override fun back(number: Int) = Unit

            override fun focus(number: Int) = Unit
        }
    }
}
