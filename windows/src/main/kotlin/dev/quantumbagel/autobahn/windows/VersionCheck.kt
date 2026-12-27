// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.wire.Capability
import dev.quantumbagel.autobahn.windows.wire.Wire

/** The parts of a companion's hello that decide whether the app accepts it. */
data class CompanionHello(
    val callerUid: Int,
    val protocol: Int,
    val version: String?,
    val apkPath: String?,
    val sdk: Int,
    val capabilities: Set<Capability>,
    /** Capability name to why it is missing on this device. */
    val missing: Map<String, String>,
    val hasBinder: Boolean,
)

sealed interface HelloVerdict {
    data class Accept(val version: String, val capabilities: Set<Capability>) : HelloVerdict

    /** Refused; [exit] asks the companion to end, [state] is what the app shows. */
    data class Refuse(val reason: String, val exit: Boolean, val state: ModeState) : HelloVerdict
}

/**
 * Decides whether a companion that introduced itself belongs to this install of the app.
 *
 * A companion keeps running the code it was started with. After the app is updated it still runs the old APK (the
 * file stays open), so the APK path it was started from no longer matches the app's own, and its protocol may differ.
 * Either way the owner is told to start it again; it is never silently used.
 */
object VersionCheck {
    fun evaluate(hello: CompanionHello, appApkPath: String, appProtocol: Int = Wire.PROTOCOL): HelloVerdict {
        if (hello.callerUid != Wire.SHELL_UID) {
            val reason =
                "the helper must run as the adb shell user (uid ${Wire.SHELL_UID}), not uid ${hello.callerUid}"
            return HelloVerdict.Refuse(reason, exit = true, ModeState.Lost(LostReason.HandshakeFailed(reason)))
        }
        if (!hello.hasBinder || hello.version.isNullOrBlank()) {
            val reason = "the helper's hello is incomplete"
            return HelloVerdict.Refuse(reason, exit = true, ModeState.Lost(LostReason.HandshakeFailed(reason)))
        }
        val version = hello.version
        if (hello.protocol != appProtocol) {
            val reason =
                "the helper speaks protocol ${hello.protocol}, this app ${appProtocol}; it is from another version of the app"
            return HelloVerdict.Refuse(
                reason,
                exit = true,
                ModeState.Lost(LostReason.CompanionOutdated(version, reason))
            )
        }
        if (hello.apkPath != appApkPath) {
            val reason =
                "the helper was started from ${hello.apkPath ?: "an unknown file"}, but the app is now installed at $appApkPath (the app was updated or reinstalled)"
            return HelloVerdict.Refuse(
                reason,
                exit = true,
                ModeState.Lost(LostReason.CompanionOutdated(version, reason))
            )
        }
        val missingEssential = Capability.entries.filter { it.essential && it !in hello.capabilities }
        if (missingEssential.isNotEmpty()) {
            val details = missingEssential.joinToString("; ") { cap ->
                "${cap.name}: ${hello.missing[cap.name] ?: "not available"}"
            }
            val reason = "App windows is not supported yet on Android API ${hello.sdk}: $details"
            return HelloVerdict.Refuse(reason, exit = true, ModeState.Unsupported(reason))
        }
        return HelloVerdict.Accept(version, hello.capabilities)
    }
}
