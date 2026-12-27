// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.drive.EditGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the result can take back by itself: the import's change to the layout on Home, and nothing done before or since. */
sealed interface LayoutUndo {
    /** The layout can go back while the revision [change] made is still the live one. */
    data class Offered(val change: HomeChange) : LayoutUndo

    data object Done : LayoutUndo

    /** Home has changed since, or the earlier layout is no longer kept. Nothing was taken back. */
    data object TooLate : LayoutUndo
}

/** Where an export or an import is. */
sealed interface ProfileStage {
    data object Idle : ProfileStage

    data object Working : ProfileStage

    /** Nothing changed; [reason] says why (the file, the driving policy, the editor). */
    data class Refused(val reason: String) : ProfileStage

    /** An Autobahn profile, previewed: nothing has changed yet. */
    data class ProfileReady(val preview: ProfilePreview, val fromBackup: Boolean = false) : ProfileStage

    /**
     * Applied. [done] names what was ([ProfilePreview.LIVE]: the layout on Home), [refused] what was not and why, [kept] the
     * person's own layouts they chose to keep. [toApprove]: automations were added, and none of them runs before it is
     * approved. [stopped]: it failed partway. [undo]: null when the layout on Home was left alone.
     */
    data class Applied(
        val done: List<String>, val refused: List<NotApplied>, val kept: List<String> = emptyList(),
        val toApprove: Boolean = false, val stopped: Boolean = false, val undo: LayoutUndo? = null,
    ) : ProfileStage {
        val complete: Boolean get() = refused.isEmpty() && !stopped
    }

    data object Exported : ProfileStage
}

data class ProfilesUi(val stage: ProfileStage = ProfileStage.Idle, val backupAvailable: Boolean = false)

/**
 * The Profiles page's state holder. Files come in and go out as bytes the page read or will write through the
 * system pickers (the user chooses them; no other app's data is read). Everything runs on [worker], where the editor
 * runs; nothing here starts on the launch path. An import is a detailed edit, so it is refused up front, with
 * `:vehicle`'s sentence, unless [gate] is open; the edit pipeline checks again for every step.
 */
class ProfilesController(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val service: ProfileService,
    private val gate: () -> EditGate,
) {
    private val mutable = MutableStateFlow(ProfilesUi())
    val state: StateFlow<ProfilesUi> = mutable.asStateFlow()

    /** Looks whether there is a backup to restore. What is being imported stays as it is. */
    fun refresh() {
        scope.launch(worker) { mutable.update { it.copy(backupAvailable = service.backupAvailable()) } }
    }

    /** The current profile as the file's bytes (written by the page to the document the person created). */
    suspend fun export(): ByteArray = withContext(worker) {
        ProfileCodec.encode(service.export()).toByteArray(Charsets.UTF_8)
    }

    fun exported() = mutable.update { it.copy(stage = ProfileStage.Exported) }

    fun openProfile(bytes: ByteArray) = run {
        when (val r = ProfileCodec.decode(bytes)) {
            is ProfileRead.Refused -> refuse(if (isSharedLayout(bytes)) SHARED_LAYOUT else r.reason)
            is ProfileRead.Ok -> stage(ProfileStage.ProfileReady(service.preview(r.profile)))
        }
    }

    fun openBackup() = run {
        when (val r = service.readBackup()) {
            is ProfileRead.Refused -> refuse(r.reason)
            is ProfileRead.Ok -> stage(ProfileStage.ProfileReady(service.preview(r.profile), fromBackup = true))
        }
    }

    /** The person confirmed the preview on screen. */
    fun confirm(replaceExisting: Boolean) {
        // What was previewed, read before the stage turns to Working.
        val previewed = state.value.stage
        run { apply(previewed, replaceExisting) }
    }

    private suspend fun apply(previewed: ProfileStage, replaceExisting: Boolean) {
        (gate() as? EditGate.Closed)?.let { return refuse(it.message) }
        if (previewed !is ProfileStage.ProfileReady) return stage(previewed)
        when (val r = service.apply(previewed.preview, replaceExisting || previewed.fromBackup)) {
            ApplyOutcome.NoSafetyCopy -> refuse(NO_SAFETY_COPY)
            is ApplyOutcome.Applied -> {
                val applied = ProfileStage.Applied(
                    done = listOfNotNull(ProfilePreview.LIVE.takeIf { r.home != null }) + r.screens + r.automations,
                    refused = r.refused, kept = r.kept, toApprove = r.automations.isNotEmpty(), stopped = r.stopped,
                    undo = r.home?.let { LayoutUndo.Offered(it) },
                )
                mutable.update { it.copy(stage = applied, backupAvailable = service.backupAvailable()) }
            }
        }
    }

    /** Takes back what the import did to the layout on Home, unless anything else changed there since. */
    fun undoLayout() {
        scope.launch(worker) {
            val applied = state.value.stage as? ProfileStage.Applied ?: return@launch
            val offered = applied.undo as? LayoutUndo.Offered ?: return@launch
            val now = applied.copy(undo = if (service.undoHome(offered.change)) LayoutUndo.Done else LayoutUndo.TooLate)
            mutable.update { if (it.stage == applied) it.copy(stage = now) else it }
        }
    }

    private fun isSharedLayout(bytes: ByteArray) =
        bytes.size <= LayoutFileCodec.MAX_BYTES && LayoutFileCodec.decode(bytes) is Parsed.Ok

    fun dismiss() = stage(ProfileStage.Idle)

    private fun stage(s: ProfileStage) = mutable.update { it.copy(stage = s) }

    private fun refuse(reason: String) = stage(ProfileStage.Refused(reason))

    private fun run(block: suspend () -> Unit) {
        stage(ProfileStage.Working)
        scope.launch(worker) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                refuse(NOT_READY)
            } catch (e: RuntimeException) {
                // The file is untrusted input: anything it makes a step fail with is a refusal, never a crash.
                refuse("Couldn't use that file.")
            }
        }
    }

    companion object {
        private const val SHARED_LAYOUT = "This is a shared layout, not a backup. Add it on the Layouts page."
        private const val NO_SAFETY_COPY =
            "Your current setup couldn't be saved first, so nothing was restored. Check free storage and try again."
        private const val NOT_READY = "Home isn't ready yet. Try again in a moment."
    }
}
