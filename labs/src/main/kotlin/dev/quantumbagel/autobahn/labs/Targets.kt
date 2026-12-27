// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.util.Locale

/** An app the experiments are about, resolved without any privileged package access. */
data class Target(
    val key: String,
    val label: String,
    /** The package that was found, or the one that was expected when nothing was found (may be null). */
    val packageName: String?,
    val installed: Boolean,
    val launchIntent: Intent?,
    /** How the package was found, e.g. "package name" or "MAIN/LAUNCHER label match". */
    val resolvedBy: String,
)

object Targets {
    const val PROBE_PACKAGE = "dev.quantumbagel.autobahn.probe"
    const val AMAZON_MUSIC_PACKAGE = "com.amazon.mp3"

    /** Moonfin's application id, from `android/app/build.gradle.kts` in github.com/Moonfin-Client/Moonfin-Core (`baseAppId`). */
    val MOONFIN_PACKAGES = listOf("org.moonfin.androidtv", "org.moonfin.androidtv.beta")

    val PROBE_EMBEDDABLE = ComponentName(PROBE_PACKAGE, "$PROBE_PACKAGE.EmbeddableActivity")
    val PROBE_PLAIN = ComponentName(PROBE_PACKAGE, "$PROBE_PACKAGE.PlainActivity")
    val PROBE_MEDIA_SERVICE = ComponentName(PROBE_PACKAGE, "$PROBE_PACKAGE.ProbeMediaService")
    val PROBE_EMBED_SERVICE = ComponentName(PROBE_PACKAGE, "$PROBE_PACKAGE.EmbedService")

    fun isInstalled(context: Context, packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun probe(context: Context, component: ComponentName, key: String, label: String): Target {
        val installed = isInstalled(context, PROBE_PACKAGE)
        return Target(
            key = key,
            label = label,
            packageName = PROBE_PACKAGE,
            installed = installed,
            launchIntent = if (installed) Intent(Intent.ACTION_MAIN).setComponent(component) else null,
            resolvedBy = "own test app, explicit component",
        )
    }

    fun probeEmbeddable(context: Context) =
        probe(context, PROBE_EMBEDDABLE, "probe-embeddable", "Autobahn probe (EmbeddableActivity)")

    fun probePlain(context: Context) = probe(context, PROBE_PLAIN, "probe-plain", "Autobahn probe (PlainActivity)")

    /** The clock: whichever app answers `ACTION_SHOW_ALARMS` (the documented clock entry point). */
    fun clock(context: Context): Target {
        val pkg =
            context.packageManager.queryIntentActivities(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS), 0)
                .firstOrNull()?.activityInfo?.packageName
        return byPackage(context, "clock", "Clock", pkg, "ACTION_SHOW_ALARMS resolution")
    }

    /** A map app: whichever app answers a `geo:` VIEW intent. */
    fun map(context: Context): Target {
        val pkg =
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=coffee")), 0)
                .firstOrNull()?.activityInfo?.packageName
        return byPackage(context, "map", "Map app", pkg, "geo: VIEW resolution")
    }

    fun amazonMusic(context: Context) =
        byPackage(context, "amazon-music", "Amazon Music", AMAZON_MUSIC_PACKAGE, "package name")

    /** Moonfin by its public application id; falls back to a launcher-label match when neither id is installed. */
    fun moonfin(context: Context): Target {
        MOONFIN_PACKAGES.firstOrNull { isInstalled(context, it) }?.let {
            return byPackage(context, "moonfin", "Moonfin", it, "application id from the public repository")
        }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = context.packageManager.queryIntentActivities(launcher, 0)
            .firstOrNull { it.loadLabel(context.packageManager).toString().lowercase(Locale.ROOT).contains("moonfin") }
        return byPackage(
            context,
            "moonfin",
            "Moonfin",
            match?.activityInfo?.packageName ?: MOONFIN_PACKAGES.first(),
            "MAIN/LAUNCHER label match"
        )
    }

    /** The third-party target families from the brief, in matrix order. */
    fun thirdParty(context: Context): List<Target> =
        listOf(clock(context), map(context), amazonMusic(context), moonfin(context))

    private fun byPackage(context: Context, key: String, label: String, pkg: String?, how: String): Target {
        val intent = pkg?.let { context.packageManager.getLaunchIntentForPackage(it) }
        return Target(key, label, pkg, intent != null, intent, how)
    }
}
