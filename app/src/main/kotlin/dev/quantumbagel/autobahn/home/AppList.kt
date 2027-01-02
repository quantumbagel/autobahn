// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The apps a launcher would show on this device, by name: the one list behind Home, the settings and the assistant's
 * catalog. It is read when somebody first asks ([list], off the main thread) and from then on again whenever an app is
 * installed, updated or removed ([changed]); [apps] follows it.
 */
class AppList(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val query: () -> List<LaunchableApp>,
) : LaunchableApps {
    private val known = MutableStateFlow<List<LaunchableApp>?>(null)
    private var again: Job? = null

    /** The list on hand is older than the last change. */
    @Volatile
    private var stale = false

    /** Null until it was first asked for. */
    val apps: StateFlow<List<LaunchableApp>?> = known.asStateFlow()

    /** The apps now. It may read them here: not on the main thread. */
    @Synchronized
    override fun list(): List<LaunchableApp> {
        known.value?.takeUnless { stale }?.let { return it }
        var fresh: List<LaunchableApp>
        do {
            // A change while the apps are being read makes them stale again.
            stale = false
            fresh = query().sortedBy { it.label.lowercase() }
        } while (stale)
        known.value = fresh
        return fresh
    }

    /** A manual retry can refresh an empty PackageManager result too. Off the main thread. */
    fun retry(): List<LaunchableApp> {
        stale = true
        return list()
    }

    /**
     * An app came, went or changed. Several such reports belong to one update, so the list is read once they stop;
     * who asks before that gets a fresh one all the same. [then] runs when it is up to date. Main thread.
     */
    fun changed(then: () -> Unit = {}) {
        stale = true
        again?.cancel()
        again = scope.launch(io) {
            delay(TOGETHER_MS)
            if (known.value != null) runCatching { list() }
            then()
        }
    }

    companion object {
        const val TOGETHER_MS = 300L

        /** What the package manager lists for a launcher, without [context]'s own app. */
        fun query(context: Context): List<LaunchableApp> {
            val pm = context.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            return pm.queryIntentActivities(launcher, 0)
                .filter { found ->
                    val app = found.activityInfo
                    // The companion starts nothing that Autobahn itself may not start, so an app without such an entry isn't offered.
                    app.packageName != context.packageName && app.exported &&
                            (app.permission == null || context.checkSelfPermission(app.permission) == PackageManager.PERMISSION_GRANTED)
                }
                .distinctBy { it.activityInfo.packageName }
                .map { found ->
                    val name = found.activityInfo.packageName
                    val category = found.activityInfo.applicationInfo.category
                    LaunchableApp(name, nameOf(found.loadLabel(pm), name), categoryOf(category))
                }
        }

        internal fun categoryOf(category: Int): AppCategory = when (category) {
            ApplicationInfo.CATEGORY_GAME -> AppCategory.GAMES
            ApplicationInfo.CATEGORY_AUDIO -> AppCategory.AUDIO
            ApplicationInfo.CATEGORY_VIDEO -> AppCategory.VIDEO
            else -> AppCategory.OTHER
        }

        internal fun nameOf(label: CharSequence?, packageName: String): String =
            label?.toString()?.takeIf { it.isNotBlank() } ?: packageName

        /** Whether a package broadcast changes the list: an update removes the app only for a moment. */
        internal fun counts(action: String?, replacing: Boolean): Boolean =
            action != Intent.ACTION_PACKAGE_REMOVED || !replacing

        /** Calls [onChange] on the main thread with the package each report is about, null when it is about all of them. */
        fun follow(context: Context, onChange: (String?) -> Unit) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                    if (counts(intent.action, replacing)) onChange(intent.data?.schemeSpecificPart)
                }
            }
            val packages = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                // Also sent when an app or its launcher entry is turned on or off.
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
            ContextCompat.registerReceiver(context, receiver, packages, ContextCompat.RECEIVER_NOT_EXPORTED)
            // The apps' names follow the language.
            val language = IntentFilter(Intent.ACTION_LOCALE_CHANGED)
            ContextCompat.registerReceiver(context, receiver, language, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }
}
