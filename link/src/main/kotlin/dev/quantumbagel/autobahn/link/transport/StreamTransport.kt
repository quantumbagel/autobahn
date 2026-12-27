// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.transport

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket

/**
 * [LinkTransport] over blocking streams. The Android app wraps the USB accessory's file descriptor
 * (`FileInputStream`/`FileOutputStream` on `ParcelFileDescriptor.fileDescriptor`); bench runs pass a TCP socket.
 *
 * - Reads ask for [readSize] bytes (16 KiB: a multiple of the USB packet size, never smaller than a frame, because a
 *   short request would cut a bulk transfer).
 * - Each [writeFrame] is one `write(bytes, 0, n)` call followed by `flush()`, under a mutex, so frames never
 *   interleave. A frame is at most 16 157 bytes, under the 16 KiB accessory transfer size.
 * - A write that has not returned after [writeTimeoutMillis] closes the transport (which unblocks it) and fails with
 *   [LinkTransportException.Kind.WRITE_STALLED].
 * - [close] closes both streams and calls [onClose] (close the `ParcelFileDescriptor` or socket there), which
 *   unblocks a pending read: closing the descriptor is the only reliable way to stop a blocked accessory read.
 * - An `IOException` whose message names `EIO` or `ENODEV` counts as the peer going away (the car was unplugged).
 */
class StreamTransport(
    private val input: InputStream,
    private val output: OutputStream,
    private val onClose: () -> Unit = {},
    private val readSize: Int = 16 * 1024,
    private val writeTimeoutMillis: Long = 5_000,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LinkTransport {
    private val writeMutex = Mutex()
    private val closeLock = Any()

    @Volatile
    private var closed = false

    @Volatile
    private var stalled = false

    override suspend fun read(): ByteArray {
        if (closed) throw LinkTransportException(LinkTransportException.Kind.CLOSED_LOCALLY, "closed")
        val buf = ByteArray(readSize)
        val n = try {
            runInterruptible(dispatcher) { input.read(buf) }
        } catch (e: IOException) {
            throw classify(e)
        }
        if (n < 0) throw LinkTransportException(LinkTransportException.Kind.PEER_CLOSED, "end of stream")
        return buf.copyOf(n)
    }

    override suspend fun writeFrame(frame: ByteArray) {
        writeMutex.withLock {
            if (closed) throw LinkTransportException(LinkTransportException.Kind.CLOSED_LOCALLY, "closed")
            try {
                coroutineScope {
                    val watchdog = launch {
                        delay(writeTimeoutMillis)
                        stalled = true
                        close()
                    }
                    try {
                        runInterruptible(dispatcher) {
                            output.write(frame, 0, frame.size)
                            output.flush()
                        }
                    } finally {
                        watchdog.cancel()
                    }
                }
            } catch (e: IOException) {
                throw classify(e)
            }
        }
    }

    private fun classify(e: IOException): LinkTransportException {
        val text = e.message.orEmpty()
        val kind = when {
            stalled -> LinkTransportException.Kind.WRITE_STALLED
            closed -> LinkTransportException.Kind.CLOSED_LOCALLY
            "EIO" in text || "ENODEV" in text -> LinkTransportException.Kind.PEER_CLOSED
            "Connection reset" in text || "Broken pipe" in text -> LinkTransportException.Kind.PEER_CLOSED
            else -> LinkTransportException.Kind.IO_ERROR
        }
        return LinkTransportException(kind, text.ifEmpty { e.javaClass.simpleName }, e)
    }

    override fun close() {
        synchronized(closeLock) {
            if (closed) return
            closed = true
        }
        runCatching { input.close() }
        runCatching { output.close() }
        runCatching { onClose() }
    }

    override val isClosed: Boolean get() = closed

    companion object {
        /** A connected TCP socket (bench runs and the simulator's loopback runner). */
        fun of(socket: Socket, writeTimeoutMillis: Long = 5_000): StreamTransport {
            socket.tcpNoDelay = true
            return StreamTransport(
                socket.getInputStream(),
                socket.getOutputStream(),
                { socket.close() },
                writeTimeoutMillis = writeTimeoutMillis
            )
        }
    }
}
