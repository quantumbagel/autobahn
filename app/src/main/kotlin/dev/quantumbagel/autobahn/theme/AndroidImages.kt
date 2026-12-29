// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.theme

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.scale
import dev.quantumbagel.autobahn.render.DashboardImages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * [DashboardImages] from this phone: the picked wallpaper from [store] (decoded once and kept while it is the one in
 * use) and pinned apps' launcher icons through `PackageManager` (cached by package; only apps visible to Autobahn
 * through its launcher `<queries>` resolve, the rest draw a monogram).
 */
class AndroidImages(private val context: Context, storeOf: () -> WallpaperStore) : DashboardImages {
    private val store by lazy(storeOf)

    private val icons = ConcurrentHashMap<String, ImageBitmap>()

    @Volatile
    private var picture: Pair<String, ImageBitmap>? = null

    override suspend fun wallpaper(name: String): ImageBitmap? = withContext(Dispatchers.IO) {
        picture?.takeIf { it.first == name }?.second ?: run {
            val path = store.path(name) ?: return@run null
            BitmapFactory.decodeFile(path.toString())?.asImageBitmap()?.also { picture = name to it }
        }
    }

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

    /**
     * Copies the picture at [uri] (from the system photo picker) into app-private storage: decoded at a reduced size,
     * scaled so its longer side is at most [WallpaperStore.MAX_SIDE], and saved as a JPEG of at most
     * [WallpaperStore.MAX_BYTES]. Returns the name to put in the document. The picked file itself is only read. Every
     * failure is an [IOException] (a picker grant that was revoked included), and the decoded pictures are recycled.
     */
    suspend fun importWallpaper(uri: Uri): String = withContext(Dispatchers.IO) {
        try {
            copyPicture(uri)
        } catch (e: SecurityException) {
            throw IOException("Autobahn may no longer read that picture", e)
        }
    }

    private fun copyPicture(uri: Uri): String {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw IOException("the picture could not be opened")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("that file is not a picture Autobahn can read")
        val options = BitmapFactory.Options().apply {
            inSampleSize = WallpaperScaling.sampleSize(bounds.outWidth, bounds.outHeight)
        }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("that file is not a picture Autobahn can read")
        val (w, h) = WallpaperScaling.target(decoded.width, decoded.height)
        val scaled = if (w == decoded.width && h == decoded.height) decoded else decoded.scale(w, h)
        var quality = 85
        var bytes: ByteArray
        try {
            do {
                bytes = ByteArrayOutputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    out.toByteArray()
                }
                quality -= 10
            } while (bytes.size > WallpaperStore.MAX_BYTES && quality >= 45)
        } finally {
            // Up to a 1920 px picture each: released now, not whenever the collector runs.
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
        return store.put(bytes)
    }

    private companion object {
        const val ICON_PX = 128
    }
}
