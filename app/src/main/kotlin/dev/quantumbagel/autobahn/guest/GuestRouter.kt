// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.guest

import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

// AppPaneTracker numbers dashboard panes from 1. Zero is a valid :windows id, never registered with Home.
internal const val GUEST_PANE = 0

internal data class Destination(
    val windowsOn: Boolean,
    val onCar: Boolean,
    val display: Int?,
    val reserved: Boolean,
    val keepAlive: Boolean,
)

internal enum class Stage { WAITING, STARTING, LIVE, COVERED, HIDDEN, OFFER_PHONE, FAILED }

/** A new claim even when reusing the very same pane. Never put an action in saved or rendered state. */
internal class Claim(val started: Long, val notification: Boolean) {
    @Volatile
    var cancelled = false
}

internal data class Guest(
    val claim: Claim,
    val packageName: String,
    val label: String,
    val target: BannerTarget,
    val stage: Stage,
    val generation: Int,
    val expanded: Boolean = target == BannerTarget.FULLSCREEN,
) {
    /** Its `:windows` id and generation while it has an app of its own running. */
    fun pane(): Map<Int, Int> = if (hosted) mapOf(GUEST_PANE to generation) else emptyMap()

    val hosted get() = stage == Stage.STARTING || stage == Stage.LIVE || stage == Stage.COVERED || stage == Stage.HIDDEN
}

/** Main-thread, with the Android policy and clock supplied at the boundary. */
internal class GuestRouter(
    private val now: () -> Long,
    private val allowed: (notification: Boolean) -> Boolean,
    private val destination: (String) -> Destination,
    private val phone: (String) -> Boolean,
) {
    private val current = MutableStateFlow<Guest?>(null)
    val state = current.asStateFlow()
    private val visible = MutableStateFlow(false)
    val active = visible.asStateFlow()
    private var generation = 0
    private var pending: ((Int) -> Boolean)? = null

    private fun show(guest: Guest?) {
        if (guest == null || guest.stage == Stage.HIDDEN || guest.stage == Stage.FAILED) pending = null
        current.value = guest
        visible.value = guest != null && guest.stage != Stage.HIDDEN
    }

    fun reset() = show(null)

    /** The dashboard is not drawn for a while. Says whether a window waits for it: only one put away to be kept. */
    fun leave(): Boolean {
        val guest = current.value ?: return false
        if (guest.stage == Stage.HIDDEN && destination(guest.packageName).keepAlive) return true
        reset()
        return false
    }

    fun launch(pkg: String, label: String, target: BannerTarget, open: ((Int) -> Boolean)?) {
        if (!allowed(open != null)) return reset()
        val dest = destination(pkg)
        val old = current.value?.takeIf {
            it.hosted && it.packageName == pkg && it.stage != Stage.COVERED &&
                    (it.stage != Stage.HIDDEN || dest.keepAlive) && allowed(it.claim.notification)
        }
        val stage = when {
            target == BannerTarget.PHONE || !dest.windowsOn -> Stage.OFFER_PHONE
            dest.display != null || dest.reserved -> Stage.WAITING
            else -> Stage.STARTING
        }
        // Binding equality includes the label. Retain the bound label as well as the generation on reuse.
        if (stage == Stage.STARTING && old == null) generation++
        val guest = Guest(Claim(now(), open != null), pkg, old?.label ?: label, target, stage, generation)
        pending = open
        show(guest)
        when {
            target == BannerTarget.PHONE || (!dest.windowsOn && !dest.onCar) -> openPhone(guest)
            stage == Stage.WAITING -> refresh(guest, null)
        }
    }

    fun close(claim: Claim, retain: Boolean) {
        val guest = current.value?.takeIf { it.claim === claim } ?: return
        if (!retain || guest.stage != Stage.LIVE || !allowed(claim.notification)) return reset()
        val dest = destination(guest.packageName)
        if (dest.keepAlive && dest.windowsOn && !dest.reserved && dest.display == null) {
            show(guest.copy(stage = Stage.HIDDEN))
        } else reset()
    }

    fun toggle(guest: Guest) {
        if (guest !== current.value || guest.claim.cancelled || !guest.hosted || guest.stage == Stage.HIDDEN) return
        if (!allowed(guest.claim.notification)) return reset()
        show(guest.copy(expanded = !guest.expanded))
    }

    /** Try again in the window itself. A notification's action is spent on its one attempt and is never repeated. */
    fun retry(guest: Guest) {
        if (guest !== current.value || guest.hosted || guest.claim.notification) return
        launch(guest.packageName, guest.label, guest.target, null)
    }

    /** The app may not be shown here: it goes on, on the phone. */
    fun leaveToPhone(guest: Guest) {
        if (guest === current.value && guest.hosted) launch(guest.packageName, guest.label, BannerTarget.PHONE, null)
    }

    fun openPhone(guest: Guest) {
        if (guest === current.value && guest.stage == Stage.OFFER_PHONE) dispatch(guest, 0)
    }

    private fun dispatch(guest: Guest, display: Int, inGuest: Boolean = false) {
        val action = pending
        if (guest !== current.value || guest.claim.cancelled || (guest.claim.notification && action == null)) return
        if (!allowed(action != null)) return reset()
        if (expired(guest)) return show(guest.copy(stage = Stage.FAILED))
        // Consume *before* entering application or Binder code. False, cancellation and exceptions are final.
        pending = null
        if (guest.claim.cancelled) return
        val sent = try {
            when {
                action != null -> action(display)
                display == 0 -> phone(guest.packageName)
                else -> true // The dashboard or AppPane has already launched the app.
            }
        } catch (_: Exception) {
            false
        }
        if (current.value !== guest) return
        when {
            !sent -> show(guest.copy(stage = Stage.FAILED))
            inGuest -> show(guest.copy(stage = Stage.LIVE))
            else -> reset()
        }
    }

    private fun expired(guest: Guest) = pending != null && now() - guest.claim.started >= 30_000L

    fun unavailable(guest: Guest) {
        if (guest !== current.value) return
        when {
            guest.stage == Stage.HIDDEN -> reset()
            guest.claim.notification && (pending == null || expired(guest)) -> show(guest.copy(stage = Stage.FAILED))
            else -> show(guest.copy(stage = Stage.OFFER_PHONE))
        }
    }

    fun left(guest: Guest, reason: AppLeftReason) {
        if (guest !== current.value) return
        if (guest.stage == Stage.HIDDEN) return reset()
        if (guest.stage != Stage.LIVE && guest.stage != Stage.COVERED) return unavailable(guest)
        if (reason == AppLeftReason.CLOSED || !allowed(guest.claim.notification)) return reset()
        // Keep the same task while another activity covers it. Only an explicit Back can be sent.
        show(guest.copy(stage = Stage.COVERED))
    }

    private fun confirmed(guest: Guest, pane: PaneState?) = pane is PaneState.Interactive &&
            pane.displayId > 0 && pane.component.substringBefore('/') == guest.packageName

    /** Re-read both the dashboard and the guest controller; an event alone is not display authority. */
    fun refresh(guest: Guest, pane: PaneState?) {
        if (guest !== current.value || (guest.claim.cancelled && guest.stage != Stage.HIDDEN)) return
        if (!allowed(guest.claim.notification)) return reset()
        if (expired(guest)) return show(guest.copy(stage = Stage.FAILED))
        if (!guest.hosted && guest.stage != Stage.WAITING) return
        val dest = destination(guest.packageName)
        if (!dest.windowsOn) return unavailable(guest)
        if (guest.stage == Stage.HIDDEN && !dest.keepAlive) return reset()
        if (guest.stage == Stage.LIVE || guest.stage == Stage.COVERED || guest.stage == Stage.HIDDEN) {
            if (dest.reserved || dest.display != null) return reset()
            if (pane?.isTerminal == true) return unavailable(guest)
            if (guest.stage == Stage.COVERED && confirmed(guest, pane)) show(guest.copy(stage = Stage.LIVE))
            return
        }
        if (now() - guest.claim.started >= 12_000L) return unavailable(guest)
        when {
            dest.display != null && dest.display > 0 -> dispatch(guest, dest.display)
            guest.stage == Stage.WAITING -> if (!dest.reserved) unavailable(guest)
            dest.reserved -> show(guest.copy(stage = Stage.WAITING))
            pane?.isTerminal == true -> unavailable(guest)
            pane is PaneState.Interactive && confirmed(guest, pane) -> {
                dispatch(guest, pane.displayId, inGuest = true)
            }
        }
    }

}
