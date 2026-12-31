// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.core.net.toUri
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.HostingMode

/** Where Autobahn is drawing right now. Hosting possibilities differ (docs/COMPATIBILITY.md). */
enum class DisplayMode {
    /** The phone's or tablet's own screen. */
    LOCAL,

    /** The car's screen, from Autobahn's own encoded surface. */
    PROJECTED,
}

/** One package as `PackageManager` shows it to Autobahn (visibility comes from the manifest's `<queries>`). */
data class PackageEntry(
    val packageName: String,
    val label: String,
    val launchable: Boolean,
    val mediaBrowserService: Boolean,
    val kind: AppKind? = null,
)

interface PackageSource {
    fun entries(): List<PackageEntry>
}

/** What Autobahn observed when it tried to browse an app's media library. */
enum class MediaBrowsing { ACCEPTED, REFUSED, NOT_TRIED, NO_SERVICE }

/** Observed media-browse outcomes, kept by the media catalog adapter. */
fun interface MediaAcceptance {
    /** True accepted, false refused, null never tried in this process. */
    fun accepted(packageName: String): Boolean?
}

/** Everything the settings screen shows about one app. */
data class AppCapabilities(
    val packageName: String,
    val label: String,
    val hostingModes: Set<HostingMode>,
    val mediaBrowsing: MediaBrowsing,
    val control: ControlAvailability,
    val controlGranted: Boolean,
    val shareGranted: Boolean,
    /** Set when the host's App windows mode exists but cannot run this app in a pane now. */
    val appWindows: AppWindowsHint? = null,
    val kind: AppKind? = null,
) {
    fun toInstalledApp(): InstalledApp = InstalledApp(
        packageName = packageName,
        label = label,
        hostingModes = hostingModes,
        mediaBrowsable = mediaBrowsing == MediaBrowsing.ACCEPTED,
        controlMechanism = (control as? ControlAvailability.Available)?.mechanism,
        kind = kind,
    )
}

/**
 * Installed apps and what Autobahn can honestly do with each, from capability data:
 *
 * - **Hosting** follows docs/COMPATIBILITY.md and the host's [hosting], **read on every call** (App windows can go on
 *   or off at any moment). `EMBEDDED` (the app running in a pane, on the phone or the car picture) only while
 *   [AppPaneHosting.embedded] is available. Local mode adds Android's split screen when the host offers it
 *   ([AppPaneHosting.systemSplit]; simulated on the emulator, unverified on phones). A shortcut always. When the mode
 *   exists but is off or unsupported, [AppCapabilities.appWindows] says so. `MIRROR` is not built.
 * - **Media browsing** is `true` only after the app's media browser service actually accepted Autobahn; exposing a
 *   service is not enough, because many services accept only allow-listed callers.
 * - **Control** comes from the control port (unavailable unless assisted control is on and enabled in Android).
 */
class AndroidAppCatalog(
    private val source: PackageSource,
    private val displayMode: () -> DisplayMode,
    private val acceptance: MediaAcceptance,
    private val control: () -> AppControlPort,
    private val grant: (String, Grant) -> Boolean,
    private val ownPackage: String,
    private val clock: Clock,
    private val cacheMs: Long = 30_000,
    private val hosting: AppPaneHosting = AppPaneHosting.NONE,
    private val versionOf: (String) -> Long = { 0 },
    private val usual: (AppKind) -> String? = { null },
) : AppCatalogPort {
    private var cached: List<PackageEntry>? = null
    private var cachedAt = 0L

    override fun installed(): List<InstalledApp> = capabilities().map { it.toInstalledApp() }

    /** Read now: an update in the middle of a drive counts at once. */
    override fun version(packageName: String): Long = versionOf(packageName)

    override fun usual(kind: AppKind): String? = usual.invoke(kind)

    fun capabilities(): List<AppCapabilities> = entries().map { capabilitiesOf(it) }

    fun capabilitiesOf(e: PackageEntry): AppCapabilities {
        // Read now, never cached: only the package list is cached.
        val embedded = if (e.launchable) hosting.embedded() else EmbeddedPanes.Absent
        val modes = buildSet {
            if (e.launchable) {
                if (embedded == EmbeddedPanes.Available) add(HostingMode.EMBEDDED)
                if (displayMode() == DisplayMode.LOCAL && hosting.systemSplit()) add(HostingMode.SYSTEM_SPLIT)
                add(HostingMode.SHORTCUT)
            }
        }
        val hint = when (embedded) {
            EmbeddedPanes.Off -> AppWindowsHint.OFF
            is EmbeddedPanes.Unsupported -> AppWindowsHint.UNSUPPORTED
            EmbeddedPanes.Available, EmbeddedPanes.Absent -> null
        }
        val browsing = when {
            !e.mediaBrowserService -> MediaBrowsing.NO_SERVICE
            else -> when (acceptance.accepted(e.packageName)) {
                true -> MediaBrowsing.ACCEPTED
                false -> MediaBrowsing.REFUSED
                null -> MediaBrowsing.NOT_TRIED
            }
        }
        return AppCapabilities(
            e.packageName, e.label, modes, browsing, control().availability(e.packageName),
            grant(e.packageName, Grant.CONTROL), grant(e.packageName, Grant.SHARE_SCREEN), hint, e.kind,
        )
    }

    /** Forget the cached package list (the app calls this on package added/removed broadcasts). */
    fun refresh() {
        cached = null
    }

    private fun entries(): List<PackageEntry> {
        val now = clock.nowMillis()
        val c = cached
        if (c != null && now - cachedAt < cacheMs) return c
        return source.entries()
            .filter { it.packageName != ownPackage && (it.launchable || it.mediaBrowserService) }
            .sortedBy { it.label.lowercase() }
            .also {
                cached = it
                cachedAt = now
            }
    }
}

/** One activity or service a `PackageManager` query found: its package and its label. */
data class ResolvedComponent(val packageName: String, val label: String)

/** What the catalog asks `PackageManager`; [AndroidPackageSource] runs it on the platform. */
interface PackageQueries {
    /** `queryIntentActivities(ACTION_MAIN + CATEGORY_LAUNCHER, flags)`. */
    fun launcherActivities(flags: Int): List<ResolvedComponent>

    /** `queryIntentServices(MediaBrowserService, 0)`. */
    fun mediaBrowserServices(): List<ResolvedComponent>

    /** What those are for of which that can be told. */
    fun kinds(packageNames: Collection<String>): Map<String, AppKind> = emptyMap()
}

/** What apps are for: what each, or the store it came from, says. If neither does, what it can do: show a map, or play for others. */
private class AppKindLookup(private val packages: PackageManager) {
    /** Without those that aren't there, or don't tell. Many at once cost hardly more than one. */
    fun of(packageNames: Collection<String>): Map<String, AppKind> {
        val maps by lazy { opening(Intent(Intent.ACTION_VIEW, "geo:0,0?q=0,0".toUri())) }
        val music by lazy {
            opening(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC)) +
                    packages.queryIntentServices(Intent(AndroidPackageSource.MEDIA_BROWSER_SERVICE), 0).map { it.serviceInfo.packageName }
        }
        return packageNames.mapNotNull { name ->
            val kind = when (category(name)) {
                ApplicationInfo.CATEGORY_AUDIO -> AppKind.MUSIC
                ApplicationInfo.CATEGORY_VIDEO -> AppKind.VIDEO
                ApplicationInfo.CATEGORY_MAPS -> AppKind.MAPS
                ApplicationInfo.CATEGORY_GAME -> AppKind.GAMES
                ApplicationInfo.CATEGORY_NEWS -> AppKind.NEWS
                ApplicationInfo.CATEGORY_IMAGE -> AppKind.PHOTOS
                ApplicationInfo.CATEGORY_SOCIAL -> AppKind.SOCIAL
                ApplicationInfo.CATEGORY_UNDEFINED -> if (name in maps) AppKind.MAPS else if (name in music) AppKind.MUSIC else null
                else -> null
            }
            kind?.let { name to it }
        }.toMap()
    }

    private fun category(packageName: String): Int? = try {
        packages.getApplicationInfo(packageName, 0).category
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun opening(intent: Intent): Set<String> = packages.queryIntentActivities(intent, 0).map { it.activityInfo.packageName }.toSet()
}

/**
 * Launcher activities and media browser services, visible through the manifest's `<queries>` (no
 * `QUERY_ALL_PACKAGES`). The launcher query uses **the same flags as Home's own app picker** (`AppContainer`'s
 * `LaunchableApps`: `queryIntentActivities(launcher, 0)`), so "open <app>" sees exactly the apps the person sees.
 * `MATCH_DEFAULT_ONLY`, used before, also requires `CATEGORY_DEFAULT`, which a typical launcher filter does not declare,
 * and so hid most apps (F-04). A host that keeps that list itself passes it as `launcherApps`, so there is only one.
 */
class AndroidPackageSource(private val queries: PackageQueries) : PackageSource {
    /** Looked up once for each app: only another version could say something else. */
    private val kinds = HashMap<String, AppKind?>()

    private fun kindsOf(packageNames: Set<String>): Map<String, AppKind?> {
        val new = packageNames - kinds.keys
        if (new.isNotEmpty()) queries.kinds(new).let { told -> new.forEach { kinds[it] = told[it] } }
        return kinds
    }

    constructor(context: Context, launcherApps: (() -> List<ResolvedComponent>)? = null) :
            this(if (launcherApps == null) PlatformQueries(context) else SharedQueries(launcherApps, PlatformQueries(context)))

    override fun entries(): List<PackageEntry> {
        val launcher = queries.launcherActivities(LAUNCHER_FLAGS)
        val browsers = queries.mediaBrowserServices()
        val labels = LinkedHashMap<String, String>()
        launcher.forEach { labels.getOrPut(it.packageName) { it.label } }
        browsers.forEach { labels.getOrPut(it.packageName) { it.label } }
        val launchable = launcher.map { it.packageName }.toSet()
        val media = browsers.map { it.packageName }.toSet()
        val kinds = kindsOf(labels.keys)
        return labels.map { (pkg, label) -> PackageEntry(pkg, label, pkg in launchable, pkg in media, kinds[pkg]) }
    }

    /** The host's own list of launchable apps, and the platform for the rest. */
    class SharedQueries(private val launcherApps: () -> List<ResolvedComponent>, platform: PackageQueries) :
        PackageQueries by platform {
        override fun launcherActivities(flags: Int): List<ResolvedComponent> = launcherApps()
    }

    private class PlatformQueries(private val context: Context) : PackageQueries {
        private val kinds = AppKindLookup(context.packageManager)

        override fun kinds(packageNames: Collection<String>): Map<String, AppKind> = kinds.of(packageNames)

        override fun launcherActivities(flags: Int): List<ResolvedComponent> {
            val pm = context.packageManager
            return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), flags)
                .map { ResolvedComponent(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        }

        override fun mediaBrowserServices(): List<ResolvedComponent> {
            val pm = context.packageManager
            return pm.queryIntentServices(Intent(MEDIA_BROWSER_SERVICE), 0)
                .map { ResolvedComponent(it.serviceInfo.packageName, it.loadLabel(pm).toString()) }
        }
    }

    companion object {
        const val MEDIA_BROWSER_SERVICE: String = "android.media.browse.MediaBrowserService"

        /** Home's picker's flags: none. */
        const val LAUNCHER_FLAGS: Int = 0
    }
}
