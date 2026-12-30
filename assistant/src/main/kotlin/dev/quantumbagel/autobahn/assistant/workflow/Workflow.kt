// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.workflow

import kotlinx.serialization.Serializable

/** Deliberately not provider tool calls. No pane/node ids, user input, approvals or model instructions. */
@Serializable
enum class WorkflowOp { PLACE, REPLACE, SWAP, RESIZE, CLOSE, FULLSCREEN, RESTORE, SCREEN, TYPE, SEARCH }

/**
 * target and other are app:<package>, or tile:<id> in one from before 2026-12-29 (SCREEN instead takes a saved layout name; RESTORE takes none).
 * PLACE optionally takes a neighbour and a side in option. REPLACE and SWAP require other. RESIZE takes bigger/smaller.
 * TYPE names only the app; replay must find a single editable field and take new text from the current request.
 * SEARCH additionally submits in a verified search field and may first open the app's search (option = open).
 */
@Serializable
data class WorkflowStep(
    val op: WorkflowOp,
    val target: String = "",
    val other: String = "",
    val option: String = "",
)

@Serializable
data class Workflow(val name: String, val steps: List<WorkflowStep>) {
    val needsText: Boolean get() = steps.any { it.op == WorkflowOp.TYPE || it.op == WorkflowOp.SEARCH }
}

interface WorkflowStore {
    fun load(): List<Workflow>
    fun save(entries: List<Workflow>)
}
