// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.dashboard.OutcomeWatcher
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause

/** Which microphone Talk uses, as the Talk surface states it. */
enum class TalkMicrophone { PHONE, CAR }

/** The app's rules for the Talk surface, from `:vehicle`'s decision. Pure. */
object TalkPolicy {
    /**
     * Driving never mutes the microphone. A dropped car link does:
     * the car's microphone is gone and the phone's must not take over silently, so the microphone stays muted until
     * the link is back or the car surface is released (then the next Talk chooses again).
     */
    fun micMuted(decision: DrivingDecision): Boolean =
        decision is DrivingDecision.Unknown && decision.cause == UnknownCause.LINK_LOST

    /** The car's microphone and speaker while a real car is projecting; the phone's otherwise (bench included). */
    fun microphone(projectingRealCar: Boolean): TalkMicrophone =
        if (projectingRealCar) TalkMicrophone.CAR else TalkMicrophone.PHONE
}

/**
 * The assistant's wait for an edit's panes. Autobahn's own windows and empty panes are drawn by this process in the
 * same frame as the layout and cannot fail to appear, so they are reported at once; so is an app pane that does not
 * run the app ([OutcomeReports.drawnHere]: a shortcut placeholder, Autobahn's own drawing of the app's icon and name,
 * which no host will ever report), so nothing waits 15 s for it. Its honest kind stays on the pane (`presentation`),
 * and the automation executor says "placed as a shortcut". Running app panes are handed to [appPanes] (Home's pane
 * runtime, which reports them as `:windows` shows the app); then `:core`'s own [ScreenEditor.awaitOutcome] waits for
 * the rest. Runs where the editor runs.
 */
class TileOutcomeWatcher(
    private val timeoutMillis: Long = ScreenEditor.OUTCOME_TIMEOUT_MILLIS,
    private val appPanes: (ScreenEditor, String, Set<PaneId>) -> Unit = { _, _, _ -> },
) : OutcomeWatcher {
    override suspend fun await(editor: ScreenEditor, requestId: String, panes: Set<PaneId>): EditOutcome? {
        panes.filter { OutcomeReports.drawnHere(editor.live.layout.content(it)) }
            .forEach { editor.report(requestId, it, PaneObservation.Appeared) }
        appPanes(editor, requestId, panes)
        return editor.awaitOutcome(requestId, timeoutMillis)
    }
}

/** Which pane contents appear as soon as the layout is drawn, because Autobahn draws them itself. Pure. */
object OutcomeReports {
    fun drawnHere(content: PaneContent?): Boolean = when (content) {
        is PaneContent.Tile, PaneContent.Empty -> true
        // Not running the app: Autobahn's own placeholder for it. Only an embedded pane waits for `:windows`.
        is PaneContent.App -> content.mode != HostingMode.EMBEDDED
        else -> false
    }
}
