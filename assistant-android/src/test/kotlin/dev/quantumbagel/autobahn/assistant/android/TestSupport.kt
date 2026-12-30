// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.assistant.android.audio.Poster
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.SecretCipher
import dev.quantumbagel.autobahn.assistant.android.provider.SecretStorage
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A synthetic credential: not shaped like any real provider's key. */
const val TEST_KEY: String = "test-credential-abcd1234"

/** Stand-in for the Keystore cipher: XOR plus a 2-byte marker, so sealed bytes never contain the plain text. */
class FakeCipher : SecretCipher {
    var broken = false
    var destroyed = 0

    /** When true, destroying the key silently does nothing (as a swallowed Keystore error would). */
    var failDestroy = false
    private var keyPresent = false

    override fun encrypt(plain: ByteArray): ByteArray {
        keyPresent = true
        return byteArrayOf(0x5A, 0x5A) + plain.map { (it.toInt() xor 0x5C).toByte() }
    }

    override fun keyExists(): Boolean = keyPresent

    override fun decrypt(sealed: ByteArray): ByteArray {
        if (broken) throw IllegalStateException("the wrapping key is gone")
        require(sealed.size >= 2 && sealed[0] == 0x5A.toByte()) { "not sealed by this cipher" }
        return sealed.drop(2).map { (it.toInt() xor 0x5C).toByte() }.toByteArray()
    }

    override fun destroyKey() {
        destroyed++
        if (!failDestroy) keyPresent = false
    }
}

class MemoryStorage : SecretStorage {
    var bytes: ByteArray? = null

    /** When true, delete does nothing (an I/O error that `File.delete` only reports as false). */
    var failDelete = false

    /** When true, writes fail too. */
    var failWrite = false

    override fun read(): ByteArray? = bytes

    override fun write(bytes: ByteArray) {
        if (failWrite) throw java.io.IOException("read-only")
        this.bytes = bytes.copyOf()
    }

    override fun delete() {
        if (!failDelete) bytes = null
    }
}

fun vault(key: String? = null): CredentialVault =
    CredentialVault(MemoryStorage(), FakeCipher()).also { v -> key?.let { v.set(it) } }

/**
 * Runs everything due within [ms] of virtual time, background work included (`advanceUntilIdle` skips
 * `backgroundScope`, where long-lived sessions live in these tests).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
fun kotlinx.coroutines.test.TestScope.settle(ms: Long = 1_000) {
    testScheduler.advanceTimeBy(ms)
    testScheduler.runCurrent()
}

/** Runs posted blocks as coroutines of [scope]: later, never inside the call that posted them. */
fun CoroutineScope.poster(): Poster = Poster { block -> launch { block() } }

/** Records requests and answers from [respond]. */
class RecordingHttp(var respond: (HttpRequest) -> HttpResponse = { HttpResponse(200, "{}") }) : HttpPort {
    val requests = ArrayList<HttpRequest>()
    var lines: List<String> = emptyList()

    override suspend fun post(request: HttpRequest): HttpResponse {
        requests += request
        return respond(request)
    }

    override suspend fun get(url: String, headers: Map<String, String>): HttpResponse = post(HttpRequest(url, headers, ""))

    override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
        requests += request
        lines.forEach { onLine(it) }
        return 200
    }
}

fun resource(path: String): String =
    checkNotNull(object {}.javaClass.getResourceAsStream(path)) { "missing test resource $path" }.use {
        it.readBytes().toString(Charsets.UTF_8)
    }
