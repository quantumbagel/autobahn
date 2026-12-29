// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import dev.quantumbagel.autobahn.render.DashboardImages
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Apps' launcher icons through `PackageManager`, cached by package. Only apps visible to Autobahn through its launcher `<queries>`
 * resolve; the rest draw a monogram.
 */
class AndroidImages(private val context: Context) : DashboardImages {
    private val icons = ConcurrentHashMap<String, ImageBitmap>()

    override suspend fun appIcon(packageName: String): ImageBitmap? = withContext(Dispatchers.IO) {
        icons[packageName] ?: try {
            context.packageManager.getApplicationIcon(packageName).toBitmap(ICON_PX, ICON_PX).asImageBitmap()
                .also { icons[packageName] = it }
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    override fun readyIcon(packageName: String): ImageBitmap? = icons[packageName]

    /** [packageName] may have another icon now; null forgets them all. */
    fun forgetIcon(packageName: String?) {
        if (packageName == null) icons.clear() else icons.remove(packageName)
    }

    private companion object {
        const val ICON_PX = 128
    }
}
