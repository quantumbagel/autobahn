// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.identity

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import java.io.InputStream

/**
 * Reads the documents the user picked with the Storage Access Framework (`ActivityResultContracts.OpenDocument`, using
 * [MIME_TYPES]) into [IdentityMaterial] for [IdentityVault.import]. Nothing is copied anywhere else; the bytes are read
 * once into one bounded buffer, and the vault wipes them. Never log what is read.
 *
 * ```
 * val pick = rememberLauncherForActivityResult(OpenDocument()) { uri -> … }
 * pick.launch(IdentityDocuments.MIME_TYPES)
 * // then, off the main thread:
 * vault.import(IdentityDocuments.pkcs12(contentResolver, uri, passphraseChars))   // passphraseChars is wiped
 * vault.import(IdentityDocuments.pem(contentResolver, certificatesUri, keyUri))  // the same Uri twice for one file
 * ```
 */
object IdentityDocuments {
    /** Larger than any certificate chain plus key; anything bigger is not an identity. */
    const val MAX_BYTES: Int = 256 * 1024

    val MIME_TYPES: Array<String> = arrayOf(
        "application/x-pkcs12",
        "application/x-pem-file",
        "application/pkix-cert",
        "application/pkcs8",
        "application/octet-stream",
        "text/plain",
    )

    class DocumentException(message: String) : IOException(message)

    /** Takes ownership of [passphrase]: it is wiped by the vault (or here, if reading fails). */
    fun pkcs12(resolver: ContentResolver, uri: Uri, passphrase: CharArray): IdentityMaterial.Pkcs12 {
        val bytes = try {
            read(resolver, uri)
        } catch (e: IOException) {
            passphrase.fill('\u0000')
            throw e
        }
        return IdentityMaterial.Pkcs12(bytes, passphrase)
    }

    fun pem(resolver: ContentResolver, certificates: Uri, privateKey: Uri): IdentityMaterial.Pem {
        val certs = read(resolver, certificates)
        val key = try {
            read(resolver, privateKey)
        } catch (e: IOException) {
            certs.fill(0)
            throw e
        }
        return IdentityMaterial.Pem(certs, key)
    }

    fun read(resolver: ContentResolver, uri: Uri): ByteArray {
        val input = resolver.openInputStream(uri) ?: throw DocumentException("the document could not be opened")
        return input.use { readBounded(it, MAX_BYTES) }
    }

    /** Reads at most [limit] bytes into one buffer (no intermediate copies left behind); the buffer is wiped. */
    internal fun readBounded(input: InputStream, limit: Int): ByteArray {
        val buf = ByteArray(limit + 1)
        try {
            var n = 0
            while (n < buf.size) {
                val r = input.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            if (n > limit) throw DocumentException("the document is larger than ${limit / 1024} KiB; it is not an identity file")
            if (n == 0) throw DocumentException("the document is empty")
            return buf.copyOf(n)
        } finally {
            buf.fill(0)
        }
    }
}
