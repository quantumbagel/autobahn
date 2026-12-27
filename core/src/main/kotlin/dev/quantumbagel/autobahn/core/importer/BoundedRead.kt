// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.importer

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Up to [limit] bytes of this stream, fewer only when the stream ends first, however short the individual reads are.
 * It does what `InputStream.readNBytes(limit)` does; that method is Java 11 and Android has it only from API 33, and
 * `:core` runs on Android 10.
 */
internal fun InputStream.readAtMost(limit: Int): ByteArray {
    require(limit >= 0) { "limit must not be negative, was $limit" }
    val out = ByteArrayOutputStream(minOf(limit, CHUNK))
    val chunk = ByteArray(minOf(limit, CHUNK).coerceAtLeast(1))
    while (out.size() < limit) {
        val n = read(chunk, 0, minOf(chunk.size, limit - out.size()))
        if (n < 0) break
        out.write(chunk, 0, n)
    }
    return out.toByteArray()
}

private const val CHUNK = 8192
