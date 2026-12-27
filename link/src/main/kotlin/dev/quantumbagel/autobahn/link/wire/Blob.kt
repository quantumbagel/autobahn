// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.wire

/** Immutable bytes with value equality, so messages holding bytes can be data classes. */
class Blob(bytes: ByteArray) {
    private val data = bytes.copyOf()

    val size: Int get() = data.size

    fun toByteArray(): ByteArray = data.copyOf()

    override fun equals(other: Any?): Boolean = other is Blob && data.contentEquals(other.data)

    override fun hashCode(): Int = data.contentHashCode()

    override fun toString(): String = "Blob(${data.size} B)"

    companion object {
        val EMPTY: Blob = Blob(ByteArray(0))
    }
}

fun ByteArray.toBlob(): Blob = Blob(this)

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

fun hexBytes(hex: String): ByteArray {
    val clean = hex.filter { !it.isWhitespace() }
    require(clean.length % 2 == 0) { "odd hex length" }
    return ByteArray(clean.length / 2) { clean.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
