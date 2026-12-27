// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.guest

import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.ui.DesktopHistory
import dev.quantumbagel.autobahn.ui.launchables
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal class GuestWindows(private val container: AppContainer) {
    private class Host(val context: Context, val onCar: Boolean, val lifecycle: Lifecycle) {
        val prefs = DisplayPreferences.get(context)
        val access = BannerAccess(context)
        val guard: KeyguardManager? = context.getSystemService(KeyguardManager::class.java)
        val users: UserManager? = context.getSystemService(UserManager::class.java)
        val power: PowerManager? = context.getSystemService(PowerManager::class.java)
    }

    private var host: Host? = null

    /** The display of the guest that waits while no dashboard is drawn. */
    private var waitsOnCar = false
    val history = DesktopHistory()

    private fun endSession() {
        router.reset()
        history.clear()
        host?.let { if (it.onCar) container.carWorkspace else container.phoneWorkspace }?.reset()
    }

    fun available(onCar: Boolean) = host?.onCar == onCar && allowed(false) && !home.value.drive.homeRestricted

    internal val home get() = container.controller.state
    internal val mode get() = container.windows.mode
    private val router = GuestRouter(SystemClock::elapsedRealtime, ::allowed, ::destination) { pkg ->
        // Only a rail launch uses the ordinary launcher intent. Never reconstruct a failed notification.
        val context = host?.context ?: return@GuestRouter false
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return@GuestRouter false
        if (!allowed(false)) return@GuestRouter false
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle()
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
        container.openedOnPhone(pkg, state.value?.let { guestName(it, home.value.launchables) ?: it.label } ?: pkg)
        true
    }
    internal val state: StateFlow<Guest?> get() = router.state
    val active: StateFlow<Boolean> = router.active

    /** Only the resumed, selected host registers. Never hold an Activity or Presentation context. */
    internal fun attach(context: Context, onCar: Boolean, lifecycle: Lifecycle): () -> Unit {
        val next = Host(context.applicationContext, onCar, lifecycle)
        if (host != null || waitsOnCar != onCar) endSession()
        host = next
        waitsOnCar = onCar
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (host === next) endSession()
            }
        }
        ContextCompat.registerReceiver(
            next.context, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_USER_BACKGROUND)
            }, ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && host === next) endSession()
        }
        lifecycle.addObserver(observer)
        return {
            lifecycle.removeObserver(observer)
            next.context.unregisterReceiver(screenOff)
            if (host === next) {
                // Another page of Autobahn is in front, not another app: a window kept on purpose waits for the return.
                val waits = allowed(false) && router.leave()
                if (!waits) endSession()
                host = null
            }
        }
    }

    private fun allowed(notification: Boolean): Boolean {
        val h = host ?: return false
        return try {
            h.onCar == home.value.appsOnCar && h.lifecycle.currentState == Lifecycle.State.RESUMED &&
                    container.appInteraction.allowed() && h.guard?.isKeyguardLocked == false &&
                    !h.guard.isDeviceLocked && h.users?.isUserUnlocked == true && h.power?.isInteractive == true &&
                    (!notification || (!homeBanners.restricted.value && h.access.canReceive()))
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun destination(pkg: String): Destination {
        val ui = home.value
        // A window of either display's layout has the app: it runs once.
        val layouts = listOf(ui, container.controller.carState.value)
        val slot = layouts.any { on -> on.appPanes.values.any { it.content.packageName == pkg } }
        val embedded = layouts.flatMap { it.document?.layout?.panes.orEmpty() }.any {
            val app = it.content as? PaneContent.App
            app?.mode == HostingMode.EMBEDDED && app.packageName == pkg
        }
        return Destination(
            mode.value is ModeState.On, ui.appsOnCar, container.appPaneControls.displayFor(pkg),
            reserved = slot || embedded, keepAlive = host?.prefs?.profile(pkg)?.keepAlive == true,
        )
    }

    @MainThread
    fun launch(
        packageName: String,
        label: String,
        target: BannerTarget = BannerTarget.AUTO,
        open: ((Int) -> Boolean)? = null,
    ) {
        if (packageName == host?.context?.packageName || !ScreenLimits.PACKAGE_NAME.matches(packageName)) {
            router.reset()
            return
        }
        router.launch(packageName, label.ifBlank { packageName }, target, open)
    }

    fun back(): Boolean {
        val guest = state.value ?: return false
        if (guest.stage == Stage.HIDDEN) return false
        dismiss(guest, retain = true)
        return true
    }

    fun close() {
        back()
    }

    fun reset() {
        val previous = host
        val claim = state.value?.claim
        claim?.cancelled = true
        container.scope.launch {
            if (host === previous && (state.value == null || state.value?.claim === claim)) endSession()
        }
    }

    // Car Back may arrive off-main. Invalidate immediately, then close only the claim that Back saw.
    private fun dismiss(guest: Guest, retain: Boolean) {
        guest.claim.cancelled = true
        container.scope.launch { router.close(guest.claim, retain) }
    }

    internal fun close(guest: Guest) {
        if (state.value?.claim === guest.claim) dismiss(guest, retain = true)
    }

    /** [guest] goes on while its window is not drawn. */
    internal fun waits(guest: Guest) = state.value === guest && guest.stage == Stage.HIDDEN && host?.lifecycle.let {
        it == null || it.currentState == Lifecycle.State.RESUMED
    }

    internal fun toggle(guest: Guest) = router.toggle(guest)
    internal fun openPhone(guest: Guest) = router.openPhone(guest)
    internal fun retry(guest: Guest) = router.retry(guest)
    internal fun leaveToPhone(guest: Guest) = router.leaveToPhone(guest)
    internal fun unavailable(guest: Guest) = router.unavailable(guest)

    internal fun canShow(guest: Guest): Boolean {
        if (state.value !== guest || !allowed(guest.claim.notification)) return false
        if (guest.claim.cancelled && guest.stage != Stage.HIDDEN) return false
        if (!guest.hosted) return true
        val dest = destination(guest.packageName)
        if (guest.stage == Stage.HIDDEN && !dest.keepAlive) return false
        return dest.windowsOn && !dest.reserved && dest.display == null
    }

    private var returning: Guest? = null

    // AppPaneView checks the same gate synchronously for Back, focus and forwarded touches. A covered
    // window may pass that gate only for the explicit return button, never for a gesture or focus request.
    internal fun returnToApp(guest: Guest, controller: AppPaneController) {
        if (guest.stage != Stage.COVERED || !canShow(guest) || controller.isShownElsewhere) return
        returning = guest
        try {
            controller.back()
        } finally {
            returning = null
        }
    }

    internal fun canInteract(guest: Guest): Boolean =
        (guest.stage == Stage.LIVE || returning === guest) && !guest.claim.cancelled && state.value === guest &&
                mode.value is ModeState.On && allowed(guest.claim.notification)

    internal fun refresh(guest: Guest, controller: AppPaneController) {
        router.refresh(guest, controller.state.takeUnless { controller.isShownElsewhere })
        val next = state.value
        if (guest.stage == Stage.STARTING && next?.claim === guest.claim && next.stage == Stage.LIVE) {
            history.used(guest.packageName)
        }
    }

    internal fun event(guest: Guest, controller: AppPaneController, event: PaneEvent) {
        if (state.value !== guest || event.paneId != GUEST_PANE || event.generation != guest.generation) return
        when (event) {
            is PaneEvent.StateChanged -> if (event.state.isTerminal) router.unavailable(guest) else refresh(
                guest,
                controller
            )

            is PaneEvent.AppLeft -> router.left(guest, event.reason)

            else -> Unit // :windows turns terminal open/refusal errors into Failed; never retry input errors.
        }
    }
}
