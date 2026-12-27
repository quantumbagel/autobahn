// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec

/**
 * Runs automation actions through [inner] (`:assistant`'s executor on the one editor), opening an `open_app` action's
 * app running in its pane. App windows is required for that: there is no fallback to a shortcut.
 *
 * Rules stored by earlier builds, or proposed while App windows was off, say `mode=shortcut`; they open the app in its
 * pane too, as do rules with no mode or one this build does not know (which [inner] would place as a shortcut). The
 * hosting modes this build knows but does not choose (`system_split`, `mirror`) are passed as they are, for the
 * pipeline to answer. The stored rule is not changed, so its approval and fingerprint stay as they were.
 *
 * Whether the app can run in a pane is asked when the action runs, of the edit pipeline's own [capability] check (the
 * same object `ScreenEditor` asks). If it can't, the action is [ActionResult.Failed] with that check's reason and
 * [inner] is not called, so the layout stays as it was. If App windows goes off just after, the pipeline refuses the
 * edit itself.
 *
 * The inner executor restores an existing minimized window as it is, but only after this same availability check.
 */
class LiveHostingExecutor(
    private val inner: ActionExecutor,
    private val capability: CapabilityCheck,
    /** Why an app was not opened, and what to do, where [capability] refuses it without a reason (from strings). */
    private val unavailableWords: (String) -> String = { "Turn on App windows to open $it." },
    /** How the preview a person approves describes an `open_app`: in a window, if App windows is on (from strings). */
    private val hostingWords: (String) -> String = { "open $it in a new window if App windows is on" },
) : ActionExecutor {
    override suspend fun execute(action: ActionSpec, context: ActionContext): ActionResult =
        run(action) { inner.execute(it, context) }

    override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult =
        run(action) { inner.execute(it, context, position) }

    private suspend fun run(action: ActionSpec, execute: suspend (ActionSpec) -> ActionResult): ActionResult {
        val pkg = action.parameters["package"]
        if (pkg == null || !runsInPane(action)) return execute(action)
        unavailable(pkg, action)?.let { return ActionResult.Failed(it) }
        return execute(resolve(action))
    }

    /** Why the app can't run in a pane now, a sentence that says what to do; null when it can. */
    private fun unavailable(pkg: String, action: ActionSpec): String? {
        val label = action.parameters["label"]
        val verdict = capability.check(PaneContent.App(pkg, HostingMode.EMBEDDED, label))
        return (verdict as? CapabilityVerdict.Unsupported)?.reason?.ifBlank { unavailableWords(label ?: pkg) }
    }

    /**
     * The approval preview's words for [action]. An `open_app` that runs in a pane ([resolve]) says what it needs for
     * that; anything else is the inner executor's words.
     */
    override fun describe(action: ActionSpec): String {
        if (!runsInPane(action)) return inner.describe(action)
        val app = action.parameters["label"] ?: action.parameters["package"] ?: return inner.describe(action)
        return hostingWords(app)
    }

    /**
     * An app that can be shown in no way at all (not installed any more) is refused with the pipeline's reason. App
     * windows being off now is only noted: it has to be on when the rule runs, not when it is approved.
     */
    override fun check(action: ActionSpec): ActionCheck {
        val own = inner.check(action)
        if (own is ActionCheck.Refused || action.command != ScreenEditorActionExecutor.OPEN_APP) return own
        val pkg = action.parameters["package"] ?: return own
        val verdict = capability.check(PaneContent.App(pkg, HostingMode.SHORTCUT, action.parameters["label"]))
        if (verdict is CapabilityVerdict.Unsupported) return ActionCheck.Refused(verdict.reason)
        if (!runsInPane(action)) return own
        return unavailable(pkg, action)?.let(ActionCheck::Note) ?: own
    }

    /** [action] as it is carried out: an `open_app` with the app running in its pane, whatever App windows is now. */
    fun resolve(action: ActionSpec): ActionSpec =
        if (!runsInPane(action)) action
        else action.copy(parameters = action.parameters + ("mode" to HostingMode.EMBEDDED.name.lowercase()))

    /** An `open_app` that does not name one of the other hosting modes this build knows. */
    private fun runsInPane(action: ActionSpec): Boolean {
        if (action.command != ScreenEditorActionExecutor.OPEN_APP) return false
        val stored = HostingMode.entries.firstOrNull { it.name.equals(action.parameters["mode"], ignoreCase = true) }
        return stored == null || stored == HostingMode.SHORTCUT || stored == HostingMode.EMBEDDED
    }
}
