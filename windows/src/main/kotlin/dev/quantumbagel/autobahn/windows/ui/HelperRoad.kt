// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import dev.quantumbagel.autobahn.windows.R
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuState
import dev.quantumbagel.autobahn.windows.shizuku.StartFailure

/** How far along a stop on the way to the helper is. */
enum class StopProgress { DONE, NOW, LATER }

/** One stop on the way to the helper. The line goes on from it unless it is the [last]. */
data class HelperStop(val number: Int, @get:StringRes val title: Int, val progress: StopProgress, val last: Boolean)

/** Draws a stop with what belongs to it, as the host's own pages do. */
typealias StopDrawing = @Composable (stop: HelperStop, content: @Composable ColumnScope.() -> Unit) -> Unit

/** What has to be there before the helper runs, in this order. */
internal enum class Milestone { SHIZUKU, RUNNING, ALLOWED, HELPER }

/** The stops of the App windows page. Pure. */
internal object HelperRoad {
    /** What is missing now. Everything before it is there, as far as Shizuku itself says so. Null: not looked at yet. */
    fun next(state: ShizukuState): Milestone? = when (state) {
        ShizukuState.Checking -> null
        ShizukuState.NotInstalled, ShizukuState.TooOld -> Milestone.SHIZUKU
        ShizukuState.NotRunning, ShizukuState.RunsAsRoot, is ShizukuState.OtherIdentity -> Milestone.RUNNING
        ShizukuState.NeedsPermission, is ShizukuState.Denied -> Milestone.ALLOWED
        ShizukuState.Ready, ShizukuState.Starting, ShizukuState.Started -> Milestone.HELPER
        is ShizukuState.Failed -> when (state.failure) {
            StartFailure.ShizukuStopped, is StartFailure.NoAnswer -> Milestone.RUNNING
            else -> Milestone.HELPER
        }
    }

    /**
     * The first time all three stops. [again]: the helper ran here before, so Shizuku is there and allowed, and only starting it is left.
     * Where that turns out to be wrong, it is the whole way again.
     */
    fun stops(state: ShizukuState, again: Boolean): List<Pair<Milestone, HelperStop>> {
        val next = next(state)
        val short = again && next != Milestone.SHIZUKU && next != Milestone.ALLOWED
        val way = if (short) listOf(Milestone.RUNNING to R.string.windows_stop_start_again, Milestone.HELPER to R.string.windows_stop_back)
        else listOf(
            Milestone.SHIZUKU to R.string.windows_stop_get, Milestone.RUNNING to R.string.windows_stop_start, Milestone.ALLOWED to R.string.windows_stop_allow,
        )
        return way.mapIndexed { i, (place, title) ->
            val progress = when {
                next == null || place > next -> StopProgress.LATER
                place == next -> StopProgress.NOW
                else -> StopProgress.DONE
            }
            place to HelperStop(i + 1, title, progress, last = i == way.lastIndex)
        }
    }
}
