// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What plays, for the edge: [port] read every [periodMs] on [io], and at once after a command, **only while an edge is
 * drawn** (a subscriber). Null until the first read. Without access to music it looks far less often: that is given in
 * Android's settings, and whoever comes back from there subscribes anew.
 */
class MediaFeed(
    private val port: MediaSessionsPort,
    scope: CoroutineScope,
    io: CoroutineDispatcher,
    private val periodMs: Long = 1_000,
) {
    private val nudges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    val state: StateFlow<MediaSnapshot?> = flow {
        while (true) {
            // A failed read must not leave the last app's cover or controls on screen.
            val snapshot = try {
                port.read()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            emit(snapshot)
            val noAccess = snapshot != null && snapshot.consent != MediaConsent.GRANTED
            withTimeoutOrNull(if (noAccess) periodMs * WITHOUT_ACCESS else periodMs) { nudges.first() }
        }
    }.flowOn(io).stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)

    /** Reads again now (after a play/pause/next). */
    fun refresh() {
        nudges.tryEmit(Unit)
    }

    private companion object {
        const val WITHOUT_ACCESS = 10
    }
}
