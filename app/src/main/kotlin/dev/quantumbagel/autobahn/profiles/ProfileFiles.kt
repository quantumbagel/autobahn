// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import android.content.ContentResolver
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * The Profiles page's document I/O, on the documents the person picked or created through the system pickers (the
 * page's `OpenDocument` and `CreateDocument` callbacks call these with the picker's `Uri`). Call off the main thread.
 */
object ProfileFiles {
    /** Reads at most one byte more than [max], so an oversized file is recognised without reading it all. */
    fun readCapped(resolver: ContentResolver, uri: Uri, max: Int): ByteArray? =
        resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (out.size() <= max) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }

    /** Writes [bytes] to the document, replacing what it held. */
    fun write(resolver: ContentResolver, uri: Uri, bytes: ByteArray) {
        resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
            ?: throw IOException("the document could not be opened")
    }
}
