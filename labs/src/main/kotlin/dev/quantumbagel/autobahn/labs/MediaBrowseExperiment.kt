// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * E3: browse and search a media app as an ordinary [MediaBrowserCompat] client, and check that searching starts nothing.
 *
 * `MediaBrowserCompat` is used because the platform `MediaBrowser` has no `search`. The probe's service is the control
 * case (it accepts any caller). For Amazon Music and Moonfin the same code runs when they are installed; otherwise
 * the result is TARGET_NOT_INSTALLED and nothing is guessed. No playback command is ever sent: the playback state is
 * read through a [MediaControllerCompat] built from the connected browser's session token, before and after, to show
 * that browsing and searching left it alone.
 */
class MediaBrowseExperiment(private val target: Target) :
    BaseExperiment("E3/${target.key}", "Browse and search ${target.label} as a MediaBrowser client") {
    override fun execute(context: Context, b: ResultBuilder) {
        b.targetPackage = target.packageName
        b.api =
            "new MediaBrowserCompat(context, serviceComponent, callback, null).connect() ; subscribe(rootId, cb) ; " +
                    "search(query, null, SearchCallback) ; new MediaControllerCompat(context, browser.getSessionToken()).getPlaybackState()"
        if (!target.installed) {
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        val isProbe = target.packageName == Targets.PROBE_PACKAGE
        val component = if (isProbe) {
            Targets.PROBE_MEDIA_SERVICE
        } else {
            context.packageManager.queryIntentServices(
                Intent("android.media.browse.MediaBrowserService").setPackage(
                    target.packageName
                ), 0
            )
                .firstOrNull()?.serviceInfo?.let { ComponentName(it.packageName, it.name) }
        }
        if (component == null) {
            b.observe("note", "the app exports no MediaBrowserService that this app can see")
            b.outcome = Outcome.BLOCKED
            return
        }
        b.observe("service", component.flattenToShortString())
        if (isProbe) ProbeClient.reset(context)

        val main = Handler(Looper.getMainLooper())
        val connected = CountDownLatch(1)
        var connectedOk = false
        var browser: MediaBrowserCompat? = null
        main.post {
            browser = MediaBrowserCompat(
                context,
                component,
                object : MediaBrowserCompat.ConnectionCallback() {
                    override fun onConnected() {
                        connectedOk = true
                        connected.countDown()
                    }

                    override fun onConnectionFailed() = connected.countDown()
                    override fun onConnectionSuspended() = Unit
                },
                null,
            ).also { it.connect() }
        }
        val finished = connected.await(10, TimeUnit.SECONDS)
        b.observe("connectCallbackArrived", finished)
        b.observe("connected", connectedOk)
        if (!connectedOk) {
            b.outcome = if (finished) Outcome.BLOCKED else Outcome.INCONCLUSIVE
            disconnect(main, browser)
            return
        }
        val connectedBrowser = browser!!
        try {
            b.observe("rootId", connectedBrowser.root)
            val controller = MediaControllerCompat(context, connectedBrowser.sessionToken)
            val before = stateName(controller.playbackState)
            b.observe("playbackStateBefore", before)

            val children = awaitChildren(main, connectedBrowser, connectedBrowser.root)
            b.observe("rootChildren", children ?: "no answer")

            val hits = search(main, connectedBrowser, "sweep")
            val none = search(main, connectedBrowser, "twenty one pilots")
            b.observe("search[sweep]", hits ?: "no answer")
            b.observe("search[twenty one pilots]", none ?: "no answer")
            Thread.sleep(500)
            val after = stateName(controller.playbackState)
            b.observe("playbackStateAfter", after)
            b.observe("playbackUnchangedBySearch", before == after)
            if (isProbe) {
                val s = ProbeClient.state(context, "media")
                b.observe("probeSawCaller", s?.get("lastCaller"))
                b.observe("probeSearchCount", s?.get("searchCount"))
                b.observe("probePlaybackState", s?.get("playbackState"))
            }
            val gotResults = hits != null && hits != "error" && !hits.startsWith("0 ")
            b.outcome = when {
                isProbe && gotResults && before == after && none?.startsWith("0 ") == true -> Outcome.COOPERATING_ONLY
                isProbe -> Outcome.INCONCLUSIVE
                gotResults -> Outcome.SUPPORTED
                else -> Outcome.INCONCLUSIVE
            }
        } finally {
            disconnect(main, connectedBrowser)
        }
    }

    private fun disconnect(main: Handler, browser: MediaBrowserCompat?) {
        if (browser != null) main.post { browser.disconnect() }
    }

    private fun stateName(state: PlaybackStateCompat?): String = when (state?.state) {
        null -> "no PlaybackState"
        PlaybackStateCompat.STATE_NONE -> "NONE"
        PlaybackStateCompat.STATE_STOPPED -> "STOPPED"
        PlaybackStateCompat.STATE_PAUSED -> "PAUSED"
        PlaybackStateCompat.STATE_PLAYING -> "PLAYING"
        else -> "STATE_${state.state}"
    }

    private fun awaitChildren(main: Handler, browser: MediaBrowserCompat, parentId: String): String? {
        val latch = CountDownLatch(1)
        var summary: String? = null
        main.post {
            browser.subscribe(
                parentId,
                object : MediaBrowserCompat.SubscriptionCallback() {
                    override fun onChildrenLoaded(
                        parentId: String,
                        children: MutableList<MediaBrowserCompat.MediaItem>
                    ) {
                        summary = describe(children)
                        latch.countDown()
                    }

                    override fun onError(parentId: String) {
                        summary = "error"
                        latch.countDown()
                    }
                },
            )
        }
        latch.await(8, TimeUnit.SECONDS)
        main.post { browser.unsubscribe(parentId) }
        return summary
    }

    private fun search(main: Handler, browser: MediaBrowserCompat, query: String): String? {
        val latch = CountDownLatch(1)
        var summary: String? = null
        main.post {
            browser.search(
                query,
                null,
                object : MediaBrowserCompat.SearchCallback() {
                    override fun onSearchResult(
                        query: String,
                        extras: Bundle?,
                        items: MutableList<MediaBrowserCompat.MediaItem>
                    ) {
                        summary = describe(items)
                        latch.countDown()
                    }

                    override fun onError(query: String, extras: Bundle?) {
                        summary = "error"
                        latch.countDown()
                    }
                },
            )
        }
        latch.await(8, TimeUnit.SECONDS)
        return summary
    }

    private fun describe(items: List<MediaBrowserCompat.MediaItem>): String =
        "${items.size} items" + if (items.isEmpty()) "" else ": " + items.take(5)
            .joinToString("; ") { it.description.title.toString() }
}
