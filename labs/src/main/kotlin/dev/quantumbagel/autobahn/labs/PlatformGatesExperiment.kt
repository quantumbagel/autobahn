// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.app.role.RoleManager
import android.content.Context
import android.media.session.MediaSessionManager

/**
 * E3b: the media sessions of other apps without the notification-access consent. The desk research expects a
 * SecurityException (MEDIA_CONTENT_CONTROL is signature|privileged). Nothing is enabled or granted to change that.
 */
class ActiveSessionsExperiment :
    BaseExperiment("E3b", "Active media sessions of other apps without notification access") {
    override fun execute(context: Context, b: ResultBuilder) {
        b.api = "MediaSessionManager.getActiveSessions(null)"
        try {
            val sessions = context.getSystemService(MediaSessionManager::class.java).getActiveSessions(null)
            b.observe("sessionsReturned", sessions.size)
            b.observe(
                "contradictsDeskResearch",
                "getActiveSessions(null) returned without MEDIA_CONTENT_CONTROL or an enabled notification listener"
            )
            b.outcome = Outcome.SUPPORTED
        } catch (t: Throwable) {
            b.exception(t)
            b.outcome = if (t is SecurityException) Outcome.BLOCKED else Outcome.INCONCLUSIVE
        }
    }
}

/**
 * E7: the roles that carry the privileges real window hosting would need. Only reads whether each role exists and
 * whether this app holds it. It never starts a role request: that is a consent screen a person must answer, and the
 * `systemOnly` roles are not offered to user-installed apps at all.
 */
class RolesExperiment :
    BaseExperiment("E7", "Roles behind virtual-device, trusted-display and embed-anything privileges") {
    override fun execute(context: Context, b: ResultBuilder) {
        b.api = "RoleManager.isRoleAvailable(role) ; RoleManager.isRoleHeld(role)"
        val manager = context.getSystemService(RoleManager::class.java)
        val roles = listOf(
            "android.app.role.SYSTEM_AUTOMOTIVE_PROJECTION",
            "android.app.role.COMPANION_DEVICE_APP_STREAMING",
            "android.app.role.COMPANION_DEVICE_NEARBY_DEVICE_STREAMING",
            "android.app.role.ASSISTANT",
        )
        for (role in roles) {
            val child = ResultBuilder("E7/${role.substringAfterLast('.')}", role)
            child.api = "RoleManager.isRoleAvailable / isRoleHeld"
            try {
                val available = manager.isRoleAvailable(role)
                val held = manager.isRoleHeld(role)
                child.observe("available", available)
                child.observe("heldByThisApp", held)
                child.outcome = if (held) Outcome.SUPPORTED else Outcome.BLOCKED
            } catch (t: Throwable) {
                child.exception(t)
                child.outcome = Outcome.INCONCLUSIVE
            }
            b.children += child.build()
        }
        b.observe("rolesHeld", b.children.count { it.outcome == Outcome.SUPPORTED })
        b.outcome = if (b.children.none { it.outcome == Outcome.SUPPORTED }) Outcome.BLOCKED else Outcome.INCONCLUSIVE
    }
}
