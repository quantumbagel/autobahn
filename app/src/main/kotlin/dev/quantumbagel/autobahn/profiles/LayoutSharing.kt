// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.home.LaunchableApp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which apps on this device are for maps or music. Asked off the main thread. */
interface AppKinds {
    fun kindOf(packageName: String): AppKind?

    /** The apps of [kind], the person's usual one first. */
    fun apps(kind: AppKind): List<LaunchableApp>
}

/** An app of a shared layout that is not installed here, and the similar one that takes its window ([instead]), if any. */
data class SharedAppNote(val label: String, val instead: String?)

/** A shared layout as it will be added: under [name], which nothing here has yet, with [layout]'s apps being this device's. */
data class SharedLayout(val name: String, val layout: ScreenLayout, val notes: List<SharedAppNote>)

sealed interface SharedStage {
    data object Idle : SharedStage

    /** Nothing was added; [reason] says why. */
    data class Refused(val reason: String) : SharedStage

    /** To look at. Nothing has changed yet. */
    data class Ready(val shared: SharedLayout) : SharedStage

    data class Added(val name: String) : SharedStage
}

/** A file to hand over. */
class SharedFile(val fileName: String, val bytes: ByteArray)

/**
 * One saved layout to and from another person ([LayoutFile]). Adding goes through the editor like any import and never
 * touches what is on screen or a layout that is already saved. Everything runs on [worker], where the editor runs.
 */
class LayoutSharing(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val editor: () -> ScreenEditor?,
    private val registry: TileRegistry,
    private val installed: InstalledApps,
    private val kinds: AppKinds,
    private val newRequestId: () -> String,
) {
    private val mutable = MutableStateFlow<SharedStage>(SharedStage.Idle)
    val stage: StateFlow<SharedStage> = mutable.asStateFlow()

    private val mutableArrived = MutableStateFlow(false)

    /** True from when a file came in from another app until its preview is in sight ([seen]). */
    val arrived: StateFlow<Boolean> = mutableArrived.asStateFlow()

    fun seen() {
        mutableArrived.value = false
    }

    /** The saved layout [name] as a file, or null when there is none. */
    suspend fun export(name: String): SharedFile? = withContext(worker) {
        val saved = editor()?.namedScreenLayouts?.firstOrNull { ScreenNames.same(it.name, name) } ?: return@withContext null
        val plain = LayoutFileCodec.plain(saved.layout)
        val layout = plain.copy(panes = plain.panes.map { pane ->
            val tile = pane.content as? PaneContent.Tile ?: return@map pane
            // Only settings the tile itself declares: whatever else is in a config is not for others.
            val declared = registry[tile.tileId]?.defaultConfig.orEmpty().keys
            pane.copy(content = tile.copy(config = tile.config.filterKeys { it in declared }))
        })
        val packages = layout.panes.mapNotNull { (it.content as? PaneContent.App)?.packageName }
        val known = packages.mapNotNull { pkg -> kinds.kindOf(pkg)?.let { pkg to it } }.toMap()
        SharedFile(
            "${ProfileCodec.fileNamePart(saved.name)}.autobahn.json",
            LayoutFileCodec.encode(LayoutFile(name = saved.name, layout = layout, kinds = known)),
        )
    }

    /** [bytes]: the file's, or null when it could not be read. [fromOutside]: another app sent it. */
    fun open(bytes: ByteArray?, fromOutside: Boolean = false) = run {
        when (val file = if (bytes == null) Parsed.Invalid(UNREADABLE) else LayoutFileCodec.decode(bytes)) {
            is Parsed.Invalid -> mutable.value = SharedStage.Refused(file.reason)
            is Parsed.Ok -> mutable.value = SharedStage.Ready(here(file.value))
        }
        if (fromOutside) mutableArrived.value = true
    }

    /** The person looked at the preview and wants it. */
    fun add() = run {
        val shared = (mutable.value as? SharedStage.Ready)?.shared ?: return@run
        val e = editor() ?: return@run
        val op = EditOp.PutNamedScreen(free(shared.name, e), shared.layout)
        mutable.value = when (val r = e.submit(EditRequest(newRequestId(), EditSource.IMPORT, e.live.revision, op))) {
            is EditResult.Committed -> SharedStage.Added(op.name)
            is EditResult.Rejected -> SharedStage.Refused(r.reason)
        }
    }

    fun dismiss() {
        mutable.value = SharedStage.Idle
    }

    private fun here(file: LayoutFile): SharedLayout {
        val e = checkNotNull(editor()) { "Home has not opened its layouts yet" }
        val notes = mutableListOf<SharedAppNote>()
        val used = file.layout.panes.mapNotNull { (it.content as? PaneContent.App)?.packageName }.toMutableSet()
        val panes = file.layout.panes.map { pane ->
            val app = pane.content as? PaneContent.App ?: return@map pane
            if (installed.isInstalled(app.packageName)) return@map pane
            // An app can be in one window only, so one that the layout has already is no substitute.
            val instead = file.kinds[app.packageName]?.let(kinds::apps)?.firstOrNull { it.packageName !in used }
            notes += SharedAppNote(app.label ?: app.packageName, instead?.label)
            if (instead == null) return@map pane
            used += instead.packageName
            pane.copy(content = app.copy(packageName = instead.packageName, label = instead.label))
        }
        return SharedLayout(free(file.name, e), file.layout.copy(panes = panes), notes)
    }

    /** [name], or the next number of it: a shared layout never replaces one of the person's own. */
    private fun free(name: String, e: ScreenEditor): String =
        ScreenNames.automatic(listOf(name), e.namedScreens, and = "", comma = "", fallback = name)

    private fun run(block: () -> Unit) {
        scope.launch(worker) {
            try {
                block()
            } catch (e: RuntimeException) {
                // The file is a stranger's: whatever it makes a step fail with is a refusal, never a crash.
                mutable.value = SharedStage.Refused(UNREADABLE)
            }
        }
    }

    private companion object {
        const val UNREADABLE = "Couldn't read that file. Try again, or ask for a new copy."
    }
}
