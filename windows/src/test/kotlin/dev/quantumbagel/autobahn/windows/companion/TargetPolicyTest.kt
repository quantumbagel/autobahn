// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each refusal of the companion's target policy, and what it lets through. */
class TargetPolicyTest {
    private val self = "dev.quantumbagel.autobahn"
    private val policy = TargetPolicy.build(
        resolved = mapOf(
            "com.vendor.settings" to "the Settings app",
            "com.vendor.installer" to "the package installer"
        ),
        self = self,
    )
    private val clock = "com.android.deskclock"
    private val launcher = ActivityFacts(clock, "$clock.DeskClock", exported = true)

    private fun decide(
        pkg: String = clock,
        cls: String? = null,
        launchers: List<ActivityFacts> = listOf(launcher),
        named: ActivityFacts? = null,
        holds: (String) -> Boolean = { false },
    ) = policy.decide(pkg, cls, launchers, named, holds)

    private fun refusal(d: TargetDecision) = (d as TargetDecision.Refused).refusal

    @Test
    fun theLauncherActivityOfAnOrdinaryAppIsAllowed() {
        assertEquals(TargetDecision.Allowed(clock, "$clock.DeskClock"), decide())
    }

    @Test
    fun resolvedFallbackAndSelfAreDenied() {
        for (pkg in listOf(
            "com.vendor.settings", "com.vendor.installer", // resolved on the device
            "com.android.settings", "com.google.android.permissioncontroller", "com.android.packageinstaller",
            "com.android.systemui", "com.android.credentialmanager", "com.android.managedprovisioning", "android",
            self,
        )) {
            val d = decide(pkg = pkg, launchers = listOf(ActivityFacts(pkg, "$pkg.Main", exported = true)))
            assertEquals(pkg, TargetRefusal.DENIED_SURFACE, refusal(d))
        }
        assertTrue(policy.isDenied("com.android.settings"))
        assertTrue(!policy.isDenied(clock) && !policy.isDenied(null))
    }

    @Test
    fun aPackageWithoutAUsableLauncherActivityIsRefused() {
        assertEquals(TargetRefusal.NO_LAUNCHER_ACTIVITY, refusal(decide(launchers = emptyList())))
        val hidden = launcher.copy(exported = false)
        assertEquals(TargetRefusal.NO_LAUNCHER_ACTIVITY, refusal(decide(launchers = listOf(hidden))))
        val disabled = launcher.copy(enabled = false)
        assertEquals(TargetRefusal.NO_LAUNCHER_ACTIVITY, refusal(decide(launchers = listOf(disabled))))
        val foreign = ActivityFacts("com.other", "com.other.Main", exported = true)
        assertEquals(TargetRefusal.NO_LAUNCHER_ACTIVITY, refusal(decide(launchers = listOf(foreign))))
    }

    @Test
    fun aPermissionProtectedActivityNeedsThePermissionOnTheApp() {
        val guarded = launcher.copy(permission = "android.permission.WRITE_SECURE_SETTINGS")
        assertEquals(TargetRefusal.PERMISSION_REQUIRED, refusal(decide(launchers = listOf(guarded))))
        assertEquals(
            TargetDecision.Allowed(clock, guarded.className),
            decide(launchers = listOf(guarded), holds = { it == "android.permission.WRITE_SECURE_SETTINGS" }),
        )
        // An unprotected later entry is taken over a protected first one.
        val open = ActivityFacts(clock, "$clock.Open", exported = true)
        assertEquals(TargetDecision.Allowed(clock, open.className), decide(launchers = listOf(guarded, open)))
    }

    @Test
    fun aNamedClassMustBeAnExportedActivityOfThatPackage() {
        val alarms = ActivityFacts(clock, "$clock.AlarmsActivity", exported = true)
        assertEquals(TargetDecision.Allowed(clock, alarms.className), decide(cls = ".AlarmsActivity", named = alarms))
        assertEquals(TargetDecision.Allowed(clock, alarms.className), decide(cls = alarms.className, named = alarms))

        assertEquals(TargetRefusal.NOT_FOUND, refusal(decide(cls = ".Missing", named = null)))
        val internal = ActivityFacts(clock, "$clock.Internal", exported = false)
        assertEquals(TargetRefusal.NOT_EXPORTED, refusal(decide(cls = ".Internal", named = internal)))
        val off = alarms.copy(enabled = false)
        assertEquals(TargetRefusal.NOT_EXPORTED, refusal(decide(cls = ".AlarmsActivity", named = off)))
        val elsewhere = ActivityFacts("com.other", "$clock.AlarmsActivity", exported = true)
        assertEquals(TargetRefusal.NOT_FOUND, refusal(decide(cls = ".AlarmsActivity", named = elsewhere)))
        val guarded = alarms.copy(permission = "x.SECRET")
        assertEquals(TargetRefusal.PERMISSION_REQUIRED, refusal(decide(cls = ".AlarmsActivity", named = guarded)))
    }

    @Test
    fun aNamedClassInADeniedPackageIsDeniedFirst() {
        val named = ActivityFacts("com.android.settings", "com.android.settings.SubSettings", exported = true)
        assertEquals(
            TargetRefusal.DENIED_SURFACE,
            refusal(decide(pkg = "com.android.settings", cls = ".SubSettings", named = named)),
        )
    }
}
