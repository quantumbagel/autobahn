// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.ui.graphics.ImageBitmap

/** Apps' icons: loaded on demand, off the main thread, and they may be absent. Hosts without them (tests) use [NONE]. */
interface DashboardImages {
    /** [packageName]'s launcher icon, or null (not installed or not visible to Autobahn). */
    suspend fun appIcon(packageName: String): ImageBitmap?

    /** [appIcon] if it was loaded before, without waiting. */
    fun readyIcon(packageName: String): ImageBitmap? = null

    companion object {
        val NONE: DashboardImages = object : DashboardImages {
            override suspend fun appIcon(packageName: String): ImageBitmap? = null
        }
    }
}
