// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.web

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.net.toUri
import dev.quantumbagel.autobahn.assistant.port.PageOpener
import dev.quantumbagel.autobahn.assistant.port.PageOpening
import dev.quantumbagel.autobahn.places.ShownWindows
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class Browser(val packageName: String, val label: String)

/**
 * A web page in a browser window of the phone's Home.
 *
 * The browser comes up in its window as any app does. Then Autobahn itself starts it once more, with the address, on that window's
 * display: an ordinary start with none of the companion's rights, which every app may make there because those displays are public. The companion's own link
 * call stays for maps.
 *
 * Not for the car. Android drops such a start without a word unless Autobahn is in front on the phone, and the picture for the car, a private display,
 * doesn't count as that.
 */
internal class PageWindows(
    /** What the phone's Home shows. */
    private val shown: Flow<ShownWindows>,
    /** The person's usual one first. Asks Android, so not on the main thread. */
    private val browsers: () -> List<Browser>,
    private val displayOf: (number: Int, generation: Int) -> Int?,
    /** Opens the app in a window, brings its window back, or gives it more room where it has too little for a page. */
    private val restore: (Browser) -> Unit,
    private val start: (packageName: String, url: String, display: Int) -> Boolean,
    private val main: CoroutineContext,
    private val io: CoroutineContext,
) {
    /** [app]: the browser the person named, else one that is on the screen, else their usual one. */
    suspend fun open(url: String, app: String? = null): PageOpening {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return PageOpening.NotOpened("that isn't a web address")
        val installed = withContext(io) { browsers() }
        val usual = installed.firstOrNull() ?: return PageOpening.NotOpened("there is no browser on this phone")
        val named = app?.let { a -> installed.firstOrNull { it.packageName == a } ?: return PageOpening.NotOpened("that app doesn't open web pages") }
        return withContext(main) {
            val now = shown.first().windows
            val chosen = named ?: installed.firstOrNull { b -> now.any { it.packageName == b.packageName && !it.minimized } } ?: usual
            restore(chosen)
            val window = withTimeoutOrNull(READY_MS) {
                shown.first { s -> s.windows.any { it.packageName == chosen.packageName && it.ready } }
            }?.windows?.first { it.packageName == chosen.packageName && it.ready }
            val display = window?.let { displayOf(it.number, it.generation) }
                ?: return@withContext PageOpening.NotOpened("no browser window came up")
            if (start(chosen.packageName, url, display)) PageOpening.HandedOver(chosen.label) else PageOpening.NotOpened("Android didn't let the browser open it")
        }
    }

    companion object {
        private const val READY_MS = 8_000L

        /** The apps that open any web page, the person's default first. */
        fun browsers(context: Context): List<Browser> {
            val packages = context.packageManager
            fun web(address: Uri) = Intent(Intent.ACTION_VIEW, address).addCategory(Intent.CATEGORY_BROWSABLE)
            // Without a host only those answer that take every address, and not an app that has links to its own site.
            val all = packages.queryIntentActivities(web(Uri.fromParts("https", "", null)), PackageManager.MATCH_ALL).map { it.activityInfo }
                .filter { it.packageName != context.packageName && packages.getLaunchIntentForPackage(it.packageName) != null }.distinctBy { it.packageName }
            val usual = packages.resolveActivity(web("https://www.example.com".toUri()), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            return all.sortedBy { it.packageName != usual }.map { Browser(it.packageName, packages.getApplicationLabel(it.applicationInfo).toString()) }
        }

        fun start(context: Context, packageName: String, url: String, display: Int): Boolean = try {
            val page = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(page, ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle())
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

/** [open] for whoever asks on the phone with Autobahn in front. */
internal class PhonePageOpener(
    private val onCar: () -> Boolean,
    private val inFront: () -> Boolean,
    private val open: suspend (String, String?) -> PageOpening,
) : PageOpener {
    override fun off(): String? = if (onCar()) NOT_IN_THE_CAR else null

    override suspend fun open(url: String, app: String?): PageOpening =
        if (inFront()) open.invoke(url, app) else PageOpening.NotOpened("Autobahn has to be in front on the phone for that")

    companion object {
        const val NOT_IN_THE_CAR = "A web page can't be opened on the car display. Its text can be read out, summed up or shown here instead."
    }
}
