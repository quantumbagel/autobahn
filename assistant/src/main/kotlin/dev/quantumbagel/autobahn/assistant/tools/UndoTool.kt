// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.dashboard.ModeSwitch
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlayerAnswer
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.tool.ChangeAware
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * "Undo that": takes back everything the person's last request changed, in one step, however many tools it took and on
 * whichever display that was, also when "undo" is said on another one. A second "undo" takes back the request before it.
 * The layout, rail and theme return to how they were before it, a renamed layout gets its name back, and playback the
 * request started, stopped or skipped is put back. What cannot be taken back (something done in an app, a route handed
 * over, a saved or deleted layout, a car display that is gone) is named, never passed over.
 *
 * When a layout was changed by hand since, only the last change on that display is undone, whoever made it, as the
 * on-screen Undo does: going back further would silently take the person's own change with it.
 */
class LayoutUndoTool(
    host: DashboardHost,
    log: LayoutRecoveryLog,
    private val media: MediaCatalogPort? = null,
    private val player: PlayerPort? = null,
) : LayoutTool(host, log), ChangeAware {
    override val name = "layout_undo"
    override val plain = PlainWords("The change is undone.", "undoing the change")
    override val laterStepsNeedIt = true
    override val description =
        "Undo what the person's last request changed, all of it in one step: windows, buttons, theme, a layout's name and playback, on every display it changed. Call it once for \"undo that\"; it says what could not be undone."
    override val params = listOf(baseRevisionParam)

    /** What a request changed on one display. [before] is the revision it started from, [after] the screen when it was done. */
    private class Changed(val editor: ScreenEditor, val display: String?) {
        var before: Long? = null
        var last: Long? = null
        var after: ScreenDocument? = null

        /** The screen itself changed, not only what a layout is called or that it is saved. */
        var screen = false

        /** How many of the editor's own Undo steps it made. A name is none. */
        var steps = 0

        /** Day or night as it was, and how to put it back where that is no edit of this display's layout. */
        var mode: ThemeMode? = null
        var modeSwitch: ModeSwitch? = null
    }

    private class Request(val turn: Long) {
        val displays = LinkedHashMap<ScreenEditor, Changed>()

        /** Saved layouts are the same on all displays, so a name is given back once. */
        val renames = ArrayList<Pair<String, String>>()

        /** By app; null is the player the person's playback keys are for. */
        val playback = ArrayList<Pair<String?, MediaAction>>()
        val stays = LinkedHashSet<String>()

        /** What there is to say about it names a saved layout. */
        var named = false
    }

    private val requests = ArrayDeque<Request>()

    /** The revision each editor was left at by a restore, which its own Undo would take back again. */
    private val restored = LinkedHashMap<ScreenEditor, Long>()

    override fun onChanged(turn: Long, result: ToolResult) {
        if (result.tool == name) return
        val request = requests.lastOrNull()?.takeIf { it.turn == turn } ?: Request(turn).also {
            requests += it
            if (requests.size > MOST_REQUESTS) requests.removeFirst()
        }
        val from = result.number("previous_revision")
        val to = result.number("revision")
        val switched = result.text(ThemeTool.PREVIOUS_MODE)?.takeIf { result.tool == "theme_set" }
            ?.let { was -> host.modeSwitch()?.let { switch -> ThemeMode.valueOf(was.uppercase()) to switch } }
        if ((from != null && to != null) || switched != null) {
            val editor = host.editor
            val changed = request.displays.getOrPut(editor) { Changed(editor, host.display()) }
            if (switched != null && changed.mode == null) {
                changed.mode = switched.first
                changed.modeSwitch = switched.second
            }
            if (result.tool in NAMING) request.named = true
            when (result.tool) {
                // A name is not part of the screen, so it has an undo of its own.
                "screen_rename" -> request.renames += result.text("from").orEmpty() to result.text("to").orEmpty()
                "screen_save" -> request.stays +=
                    if (ScreenSaveTool.REPLACED in result.facts) "What \"${result.text("name")}\" was before can't come back."
                    else "The saved layout \"${result.text("name")}\" stays. You can ask me to delete it."
                "screen_delete" -> request.stays += "The deleted layout \"${result.text("name")}\" can't come back."
                else -> if (switched == null) changed.screen = true
            }
            if (from != null && to != null) {
                if (result.tool != "screen_rename" && result.tool != "screen_delete") changed.steps++
                // Changed by hand in the middle of it: only what came after that is this request's.
                if (changed.before == null || changed.last != from) {
                    changed.before = from
                    changed.steps = minOf(changed.steps, 1)
                }
                changed.last = to
            }
            changed.after = editor.live
            return
        }
        if (result.tool != "media_control" || !playback(request, result)) request.stays += when (result.tool) {
            "app_action" -> "What was done in the app stays."
            "navigate" -> "The navigation app already has the destination."
            "media_control" -> MUSIC_STAYS
            "remember_preference" -> "What you asked me to remember stays."
            "forget_preference" -> "What you asked me to forget doesn't come back."
            else -> if (result.tool.startsWith("automation_")) "The automation stays as it is." else "Something else stays as it is."
        }
    }

    /** Notes how to put playback back. False when nothing would. */
    private fun playback(request: Request, result: ToolResult): Boolean {
        val before = ((result.facts["playback_before"] as? JsonObject)?.get("status") as? JsonPrimitive)?.content
        val back = when (result.text("action")) {
            "play" -> MediaAction.PAUSE.takeIf { before == "paused" || before == "stopped" || before == "none" }
            "pause" -> MediaAction.PLAY.takeIf { before == "playing" }
            "next" -> MediaAction.PREVIOUS
            "previous" -> MediaAction.NEXT
            else -> null
        } ?: return false
        request.playback += result.text("app") to back
        return true
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val request = requests.lastOrNull() ?: return if (restored[host.editor] == host.editor.live.revision) {
            ctx.result(this, ResultStatus.REJECTED, "There's nothing more to undo.")
        } else edit(ctx, args, EditOp.Undo, done = LAST_UNDONE)
        val (here, gone) = request.displays.values.partition { host.isOpen(it.editor) }
        here.firstOrNull { !same(it) }?.let { other ->
            return edit(
                ctx, NOTHING, EditOp.Undo, done = "Your layout was changed since then, so only that last change is undone",
                editor = other.editor, display = nameOf(other),
            )
        }
        val done = ArrayList<String>()
        val stays = ArrayList(request.stays)
        gone.forEach { stays += "What changed on ${it.display ?: "the other display"} stays: it isn't connected." }
        var result: ToolResult? = null
        // Names first: the screen before this request may belong to a layout under its old name.
        val any = here.firstOrNull()?.editor ?: host.editor
        for ((i, names) in request.renames.asReversed().withIndex()) {
            val (from, to) = names
            val renamed = edit(ctx, NOTHING, EditOp.RenameScreen(to, from), id = "${ctx.requestId}-name-$i", editor = any, display = null)
            if (renamed.status == ResultStatus.REJECTED) stays += "\"$to\" keeps its name." else done += "\"$from\" has its name back."
            result = renamed
        }
        for (changed in here) {
            val mode = changed.mode
            // Before the layout: restoring that would otherwise choose a theme anew, for the other display too.
            val themed = mode != null && changed.editor.live.theme.mode != mode
            if (themed) modeBack(ctx, changed, mode!!)?.let { stays += it }
            if (changed.screen) {
                val back = screenBefore(ctx, changed)
                if (back.status == ResultStatus.REJECTED) return back
                if (result?.status != ResultStatus.PARTIAL) result = back
            }
            if (changed.screen || themed) done += "Your layout is back as it was${nameOf(changed)?.let { " on $it" }.orEmpty()}."
        }
        for ((app, action) in request.playback.asReversed()) {
            if (playbackBack(ctx, app, action)) done += "Playback is back." else stays += MUSIC_STAYS
        }
        requests.removeLast()
        val words = (done + stays).distinct().joinToString(" ")
        val status = when {
            done.isEmpty() -> ResultStatus.REJECTED
            stays.isNotEmpty() || result?.status == ResultStatus.PARTIAL -> ResultStatus.PARTIAL
            else -> ResultStatus.OK
        }
        val text = when {
            done.isEmpty() -> "That can't be undone. $words"
            result?.status == ResultStatus.PARTIAL -> "$words ${result.message}"
            else -> words
        }
        val outsideWords = request.named || result?.outsideWords == true
        return result?.copy(status = status, message = text, outsideWords = outsideWords)
            ?: ctx.result(this, status, text, outsideWords = outsideWords)
    }

    /** The display still shows what the request left there. A theme that is another display's does not count. */
    private fun same(changed: Changed): Boolean {
        val after = changed.after ?: return true
        val now = changed.editor.live
        return now.sameContentAs(if (changed.editor.ownsTheme) after else after.copy(theme = now.theme))
    }

    /** A display that had no name while it was the only one is named once there are two. */
    private fun nameOf(changed: Changed): String? =
        if (host.display() == null) null else if (changed.editor === host.editor) host.display() else changed.display ?: "the other display"

    /** Null when it is so again, else what to say. */
    private fun modeBack(ctx: ToolContext, changed: Changed, mode: ThemeMode): String? {
        val refused = try {
            changed.modeSwitch?.invoke(mode, "${ctx.requestId}-theme")
        } catch (e: IllegalStateException) {
            return THEME_STAYS
        }
        return if (refused == null) null else THEME_STAYS
    }

    private suspend fun playbackBack(ctx: ToolContext, app: String?, action: MediaAction): Boolean =
        if (app == null) player?.perform(action) == PlayerAnswer.Sent
        else media?.takeIf { ctx.permissions.controlGranted(app) }?.control(app, action, null) == MediaControlResponse.Sent

    /**
     * The editor's own Undo, as often as the request changed the screen: the next Undo, by voice or on the screen, then
     * goes on back from there. Where that does not lead to the screen before it (unsaved changes, more steps than are
     * kept, a theme that went back on its own), that revision is restored by its number.
     */
    private suspend fun screenBefore(ctx: ToolContext, changed: Changed): ToolResult {
        val editor = changed.editor
        val display = nameOf(changed)
        val before = changed.before!!
        val wanted = log.screen(editor, before)
        fun reached() = wanted == null || editor.live.sameContentAs(if (editor.ownsTheme) wanted else wanted.copy(theme = editor.live.theme))
        if (changed.mode == null || !editor.ownsTheme) {
            for (i in 1 until changed.steps) {
                val undone = editor.submit(EditRequest("${ctx.requestId}-$i", EditSource.VOICE, editor.live.revision, EditOp.Undo))
                if (undone is EditResult.Rejected) break
            }
            val last = edit(ctx, NOTHING, EditOp.Undo, editor = editor, display = display)
            if (last.status != ResultStatus.REJECTED && reached()) return last
        }
        return edit(ctx, NOTHING, EditOp.RestoreRevision(before), id = "${ctx.requestId}-back", editor = editor, display = display)
            .also {
                restored.keys.removeAll { e -> !host.isOpen(e) }
                restored[editor] = editor.live.revision
            }
    }

    private fun ToolResult.text(fact: String): String? = (facts[fact] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun ToolResult.number(fact: String): Long? = (facts[fact] as? JsonPrimitive)?.content?.toLongOrNull()

    private companion object {
        const val MOST_REQUESTS = 20
        val NAMING = setOf("screen_rename", "screen_save", "screen_delete")
        const val LAST_UNDONE = "The last change to your layout is undone"
        const val MUSIC_STAYS = "The music doesn't go back to what it was."
        const val THEME_STAYS = "The theme stays as it is."

        /** Each step works on what the one before it left, not on the revision the call was made for. */
        val NOTHING = ToolArgs(JsonObject(emptyMap()), emptyMap())
    }
}
