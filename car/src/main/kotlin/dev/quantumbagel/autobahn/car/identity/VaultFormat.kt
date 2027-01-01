// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.identity

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.time.Instant

/** What the user picked. The vault takes ownership of the arrays and wipes them once it is done. */
sealed interface IdentityMaterial {
    fun wipe()

    /** A PKCS#12 file and its passphrase. */
    class Pkcs12(val bytes: ByteArray, val passphrase: CharArray) : IdentityMaterial {
        override fun wipe() {
            bytes.fill(0)
            passphrase.fill('\u0000')
        }

        override fun toString(): String = "Pkcs12(${bytes.size} B, passphrase=<redacted>)"
    }

    /** A PEM certificate chain (device certificate first) and an unencrypted PKCS#8 PEM private key. */
    class Pem(val certificates: ByteArray, val privateKey: ByteArray) : IdentityMaterial {
        override fun wipe() {
            certificates.fill(0)
            privateKey.fill(0)
        }

        override fun toString(): String = "Pem(${certificates.size} B, key=<redacted>)"
    }
}

/** Non-secret facts about the stored identity, kept in the vault header (authenticated, not encrypted). */
data class VaultMetadata(
    val subject: String,
    val issuer: String,
    val serialHex: String,
    val notBefore: Instant,
    val notAfter: Instant,
    val sha256Fingerprint: String,
    val keyAlgorithm: String,
    val keyBits: Int,
    val chainLength: Int,
    val selfSigned: Boolean,
    val format: String,
    val importedAt: Instant,
    /** Autobahn made this certificate on this phone; nobody else vouches for it. */
    val madeHere: Boolean = false,
)

internal object Secrets {
    /**
     * UTF-8 bytes of [chars] without going through a String. The caller wipes the result. The working buffer is sized
     * for the worst case up front, so the encoder never grows it into copies that would stay on the heap unwiped,
     * and it is wiped on every path.
     */
    fun utf8(chars: CharArray): ByteArray {
        val encoder = Charsets.UTF_8.newEncoder()
        val buf = ByteBuffer.allocate(maxOf(1, (chars.size * encoder.maxBytesPerChar().toDouble()).toInt() + 1))
        try {
            val r = encoder.encode(CharBuffer.wrap(chars), buf, true)
            if (r.isError) r.throwException()
            encoder.flush(buf)
            buf.flip()
            return ByteArray(buf.remaining()).also { buf.get(it) }
        } finally {
            buf.array().fill(0)
        }
    }

    /** The characters of [utf8]; as [utf8], with one pre-sized working buffer that is always wiped. */
    fun chars(utf8: ByteArray): CharArray {
        val decoder = Charsets.UTF_8.newDecoder()
        val cb = CharBuffer.allocate(maxOf(1, (utf8.size * decoder.maxCharsPerByte().toDouble()).toInt() + 1))
        try {
            val r = decoder.decode(ByteBuffer.wrap(utf8), cb, true)
            if (r.isError) r.throwException()
            decoder.flush(cb)
            cb.flip()
            return CharArray(cb.remaining()).also { cb.get(it) }
        } finally {
            cb.array().fill('\u0000')
        }
    }
}

/**
 * The vault file: `"DRCV" | version | header length | header | iv length | iv | ciphertext length | ciphertext`.
 * The header (metadata as `key=value` lines) is the AES-GCM associated data, so editing it breaks decryption. The
 * plaintext is `kind | part1 | part2` with length prefixes: PKCS#12 bytes + passphrase, or certificate PEM + key PEM.
 */
internal object VaultFormat {
    private val MAGIC = byteArrayOf('D'.code.toByte(), 'R'.code.toByte(), 'C'.code.toByte(), 'V'.code.toByte())
    const val VERSION: Int = 1

    /** What replaces a removed vault, in case its file cannot be deleted: version 0, no identity. */
    val REMOVED: ByteArray = MAGIC + 0

    private const val KIND_PKCS12 = 1
    private const val KIND_PEM = 2

    class Parsed(val aad: ByteArray, val metadata: VaultMetadata, val sealed: Sealed)

    class Damaged(message: String) : Exception(message)

    fun header(meta: VaultMetadata): ByteArray {
        val lines = listOf(
            "subject" to meta.subject,
            "issuer" to meta.issuer,
            "serial" to meta.serialHex,
            "notBefore" to meta.notBefore.toEpochMilli().toString(),
            "notAfter" to meta.notAfter.toEpochMilli().toString(),
            "sha256" to meta.sha256Fingerprint,
            "keyAlgorithm" to meta.keyAlgorithm,
            "keyBits" to meta.keyBits.toString(),
            "chainLength" to meta.chainLength.toString(),
            "selfSigned" to meta.selfSigned.toString(),
            "format" to meta.format,
            "importedAt" to meta.importedAt.toEpochMilli().toString(),
        ) + if (meta.madeHere) listOf("madeHere" to "true") else emptyList()
        return lines.joinToString("\n") { (k, v) -> "$k=${escape(v)}" }.toByteArray(Charsets.UTF_8)
    }

    /** The authenticated prefix: everything up to and including the header. */
    fun aad(header: ByteArray): ByteArray = ByteArrayOutputStream().also { bo ->
        DataOutputStream(bo).run {
            write(MAGIC)
            writeByte(VERSION)
            writeInt(header.size)
            write(header)
        }
    }.toByteArray()

    fun encode(aad: ByteArray, sealed: Sealed): ByteArray = ByteArrayOutputStream().also { bo ->
        DataOutputStream(bo).run {
            write(aad)
            writeByte(sealed.iv.size)
            write(sealed.iv)
            writeInt(sealed.ciphertext.size)
            write(sealed.ciphertext)
        }
    }.toByteArray()

    fun parse(file: ByteArray): Parsed {
        try {
            val din = DataInputStream(file.inputStream())
            val magic = ByteArray(4).also { din.readFully(it) }
            if (!magic.contentEquals(MAGIC)) throw Damaged("not an Autobahn identity vault")
            val version = din.readUnsignedByte()
            if (version != VERSION) throw Damaged("vault version $version is not supported")
            val headerLen = din.readInt()
            if (headerLen !in 0..65_536) throw Damaged("bad header length")
            val header = ByteArray(headerLen).also { din.readFully(it) }
            val ivLen = din.readUnsignedByte()
            val iv = ByteArray(ivLen).also { din.readFully(it) }
            val ctLen = din.readInt()
            if (ctLen !in 1..(4 * 1024 * 1024)) throw Damaged("bad ciphertext length")
            val ct = ByteArray(ctLen).also { din.readFully(it) }
            return Parsed(aad(header), metadata(header), Sealed(iv, ct))
        } catch (e: Damaged) {
            throw e
        } catch (e: Exception) {
            throw Damaged("the vault file is damaged (${e.javaClass.simpleName})")
        }
    }

    private fun metadata(header: ByteArray): VaultMetadata {
        val map = String(header, Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.associate { line ->
            val i = line.indexOf('=')
            if (i < 0) throw Damaged("bad header line")
            line.substring(0, i) to unescape(line.substring(i + 1))
        }

        fun s(k: String) = map[k] ?: throw Damaged("header lacks $k")
        return VaultMetadata(
            subject = s("subject"),
            issuer = s("issuer"),
            serialHex = s("serial"),
            notBefore = Instant.ofEpochMilli(s("notBefore").toLong()),
            notAfter = Instant.ofEpochMilli(s("notAfter").toLong()),
            sha256Fingerprint = s("sha256"),
            keyAlgorithm = s("keyAlgorithm"),
            keyBits = s("keyBits").toInt(),
            chainLength = s("chainLength").toInt(),
            selfSigned = s("selfSigned").toBoolean(),
            format = s("format"),
            importedAt = Instant.ofEpochMilli(s("importedAt").toLong()),
            madeHere = map["madeHere"].toBoolean(), // absent from every vault written before there was a choice
        )
    }

    /** Plaintext for [material]. The caller wipes the result. */
    fun payload(material: IdentityMaterial): ByteArray {
        val (kind, a, b, wipeB) = when (material) {
            is IdentityMaterial.Pkcs12 -> Quad(KIND_PKCS12, material.bytes, Secrets.utf8(material.passphrase), true)
            is IdentityMaterial.Pem -> Quad(KIND_PEM, material.certificates, material.privateKey, false)
        }
        try {
            val out = ByteArray(1 + 4 + a.size + 4 + b.size)
            val bb = ByteBuffer.wrap(out)
            bb.put(kind.toByte()).putInt(a.size).put(a).putInt(b.size).put(b)
            return out
        } finally {
            if (wipeB) b.fill(0)
        }
    }

    /** Material from a decrypted payload; the payload array is not modified (the caller wipes it). */
    fun material(payload: ByteArray): IdentityMaterial {
        // Copies of secret parts made here are wiped on every failure, including a bad length after the first part
        // or a passphrase that is not UTF-8.
        var a: ByteArray? = null
        var b: ByteArray? = null
        try {
            val bb = ByteBuffer.wrap(payload)
            val kind = bb.get().toInt()
            a = ByteArray(bb.int).also { bb.get(it) }
            b = ByteArray(bb.int).also { bb.get(it) }
            return when (kind) {
                KIND_PKCS12 -> try {
                    IdentityMaterial.Pkcs12(a, Secrets.chars(b))
                } finally {
                    b.fill(0)
                }

                KIND_PEM -> IdentityMaterial.Pem(a, b)
                else -> throw Damaged("unknown identity kind")
            }
        } catch (e: Exception) {
            a?.fill(0)
            b?.fill(0)
            throw e as? Damaged ?: Damaged("the decrypted identity is damaged")
        }
    }

    private data class Quad(val kind: Int, val a: ByteArray, val b: ByteArray, val wipeB: Boolean)

    private fun escape(v: String) = v.replace("\\", "\\\\").replace("\n", "\\n")

    private fun unescape(v: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                sb.append(if (v[i + 1] == 'n') '\n' else v[i + 1])
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
