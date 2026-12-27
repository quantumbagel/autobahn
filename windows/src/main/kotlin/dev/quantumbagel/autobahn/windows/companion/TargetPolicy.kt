// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/** One activity as the package manager describes it. */
internal data class ActivityFacts(
    val packageName: String,
    val className: String,
    val exported: Boolean,
    val enabled: Boolean = true,
    /** `ActivityInfo.permission`: a caller must hold it to start the activity. */
    val permission: String? = null,
)

/** Why the companion refused to open a target. Sent to the app as [dev.quantumbagel.autobahn.windows.wire.Wire.KEY_REFUSAL]. */
internal enum class TargetRefusal {
    /** A system surface on the deny list (Settings, permission controller, package installer, …), or Autobahn itself. */
    DENIED_SURFACE,

    /** No class named, and the package has no launcher activity this caller may start. */
    NO_LAUNCHER_ACTIVITY,

    /** The named class is not an activity of that package. */
    NOT_FOUND,

    /** The named activity is not exported (only the package itself may start it). */
    NOT_EXPORTED,

    /** The activity requires a permission the Autobahn app does not hold (the shell's own would be used otherwise). */
    PERMISSION_REQUIRED,

    /** A task of an app no pane intends appeared on a pane's display (another app launched onto it): evicted. */
    FOREIGN_TASK,
}

internal sealed interface TargetDecision {
    data class Allowed(val packageName: String, val className: String) : TargetDecision
    data class Refused(val refusal: TargetRefusal, val detail: String) : TargetDecision
}

/**
 * What the companion agrees to open in a pane, enforced in the companion (the app cannot widen it). The caller check
 * says *who* asks; this says *what* may be opened:
 *
 * - never a package on [denied] (system surfaces that must be left to the user, and Autobahn itself);
 * - with no class named, the package's first launcher activity that is exported, enabled and not protected by a
 *   permission the app lacks;
 * - with a class named, only an activity of that same package that is exported (a launcher entry or not) and not
 *   protected by a permission the app lacks; never a non-exported one.
 *
 * Pure: the package manager's answers are passed in, so every refusal is unit-tested.
 */
internal class TargetPolicy(
    /** Package name → why it is denied ("the Settings app"). */
    val denied: Map<String, String>,
) {
    fun isDenied(packageName: String?): Boolean = packageName != null && packageName in denied

    fun decide(
        packageName: String,
        className: String?,
        launchers: List<ActivityFacts>,
        named: ActivityFacts?,
        appHolds: (String) -> Boolean,
    ): TargetDecision {
        denied[packageName]?.let {
            return TargetDecision.Refused(TargetRefusal.DENIED_SURFACE, "$packageName is $it; left to the user")
        }
        fun permitted(a: ActivityFacts) = a.permission == null || appHolds(a.permission)
        if (className == null) {
            val usable = launchers.filter { it.packageName == packageName && it.exported && it.enabled }
            val chosen = usable.firstOrNull(::permitted)
            return when {
                chosen != null -> TargetDecision.Allowed(packageName, chosen.className)
                usable.isNotEmpty() -> TargetDecision.Refused(
                    TargetRefusal.PERMISSION_REQUIRED,
                    "every launcher activity of $packageName requires a permission Autobahn does not hold",
                )

                else -> TargetDecision.Refused(
                    TargetRefusal.NO_LAUNCHER_ACTIVITY,
                    "$packageName has no launcher activity"
                )
            }
        }
        val full = RequestRules.fullClassName(packageName, className)
        val a = named?.takeIf { it.className == full }
            ?: return TargetDecision.Refused(TargetRefusal.NOT_FOUND, "$packageName/$full is not an activity")
        if (a.packageName != packageName) {
            return TargetDecision.Refused(TargetRefusal.NOT_FOUND, "$full does not belong to $packageName")
        }
        if (!a.exported || !a.enabled) {
            return TargetDecision.Refused(TargetRefusal.NOT_EXPORTED, "$packageName/$full is not exported")
        }
        if (!permitted(a)) {
            return TargetDecision.Refused(
                TargetRefusal.PERMISSION_REQUIRED,
                "$packageName/$full requires ${a.permission}, which Autobahn does not hold",
            )
        }
        return TargetDecision.Allowed(packageName, full)
    }

    companion object {
        /**
         * Used when resolution finds nothing for a surface, and always added: the AOSP and Google names of the same
         * surfaces. The owner may want this adjusted (see the README).
         */
        val FALLBACK: Map<String, String> = linkedMapOf(
            "android" to "the system's own dialogs (chooser, resolver)",
            "com.android.settings" to "the Settings app",
            "com.android.permissioncontroller" to "the permission controller",
            "com.google.android.permissioncontroller" to "the permission controller",
            "com.android.packageinstaller" to "the package installer",
            "com.google.android.packageinstaller" to "the package installer",
            "com.android.systemui" to "system UI",
            "com.android.credentialmanager" to "the credential manager",
            "com.android.managedprovisioning" to "device-admin provisioning",
            "com.android.devicelockcontroller" to "the device lock controller",
        )

        /** [resolved] (package → why, from role and intent resolution on the device) plus [FALLBACK] and [self]. */
        fun build(resolved: Map<String, String>, self: String): TargetPolicy {
            val all = LinkedHashMap<String, String>()
            all.putAll(resolved)
            for ((pkg, why) in FALLBACK) all.putIfAbsent(pkg, why)
            all[self] = "Autobahn itself"
            return TargetPolicy(all)
        }
    }
}
