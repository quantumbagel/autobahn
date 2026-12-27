// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.display.AppOpenMode
import dev.quantumbagel.autobahn.guest.Guest
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.ShellIntent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Only package names from confirmed interactions. Never store a task, label, notification or launch capability. */
internal class DesktopHistory {
    private val recent = MutableStateFlow<List<String>>(emptyList())
    val packages = recent.asStateFlow()

    fun used(pkg: String) {
        recent.value = (listOf(pkg) + (recent.value - pkg)).take(12)
    }

    fun clear() { recent.value = emptyList() }
}

/** [minimized]: [pane] is open but off screen. */
internal data class DesktopTask(
    val app: LaunchableApp, val pane: PaneId?, val guest: Stage?, val minimized: Boolean = false,
) {
    // A quick switch must never reach ShellIntent.OpenApp (which replaces a single-pane dashboard).
    fun mode(preference: AppOpenMode): AppOpenMode = when {
        preference == AppOpenMode.IMMERSIVE -> preference
        pane != null || preference == AppOpenMode.EXPANDED -> AppOpenMode.EXPANDED
        else -> AppOpenMode.TEMPORARY
    }
}

/** The launcher's apps by package, once they have been listed. */
internal val HomeUiState.launchables: Map<String, LaunchableApp>
    get() = pinCandidates.orEmpty().associateBy { it.packageName }

/** The app as the launcher names it now, else by its saved label, else by the end of its package name. */
internal fun PaneContent.App.launchable(apps: Map<String, LaunchableApp>): LaunchableApp =
    apps[packageName] ?: LaunchableApp(packageName, label ?: packageName.substringAfterLast('.'))

/**
 * The windows on screen, in the order a display of [shape] arranges them. The minimized window is not among them, and an
 * empty one has nothing to open.
 */
internal fun openWindows(layout: ScreenLayout, shape: DisplayShape): List<Pane> =
    layout.arrangementFor(shape).leaves()
        .mapNotNull { id -> layout.panes.firstOrNull { it.id == id } }
        .filter { it.content != PaneContent.Empty }

/**
 * What choosing [pane] in Apps or Overview sends. The minimized window goes back to its place, which closes the sheet
 * once it is done. Any other fills the screen; an app does so the way it does from the rail. The driving policy is asked
 * where these are handled, not here.
 */
internal fun windowIntents(ui: HomeUiState, pane: PaneId): List<HomeIntent> {
    val document = ui.document ?: return emptyList()
    val content = document.layout.content(pane) ?: return emptyList()
    return when {
        document.layout.isMinimized(pane) -> listOf(EditIntent.RestorePane(pane))
        // Opening an app that is already full screen would leave full screen.
        pane == document.fullscreen -> listOf(ShellIntent.CloseSheet)
        content is PaneContent.App && content.mode == HostingMode.EMBEDDED -> {
            val app = content.launchable(ui.launchables)
            listOf(ShellIntent.OpenApp(app.packageName, app.label))
        }
        else -> listOf(EditIntent.Fullscreen(pane), ShellIntent.CloseSheet)
    }
}

internal enum class PickElsewhere { SWAP, RESTORE, FULL }

/** What choosing an app for [pane] does when it already has a window: an app runs in one window only. */
internal fun pickElsewhere(document: ScreenDocument, pane: PaneId): Map<String, Pair<PaneId, PickElsewhere>> =
    document.layout.panes.filter { it.id != pane }.mapNotNull { other ->
        val app = other.content as? PaneContent.App ?: return@mapNotNull null
        app.packageName to (other.id to when {
            document.layout.isMinimized(other.id) -> PickElsewhere.RESTORE
            // Trading places behind a full screen window would leave the old one in front.
            document.fullscreen == pane -> PickElsewhere.FULL
            else -> PickElsewhere.SWAP
        })
    }.toMap()

/** What choosing [app] for [pane] sends. The controller closes the sheet once a placement or a restore is done. */
internal fun pickIntents(document: ScreenDocument?, pane: PaneId, app: LaunchableApp): List<HomeIntent> {
    val (other, how) = document?.let { pickElsewhere(it, pane)[app.packageName] } ?: return listOf(app.placeIn(pane))
    return when (how) {
        PickElsewhere.SWAP -> listOf(EditIntent.SwapPanes(pane, other), ShellIntent.CloseSheet)
        PickElsewhere.RESTORE -> listOf(EditIntent.RestorePane(other))
        PickElsewhere.FULL -> listOf(EditIntent.Fullscreen(other), ShellIntent.CloseSheet)
    }
}

/** Current bindings take precedence over history. A configured pane isn't evidence that a task is running. */
internal fun desktopTasks(ui: HomeUiState, recent: List<String>, guest: Guest?): List<DesktopTask> {
    val apps = ui.launchables
    val panes = linkedMapOf<String, DesktopTask>()
    for (pane in ui.document?.layout?.panes.orEmpty()) {
        val app = pane.content as? PaneContent.App ?: continue
        if (app.mode != HostingMode.EMBEDDED) continue
        val minimized = ui.document?.layout?.isMinimized(pane.id) == true
        panes.putIfAbsent(app.packageName, DesktopTask(app.launchable(apps), pane.id, null, minimized))
    }
    if (guest != null && (guest.stage == Stage.LIVE || guest.stage == Stage.HIDDEN)) {
        val pkg = guest.packageName
        panes.putIfAbsent(pkg, DesktopTask(apps[pkg] ?: LaunchableApp(pkg, guest.label), null, guest.stage))
    }
    return (recent + panes.keys).distinct().mapNotNull { pkg ->
        panes[pkg] ?: if (ui.pinCandidates != null && pkg !in apps) null
        else DesktopTask(apps[pkg] ?: LaunchableApp(pkg, pkg.substringAfterLast('.')), null, null)
    }
}
