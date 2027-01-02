// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** The windows of a set as its picture shows them. While something is held over it they stand as they would then. Main thread. */
@Stable
internal class Plate(private val glides: Glides) {
    val poses = mutableStateMapOf<PaneId, WindowPose>()
    val ids: List<PaneId> get() = poses.keys.sortedBy { it.value }

    fun settle(places: Map<PaneId, RectDp>, animate: Boolean) {
        poses.keys.toList().filter { it !in places }.forEach(poses::remove)
        for ((id, r) in places) {
            val known = poses[id]
            when {
                known == null -> poses[id] = WindowPose(glides, if (animate) r.shrunk() else r).also { if (animate) it.to(r) }
                !animate -> known.set(r)
                !known.target.approximately(r, 0.01) -> known.to(r)
            }
        }
    }

    private fun RectDp.shrunk() = RectDp(x + width * 0.08, y + height * 0.08, width * 0.84, height * 0.84)
}

/**
 * What each app of one display looked like when it was last seen, for the sets seen from afar and for the moment before an app that comes
 * back shows itself. It outlives the desk, which goes while Settings is open, so [locked] and [open] are kept up from outside it. In memory
 * only, never written anywhere, and gone with the app. An app that protects its screen has none. Main thread.
 */
@Stable
internal class Pictures {
    class Picture(val image: ImageBitmap, val width: Double, val height: Double) {
        fun fits(bounds: RectDp) = kotlin.math.abs(width - bounds.width) < 1 && kotlin.math.abs(height - bounds.height) < 1
    }

    private val taken = mutableStateMapOf<PaneId, Picture>()
    // An app can be narrow in one set and wide in the next. Keep one other size for a few
    // shared apps so switching back doesn't magnify a narrow crop to fill the display.
    private var other by mutableStateOf(emptyList<Pair<PaneId, Picture>>())
    private val requests = mutableMapOf<PaneId, Any>()

    private var conserve by mutableStateOf(false)
    var limited: Boolean
        get() = conserve
        set(value) {
            conserve = value
            if (value) clear()
        }

    /** While the phone is locked its apps can't be seen, and neither can what they looked like. */
    var locked = false
        set(value) {
            field = value
            if (value) clear()
        }

    /** The apps that are open and may be seen, by their windows. A window that another app has now is a new one. */
    var open: Map<PaneId, String> = emptyMap()
        set(value) {
            fun gone(id: PaneId) = value[id] == null || value[id] != field[id]
            taken.keys.filter(::gone).forEach(taken::remove)
            requests.keys.removeAll(::gone)
            other = other.filterNot { gone(it.first) }
            field = value
        }

    operator fun get(id: PaneId): Picture? = taken[id]

    operator fun get(id: PaneId, bounds: RectDp): Picture? {
        val latest = taken[id] ?: return null
        if (latest.fits(bounds)) return latest
        return other.firstOrNull { it.first == id && it.second.fits(bounds) }?.second ?: latest
    }

    fun clear() {
        requests.clear()
        taken.clear()
        other = emptyList()
    }

    suspend fun take(views: Map<PaneId, AppPaneController>, places: Map<PaneId, RectDp>, shared: Set<PaneId>) = coroutineScope {
        if (locked || limited) return@coroutineScope
        other = other.filter { it.first in shared }
        views.toMap().map { (id, view) ->
            async {
                val at = places[id] ?: return@async
                if (id !in open || locked || limited) return@async
                val request = Any()
                requests[id] = request
                try {
                    val image = view.picture(LONGEST_PX) ?: return@async
                    if (requests[id] !== request) return@async
                    val last = taken[id]
                    if (id in shared && last != null && !last.fits(at)) {
                        other = (listOf(id to last) + other.filterNot { it.first == id }).take(MAX_OTHER)
                    }
                    taken[id] = Picture(image.asImageBitmap(), at.width, at.height)
                } finally {
                    if (requests[id] === request) requests.remove(id)
                }
            }
        }.awaitAll()
    }

    private companion object {
        const val LONGEST_PX = 900
        const val MAX_OTHER = 4
    }
}
