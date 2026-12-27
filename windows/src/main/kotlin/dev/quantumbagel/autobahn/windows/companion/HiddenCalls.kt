// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import java.lang.reflect.InvocationTargetException

/**
 * A platform call found by name and parameter count whose real signature or behaviour differs on this build (another
 * Android version, an OEM build). An [UnsupportedOperationException], so every call site answers it as
 * `Wire.ERR_UNSUPPORTED` (or its typed failure) and the companion keeps running.
 */
internal class PlatformMismatch(message: String, cause: Throwable) : UnsupportedOperationException(message, cause)

/** How a reflective platform call fails. Pure: JVM-tested with ordinary reflection. */
internal object HiddenCalls {
    /**
     * Runs [block] (a `Method.invoke`): what the called method threw is rethrown as itself, except a [LinkageError]
     * (`NoSuchMethodError`, `AbstractMethodError`, … from inside a changed framework), which becomes a
     * [PlatformMismatch]; an [IllegalArgumentException] from `invoke` itself (the arguments do not fit the found
     * method) becomes one too. Errors never reach a thread's uncaught-exception handler, which would end the process.
     */
    inline fun <T> unwrap(block: () -> T): T = try {
        block()
    } catch (e: InvocationTargetException) {
        val cause = e.cause ?: e
        if (cause is LinkageError) throw PlatformMismatch("a platform call differs on this build: $cause", cause)
        throw cause
    } catch (e: IllegalArgumentException) {
        throw PlatformMismatch("a platform call takes other arguments on this build: $e", e)
    }
}
