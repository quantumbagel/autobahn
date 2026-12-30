// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.dashboard.OutcomeWatcher
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.assistant.port.RailNavigator
import dev.quantumbagel.autobahn.assistant.port.Today
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.delay
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

/** The weekday where the phone is, from the injected clock and the phone's time zone. */
class ClockToday(private val clock: Clock, private val zone: () -> ZoneId = ZoneId::systemDefault) : Today {
    override fun weekday(): DayOfWeek = Instant.ofEpochMilli(clock.nowMillis()).atZone(zone()).dayOfWeek

    override fun minuteOfDay(): Int = Instant.ofEpochMilli(clock.nowMillis()).atZone(zone()).let { it.hour * 60 + it.minute }
}

/** The shell's Home and Back, supplied by the app. Both must return at once. */
class CallbackRailNavigator(private val onHome: () -> Unit, private val onBack: () -> Unit) : RailNavigator {
    override fun home() = onHome()

    override fun back() = onBack()
}

/**
 * Waits for the renderer to report a committed edit's panes to the editor ([ScreenEditor.report]): checks the outcome
 * every [pollMs] until it is no longer pending or [timeoutMs] passes, then returns it as it is. The app's renderer does
 * the reporting; this only waits. Runs on the editor's dispatcher (the editor is not thread-safe).
 */
class PollingOutcomeWatcher(private val timeoutMs: Long = 5_000, private val pollMs: Long = 100) : OutcomeWatcher {
    override suspend fun await(editor: ScreenEditor, requestId: String, panes: Set<PaneId>): EditOutcome? {
        var waited = 0L
        while (true) {
            val outcome = editor.outcome(requestId)
            if (outcome !is EditOutcome.Pending || waited >= timeoutMs) return outcome
            delay(pollMs)
            waited += pollMs
        }
    }
}

/**
 * Long-term preferences in one JSON file under the app's no-backup directory, in `:assistant`'s file format, written
 * with an fsync before the rename ([LongTermMemoryFile]). Only what the person chose to keep is in it; settings show
 * view, edit and forget.
 */
object PreferenceFiles {
    fun store(noBackupDir: File, files: StoreFiles = StoreFiles.SYSTEM): PreferenceStore =
        LongTermMemoryFile(File(noBackupDir, "assistant/preferences.json").toPath(), files)

    /** What the person calls somebody, and how often they reached them here. It never goes to a provider, so it isn't among those. */
    fun people(noBackupDir: File, files: StoreFiles = StoreFiles.SYSTEM): PreferenceStore =
        LongTermMemoryFile(File(noBackupDir, "assistant/people.json").toPath(), files)

    /** The ways through apps that worked, without anything the person said. They never go to a provider either. */
    fun ways(noBackupDir: File, files: StoreFiles = StoreFiles.SYSTEM): PreferenceStore =
        LongTermMemoryFile(File(noBackupDir, "assistant/ways.json").toPath(), files)
}
