// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.mounted

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import java.util.Collections
import java.util.WeakHashMap

/** Whether Autobahn is the app behind Android's Home button. */
enum class HomeAppState {
    /** Off, as installed: Android does not even list Autobahn as a home app. */
    OFF,

    /** Listed, but Android goes on using another one. Only the person can change that, in Android's own dialog. */
    OFFERED,
    HELD,
}

/**
 * Autobahn as the home app, only when the person turns it on. A home app is an activity Android can send Home to, so
 * `.HomeActivity` (an alias of the main activity) is disabled in the manifest, and enabled here before Android is asked.
 */
class HomeApp(private val context: Context) {
    private val roles: RoleManager? = context.getSystemService(RoleManager::class.java)
    private val alias = ComponentName(context.packageName, "dev.quantumbagel.autobahn.HomeActivity")

    val held: Boolean get() = roles?.isRoleHeld(RoleManager.ROLE_HOME) == true

    val state: HomeAppState
        get() = when {
            held -> HomeAppState.HELD
            context.packageManager.getComponentEnabledSetting(alias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ->
                HomeAppState.OFFERED

            else -> HomeAppState.OFF
        }

    /** Lists Autobahn as a home app. Android's question to show next, or null when this device has none to show. */
    fun offer(): Intent? {
        enable(true)
        return roles?.takeIf { it.isRoleAvailable(RoleManager.ROLE_HOME) && !held }
            ?.createRequestRoleIntent(RoleManager.ROLE_HOME)
    }

    /** Takes Autobahn off the list. If it was the home app, Android goes back to another one by itself. */
    fun withdraw() = enable(false)

    private fun enable(on: Boolean) = context.packageManager.setComponentEnabledSetting(
        alias,
        if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
        PackageManager.DONT_KILL_APP,
    )

    companion object {
        /** Where a person chooses the home app without being asked, also after Android stopped asking. */
        fun settings(): Intent = Intent(Settings.ACTION_HOME_SETTINGS)

        fun isHome(intent: Intent?): Boolean = intent?.hasCategory(Intent.CATEGORY_HOME) == true

        /** To the home app's own task, whichever app that is. */
        fun goHome(): Intent =
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/**
 * Keeps one dashboard on the phone. Android gives a home app a task of its own, so as the home app Autobahn could be
 * open twice, there and in the task its icon opened, each with every window. Main thread.
 */
internal object OneDashboard {
    enum class Start { STAY, GO_TO_HOME }

    private val open: MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap())

    /** What a starting activity does: only the one in the home task stays while Autobahn is the home app. */
    fun startOf(isHome: Boolean, homeAppHeld: Boolean): Start =
        if (homeAppHeld && !isHome) Start.GO_TO_HOME else Start.STAY

    /** [activity] shows the dashboard now; any other that did is closed. */
    fun stays(activity: Activity) {
        // Never one that is gone: an activity that Android recreated shares its place in the task with the new one.
        open.filter { it !== activity && !it.isFinishing && !it.isDestroyed }.forEach {
            // Started again in the task it is in, by a notification for example: removing that task would close both.
            if (it.taskId == activity.taskId) it.finish() else it.finishAndRemoveTask()
        }
        open.clear()
        open += activity
    }
}
