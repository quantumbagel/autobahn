// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.prefs

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.AtomicFile
import androidx.core.util.tryWrite
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

internal class SavedCarProfile(val name: String? = null, val photo: CarPhoto? = null)

// Keep the encoded copy so renaming a car never compresses its photo again.
internal class CarPhoto(val bitmap: Bitmap, val webp: ByteArray)

/** The phone's own name and picture. Neither changes how we recognise the car or what goes into a report. */
internal object CarProfileStore {
    private const val MAX_INPUT = 24 * 1024 * 1024
    private const val LONG_EDGE = 1400

    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    // A car key can include slashes and comes from the car. Never use it as a path.
    private fun file(context: Context, key: String): AtomicFile {
        val id = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).toHexString()
        return AtomicFile(File(context.noBackupFilesDir, "car-profiles/$id"))
    }

    @Synchronized
    fun read(context: Context, key: String): SavedCarProfile = runCatching {
        val file = file(context, key)
        if (!file.baseFile.exists()) return SavedCarProfile()
        DataInputStream(file.openRead()).use { input ->
            val name = input.readUTF().ifEmpty { null }
            val bytes = input.readNBytes(MAX_INPUT + 1)
            val photo = if (bytes.isEmpty()) null else runCatching { CarPhoto(decode(bytes), bytes) }.getOrNull()
            SavedCarProfile(name, photo)
        }
    }.getOrElse { SavedCarProfile() }

    /** One atomic write for both edits. The name is followed by the optional WebP, without the source's metadata. */
    @Synchronized
    fun save(context: Context, key: String, profile: SavedCarProfile): Boolean = runCatching {
        val file = file(context, key)
        if (profile.name == null && profile.photo == null) {
            file.delete()
            check(!file.baseFile.exists())
        } else {
            file.tryWrite { output ->
                DataOutputStream(output).writeUTF(profile.name.orEmpty())
                profile.photo?.let { output.write(it.webp) }
            }
        }
        revision.value++
        true
    }.getOrDefault(false)

    /** Only the selected image is read. We keep neither the URI nor permission to reopen it. */
    fun importPhoto(resolver: ContentResolver, uri: Uri): CarPhoto? = runCatching {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        val bytes = requireNotNull(resolver.openInputStream(uri)).use { it.readNBytes(MAX_INPUT + 1) }
        val bitmap = decode(bytes)
        val output = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 92, output))
        CarPhoto(bitmap, output.toByteArray())
    }.getOrNull()

    private fun decode(bytes: ByteArray): Bitmap {
        require(bytes.size in 1..MAX_INPUT)
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            // Bound very long, narrow images as well as the total pixel count before the codec allocates.
            require(width in 1..32_768 && height in 1..32_768 && width.toLong() * height <= 100_000_000)
            val edge = maxOf(width, height)
            if (edge > LONG_EDGE) {
                val scale = LONG_EDGE.toDouble() / edge
                decoder.setTargetSize(maxOf(1, (width * scale).roundToInt()), maxOf(1, (height * scale).roundToInt()))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
    }
}

internal fun forgetCarProfile(context: Context, key: String) {
    CarProfileStore.save(context, key, SavedCarProfile())
}
