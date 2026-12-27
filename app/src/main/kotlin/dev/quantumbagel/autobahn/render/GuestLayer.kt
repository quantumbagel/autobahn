// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layoutId
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.guest.GuestOverlay
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.WorkspaceFrame

/**
 * The temporary app over the windows, as children of the surface's own layout. Its room is what a hosted app in a window
 * has ([RenderModelMapper.guestRoom]), whatever the windows show now: revealing the rail or changing a tile never resizes
 * its display, which can restart Android tasks during a gesture.
 */
@Composable
internal fun GuestLayer(frame: WorkspaceFrame, model: SurfaceModel, mapper: RenderModelMapper) {
    val guests = frame.workspace.guests
    val guest by guests.state.collectAsState()
    val immersive = frame.fullscreenGuest
    val full = guest?.let { it.hosted && it.expanded } == true
    val room = remember(model, mapper, guest?.packageName, full, immersive) {
        mapper.guestRoom(model.document, model.profile, guest?.packageName, full, immersive)
    }
    // The windows reach closer to the rail than an app's room does, and an app may be inset in it. Nothing of them may
    // be seen or touched there while the app is up.
    val up = guest?.takeIf { it.stage != Stage.HIDDEN && guests.available(frame.workspace.car) && guests.canShow(it) }
    val under = if (immersive) RectDp(0.0, 0.0, model.widthDp, model.heightDp) else model.content
    if (up != null && full) {
        Box(Modifier.layoutId(under).background(LocalPalette.current.background.toColor()).pointerInput(Unit) {})
    } else if (up != null) {
        under.beyond(room)?.let { strip ->
            Box(
                Modifier.layoutId(strip).background(Color.Black.copy(alpha = Dash.SCRIM_ALPHA))
                    .pointerInput(up) { detectTapGestures { guests.close(up) } },
            )
        }
    }
    Box(Modifier.layoutId(room)) { GuestOverlay(guests, onCar = frame.workspace.car) }
}

/** The strip along one side of this area that [inner] leaves free, or null. */
internal fun RectDp.beyond(inner: RectDp): RectDp? = when {
    inner.x - x > 0.01 -> RectDp(x, y, inner.x - x, height)
    right - inner.right > 0.01 -> RectDp(inner.right, y, right - inner.right, height)
    inner.y - y > 0.01 -> RectDp(x, y, width, inner.y - y)
    bottom - inner.bottom > 0.01 -> RectDp(x, inner.bottom, width, bottom - inner.bottom)
    else -> null
}
