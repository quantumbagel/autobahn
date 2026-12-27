// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.os.Build

/**
 * E1: embedding opt-in census of every launchable activity.
 *
 * Package visibility: the library manifest carries a `<queries>` element for `MAIN`/`LAUNCHER`, which is
 * what makes `queryIntentActivities` return other apps' launcher activities without the restricted
 * QUERY_ALL_PACKAGES permission. Further `<queries>` intents expose which apps offer a media-browser,
 * Media3 or car-app service.
 *
 * The opt-in bit is `ActivityInfo.flags & 0x80000000` (`FLAG_ALLOW_EMBEDDED`, a hidden constant whose
 * value we hard-code; reading the public `flags` field is not a hidden-API call). The untrusted
 * Activity-Embedding bit is the public `FLAG_ALLOW_UNTRUSTED_ACTIVITY_EMBEDDING`. `resizeMode` is not
 * exposed through the public `ActivityInfo` API, so it is recorded as unavailable instead of being read by reflection.
 *
 * Outcome meaning: SUPPORTED = the census itself worked. Per-target verdicts are in [ExperimentResult.children].
 */
class CensusExperiment : BaseExperiment("E1", "Embedding opt-in census of launchable activities") {
    override fun execute(context: Context, b: ResultBuilder) {
        val pm = context.packageManager
        b.api = "PackageManager.queryIntentActivities(MAIN+LAUNCHER) ; ActivityInfo.flags & 0x80000000 ; " +
                "ActivityInfo.flags & FLAG_ALLOW_UNTRUSTED_ACTIVITY_EMBEDDING ; ActivityInfo.getKnownActivityEmbeddingCerts() ; " +
                "PackageManager.queryIntentServices(MediaBrowserService | Media3 | CarAppService)"

        val browserPackages = servicePackages(context, "android.media.browse.MediaBrowserService")
        val media3Packages = servicePackages(context, "androidx.media3.session.MediaLibraryService") +
                servicePackages(context, "androidx.media3.session.MediaSessionService")
        val carAppPackages = servicePackages(context, "androidx.car.app.CarAppService")

        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val rows = pm.queryIntentActivities(launcher, 0).map { resolve ->
            val info = resolve.activityInfo
            val flags = info.flags
            val knownCerts =
                if (Build.VERSION.SDK_INT >= 33) info.knownActivityEmbeddingCerts.size.toString() else "n/a (API<33)"
            mapOf(
                "package" to info.packageName,
                "activity" to info.name,
                "label" to resolve.loadLabel(pm).toString(),
                "systemApp" to ((info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0).toString(),
                "targetSdk" to (info.applicationInfo?.targetSdkVersion ?: -1).toString(),
                "allowEmbedded" to (flags and ALLOW_EMBEDDED_BIT != 0).toString(),
                "allowUntrustedEmbedding" to (flags and ActivityInfo.FLAG_ALLOW_UNTRUSTED_ACTIVITY_EMBEDDING != 0).toString(),
                "knownEmbeddingCerts" to knownCerts,
                "resizeMode" to "not exposed by public API",
                "launchMode" to info.launchMode.toString(),
                "mediaBrowserService" to (info.packageName in browserPackages).toString(),
                "media3Service" to (info.packageName in media3Packages).toString(),
                "carAppService" to (info.packageName in carAppPackages).toString(),
            )
        }.sortedBy { it["package"] }
        b.records += rows

        val optedIn = rows.filter { it["allowEmbedded"] == "true" }
        val thirdPartyOptedIn = optedIn.filter { it["package"] != Targets.PROBE_PACKAGE }
        b.observe("launchableActivities", rows.size)
        b.observe("allowEmbeddedCount", optedIn.size)
        b.observe("allowEmbeddedPackages", optedIn.joinToString { it["package"]!! })
        b.observe(
            "otherAppsOptedIn",
            thirdPartyOptedIn.joinToString { "${it["package"]}/${it["activity"]}" }.ifEmpty { "none" })
        b.observe("untrustedEmbeddingCount", rows.count { it["allowUntrustedEmbedding"] == "true" })
        b.observe("mediaBrowserServicePackages", browserPackages.sorted().joinToString())
        b.observe("media3ServicePackages", media3Packages.sorted().joinToString().ifEmpty { "none" })
        b.observe("carAppServicePackages", carAppPackages.sorted().joinToString().ifEmpty { "none" })
        b.outcome = Outcome.SUPPORTED

        for (target in listOf(
            Targets.clock(context),
            Targets.map(context),
            Targets.amazonMusic(context),
            Targets.moonfin(context),
            Targets.probeEmbeddable(context),
            Targets.probePlain(context)
        )) {
            b.children += targetVerdict(context, target, rows)
        }
    }

    private fun targetVerdict(context: Context, target: Target, rows: List<Map<String, String>>): ExperimentResult {
        val child = ResultBuilder("E1/${target.key}", "Census row for ${target.label}")
        child.targetPackage = target.packageName
        child.api = "see parent E1"
        child.observe("resolvedBy", target.resolvedBy)
        if (!target.installed) {
            child.outcome = Outcome.TARGET_NOT_INSTALLED
            return child.build()
        }
        val mine = rows.filter { it["package"] == target.packageName }
        child.records += mine
        val isProbe = target.packageName == Targets.PROBE_PACKAGE
        val wanted = if (isProbe) mine.filter { it["activity"] == target.launchIntent?.component?.className } else mine
        val optsIn = wanted.any { it["allowEmbedded"] == "true" }
        child.observe("activitiesChecked", wanted.joinToString { it["activity"]!! })
        child.observe("optsInToEmbedding", optsIn)
        child.observe("untrustedActivityEmbedding", wanted.any { it["allowUntrustedEmbedding"] == "true" })
        child.observe("mediaBrowserService", wanted.any { it["mediaBrowserService"] == "true" })
        child.outcome = when {
            isProbe && optsIn -> Outcome.COOPERATING_ONLY
            optsIn -> Outcome.SUPPORTED
            else -> Outcome.BLOCKED
        }
        if (isProbe && !optsIn) child.observe("note", "control activity, expected not to opt in")
        if (context.packageManager.getLaunchIntentForPackage(target.packageName!!) == null) child.observe(
            "launchIntent",
            "none"
        )
        return child.build()
    }

    private fun servicePackages(context: Context, action: String): Set<String> =
        context.packageManager.queryIntentServices(Intent(action), 0).mapNotNull { it.serviceInfo?.packageName }.toSet()

    private companion object {
        /** `ActivityInfo.FLAG_ALLOW_EMBEDDED` (hidden constant), as an Int bit. */
        const val ALLOW_EMBEDDED_BIT = 0x80000000.toInt()
    }
}
