// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.link.transport.StreamTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.system.exitProcess

/**
 * The simulated head unit on a loopback TCP port, for desk runs: a debug build (through `adb reverse`) or a JVM test
 * connects to it as the phone. It listens on 127.0.0.1 only, serves [Options.connections] connections one after
 * another, and prints a PASS/FAIL line per connection and overall.
 *
 * PASS for a connection = the phone asked for the service list, at least one non-config video frame arrived, and the
 * connection ended in an orderly way (a goodbye answered in either direction).
 */
class TcpRunner(private val options: Options, private val out: (String) -> Unit = ::println) {
    data class Options(
        val port: Int = 5277,
        val profile: HeadUnitProfile = HeadUnitProfile.WIDE,
        val faults: HeadUnitFaults = HeadUnitFaults(),
        val connections: Int = 1,
        val acceptSeconds: Int = 60,
        val streamSeconds: Int = 20,
        val holdMillis: Long = 2_000,
        val tap: Boolean = true,
    )

    data class ConnectionResult(val pass: Boolean, val record: HeadUnitRecord?, val why: String)

    /** Serves the connections. [onListening] gets the bound port (useful with port 0). */
    suspend fun run(onListening: (Int) -> Unit = {}): List<ConnectionResult> = coroutineScope {
        val clock = MonotonicClock.SYSTEM
        val results = ArrayList<ConnectionResult>()
        ServerSocket(options.port, 1, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = options.acceptSeconds * 1_000
            out(
                "[headunit] listening on 127.0.0.1:${server.localPort} as '${options.profile.name}' " +
                        "(simulator only: a PASS here says nothing about a real car)"
            )
            onListening(server.localPort)
            repeat(options.connections) { n ->
                val socket = try {
                    runInterruptible(Dispatchers.IO) { server.accept() }
                } catch (e: SocketTimeoutException) {
                    results += ConnectionResult(false, null, "no phone connected within ${options.acceptSeconds} s")
                    out("[headunit] connection ${n + 1}: RESULT: FAIL (no phone connected)")
                    return@use
                }
                val sim = SimulatedHeadUnit(StreamTransport.of(socket), options.profile, options.faults, clock)
                val job = sim.start(this)
                val t0 = clock.nowMillis()
                out("[headunit] connection ${n + 1}: phone connected; sent the version request")
                val streaming = withTimeoutOrNull(options.streamSeconds * 1_000L) {
                    sim.awaitRecord { it.videoFrames.isNotEmpty() || it.ended != null }
                }
                streaming?.firstFrameAfterVersionRequestMillis?.let {
                    out(
                        "[headunit] %.2fs first video frame (%d ms after the version request)".format(
                            (clock.nowMillis() - t0) / 1000.0,
                            it
                        )
                    )
                }
                if (streaming?.videoFrames?.isNotEmpty() == true) {
                    if (options.tap && options.profile.touchscreen == null) {
                        sim.turn(1)
                        sim.key(KeyCode.DPAD_CENTER)
                        out("[headunit] turned the knob one step and pressed it")
                    } else if (options.tap) {
                        val p = options.profile.visible
                        sim.tapFrame(p.x + p.width / 2, p.y + p.height / 2)
                        out("[headunit] tapped the picture's centre")
                    }
                    delay(options.holdMillis)
                    if (sim.record().ended == null) sim.shutdownPolitely()
                }
                val record = withTimeoutOrNull(3_000) { sim.finished.await() } ?: sim.record()
                if (!job.isCompleted) sim.unplug()
                job.join()
                val r = judge(record)
                results += r
                out(
                    "[headunit] connection ${n + 1}: frames=${record.videoFrames.size} acks=${record.acksSent} " +
                            "keys=${record.boundKeys} ended=${record.ended} -> RESULT: ${if (r.pass) "PASS" else "FAIL"} (${r.why})"
                )
            }
        }
        val pass = results.size == options.connections && results.all { it.pass }
        out("[headunit] RESULT: ${if (pass) "PASS" else "FAIL"} (${results.count { it.pass }}/${options.connections} connections)")
        results
    }

    private fun judge(r: HeadUnitRecord): ConnectionResult = when {
        r.deviceName == null -> ConnectionResult(false, r, "the phone never asked for the service list")
        r.videoFrames.isEmpty() -> ConnectionResult(false, r, "no video frame arrived")
        !(r.goodbyeAnswered || r.phoneSaidGoodbye) -> ConnectionResult(
            false,
            r,
            "the connection did not end with a goodbye"
        )

        else -> ConnectionResult(true, r, "service list, ${r.videoFrames.size} frames, orderly end")
    }

    companion object {
        const val USAGE: String =
            """usage: headunit-sim [--port N] [--profile wide|compact|wide-no-home|wide-no-touch|real-shaped] [--connections N]
       [--accept-seconds N] [--stream-seconds N] [--hold-ms N] [--no-tap]
       [--silent-from VERSION|HANDSHAKE|AUTH|DISCOVERY|CHANNELS|DISPLAY|STREAMING]
       [--hang-up-at VERSION|HANDSHAKE|AUTH|DISCOVERY|CHANNELS|DISPLAY|STREAMING] [--ask-version MAJOR.MINOR]
       [--reject-identity tls|expired|auth] [--no-focus] [--no-ack] [--no-key-binding]
Listens on 127.0.0.1 only. A simulator PASS is not evidence of car compatibility."""

        fun parse(args: List<String>): Options {
            var o = Options()
            var f = HeadUnitFaults()
            var version: List<Int>? = null
            var i = 0
            fun value(): String = args.getOrNull(++i) ?: throw IllegalArgumentException("${args[i - 1]} needs a value")
            while (i < args.size) {
                when (args[i]) {
                    "--port" -> o = o.copy(port = value().toInt())
                    "--profile" -> {
                        val name = value()
                        val all = HeadUnitProfile.PRESETS + HeadUnitProfile.WIDE_NO_TOUCH + HeadUnitProfile.REAL_SHAPED
                        o = o.copy(profile = all.firstOrNull { it.name == name }
                            ?: throw IllegalArgumentException("unknown profile $name"))
                    }

                    "--connections" -> o = o.copy(connections = value().toInt())
                    "--accept-seconds" -> o = o.copy(acceptSeconds = value().toInt())
                    "--stream-seconds" -> o = o.copy(streamSeconds = value().toInt())
                    "--hold-ms" -> o = o.copy(holdMillis = value().toLong())
                    "--no-tap" -> o = o.copy(tap = false)
                    "--silent-from" -> f = f.copy(silentFrom = SimStage.valueOf(value().uppercase()))
                    "--hang-up-at" -> f = f.copy(hangUpAt = SimStage.valueOf(value().uppercase()))
                    "--ask-version" -> version = value().split('.').map { it.toInt() }.also { require(it.size == 2) { "a version is MAJOR.MINOR" } }
                    "--reject-identity" -> f = f.copy(
                        rejectIdentity = when (value()) {
                            "auth" -> IdentityRejection.AUTH_STATUS
                            "expired" -> IdentityRejection.EXPIRED
                            else -> IdentityRejection.TLS_ALERT
                        },
                    )


                    "--no-focus" -> f = f.copy(grantFocus = false)
                    "--no-ack" -> f = f.copy(acknowledge = false)
                    "--no-key-binding" -> f = f.copy(answerKeyBinding = false)
                    else -> throw IllegalArgumentException("unknown option ${args[i]}")
                }
                i++
            }
            // Last, so that it holds whichever side of --profile it stands on.
            version?.let { (major, minor) -> o = o.copy(profile = o.profile.copy(protocolMajor = major, protocolMinor = minor)) }
            return o.copy(faults = f)
        }
    }
}

fun main(args: Array<String>) {
    val options = try {
        TcpRunner.parse(args.toList())
    } catch (e: IllegalArgumentException) {
        System.err.println(e.message)
        System.err.println(TcpRunner.USAGE)
        exitProcess(2)
    }
    val results = runBlocking { TcpRunner(options).run() }
    exitProcess(if (results.size == options.connections && results.all { it.pass }) 0 else 1)
}
