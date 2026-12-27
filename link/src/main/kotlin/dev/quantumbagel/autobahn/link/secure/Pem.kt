// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.secure

import java.util.Base64

/**
 * PEM armor, decoded from bytes rather than a String so callers can zero their input afterwards. The armor markers are
 * assembled at run time from [DASHES] and a label, so source files never contain a whole marker line.
 */
object Pem {
    private const val DASHES = "-----"
    const val LABEL_CERTIFICATE: String = "CERTIFICATE"
    const val LABEL_PKCS8_KEY: String = "PRIVATE KEY"
    const val LABEL_ENCRYPTED_PKCS8_KEY: String = "ENCRYPTED PRIVATE KEY"
    const val LABEL_RSA_KEY: String = "RSA PRIVATE KEY"
    const val LABEL_EC_KEY: String = "EC PRIVATE KEY"

    fun begin(label: String): String = DASHES + "BEGIN " + label + DASHES
    fun end(label: String): String = DASHES + "END " + label + DASHES

    class Block(val label: String, val der: ByteArray) {
        fun zero() = der.fill(0)

        override fun toString(): String = "Pem.Block($label, ${der.size} B)"
    }

    class PemException(message: String) : Exception(message)

    /** Every armored block in [text], in order. Text outside blocks is ignored. */
    fun decode(text: ByteArray): List<Block> {
        val s = String(text, Charsets.US_ASCII)
        val blocks = ArrayList<Block>()
        var at = 0
        val beginPrefix = DASHES + "BEGIN "
        while (true) {
            val b = s.indexOf(beginPrefix, at)
            if (b < 0) break
            val labelEnd = s.indexOf(DASHES, b + beginPrefix.length)
            if (labelEnd < 0) throw PemException("unterminated armor line")
            val label = s.substring(b + beginPrefix.length, labelEnd)
            val endMarker = end(label)
            val bodyStart = labelEnd + DASHES.length
            val e = s.indexOf(endMarker, bodyStart)
            if (e < 0) throw PemException("block '$label' has no end line")
            val body =
                s.substring(bodyStart, e).lines().filter { ':' !in it }.joinToString("").filter { !it.isWhitespace() }
            val der = try {
                Base64.getDecoder().decode(body)
            } catch (x: IllegalArgumentException) {
                throw PemException("block '$label' is not valid base64")
            }
            blocks += Block(label, der)
            at = e + endMarker.length
        }
        return blocks
    }

    /** Whether [text] carries the header of an old-style encrypted key (RFC 1421), whose body is not the key itself. */
    fun saysEncrypted(text: ByteArray): Boolean =
        String(text, Charsets.US_ASCII).lineSequence().any { it.startsWith("Proc-Type:") && it.trimEnd().endsWith("ENCRYPTED") }

    fun encode(label: String, der: ByteArray): ByteArray {
        // Bytes all the way: a String of a private key could not be wiped.
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encode(der)
        try {
            return (begin(label) + "\n").toByteArray(Charsets.US_ASCII) + body +
                    ("\n" + end(label) + "\n").toByteArray(Charsets.US_ASCII)
        } finally {
            body.fill(0)
        }
    }
}
