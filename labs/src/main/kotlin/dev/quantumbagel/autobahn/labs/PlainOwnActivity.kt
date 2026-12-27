// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.View

/** An activity of ours with no embedding opt-in; only ever started to see whether Android lets it onto our own display. */
class PlainOwnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(View(this).apply { setBackgroundColor(Color.rgb(32, 16, 16)) })
    }
}

/**
 * E2/own-display-presence: who may put the *first* window on an app-owned virtual display?
 *
 * The desk research says the display's owner may launch its own activities and that other apps' opted-in activities may
 * join once the owner has "a window there". This asks, on a fresh private display each time:
 *  1. our own activity without `allowEmbedded` as the first window;
 *  2. our own activity with `allowEmbedded="true"` as the first window;
 *  3. a Presentation (a non-activity window of ours) first, then our own opted-in activity.
 * A call that returns without a SecurityException counts as accepted; for [AnchorActivity] the resume on the display is
 * also awaited and recorded.
 */
class OwnDisplayPresenceExperiment :
    BaseExperiment("E2/own-display-presence", "Which of our own windows can be the first on our own virtual display") {
    override fun execute(context: Context, b: ResultBuilder) {
        b.targetPackage = context.packageName
        b.api =
            "DisplayManager.createVirtualDisplay(..., OWN_CONTENT_ONLY) ; startActivity(own activity, setLaunchDisplayId(displayId)) ; new Presentation(context, display).show()"

        b.children += case(
            context,
            "own-activity-without-allowEmbedded",
            "own activity, no allowEmbedded, as first window"
        ) { h ->
            h.launch(Intent(context, PlainOwnActivity::class.java))
        }
        b.children += case(
            context,
            "own-activity-with-allowEmbedded",
            "own activity, allowEmbedded=true, as first window"
        ) { h ->
            h.launch(Intent(context, AnchorActivity::class.java))
        }
        b.children += case(
            context,
            "presentation-then-own-activity",
            "Presentation first, then own activity with allowEmbedded=true"
        ) { h ->
            if (!h.launchAnchor()) {
                h.anchorError ?: IllegalStateException("Presentation was not shown")
            } else {
                SystemClock.sleep(500)
                h.launch(Intent(context, AnchorActivity::class.java))
            }
        }
        b.observe("summary", b.children.joinToString("; ") { "${it.title}: ${it.outcome}" })
        b.outcome = when {
            b.children.any { it.outcome == Outcome.SUPPORTED } -> Outcome.SUPPORTED
            b.children.all { it.outcome == Outcome.BLOCKED } -> Outcome.BLOCKED
            else -> Outcome.INCONCLUSIVE
        }
        if (b.outcome == Outcome.SUPPORTED) b.observe(
            "contradictsDeskResearch",
            "at least one own window could be placed; see children"
        )
        b.children += controlDefaultDisplay(context)
    }

    /** Control: the same call shape aimed at the default display, to show the call path itself works. */
    private fun controlDefaultDisplay(context: Context): ExperimentResult {
        val child = ResultBuilder(
            "E2/own-display-presence/control-default-display",
            "control: own opted-in activity with setLaunchDisplayId(0)"
        )
        child.api = "startActivity(AnchorActivity, ActivityOptions.makeBasic().setLaunchDisplayId(0))"
        AnchorSignal.resumedDisplayId = -1
        try {
            context.startActivity(
                Intent(context, AnchorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle(),
            )
            val deadline = SystemClock.uptimeMillis() + 5000
            while (SystemClock.uptimeMillis() < deadline && AnchorSignal.resumedDisplayId != 0) SystemClock.sleep(50)
            child.observe("resumedOnDefaultDisplay", AnchorSignal.resumedDisplayId == 0)
            child.outcome = if (AnchorSignal.resumedDisplayId == 0) Outcome.SUPPORTED else Outcome.INCONCLUSIVE
            AnchorSignal.current?.get()?.let { anchor -> anchor.runOnUiThread { anchor.finishAndRemoveTask() } }
        } catch (t: Throwable) {
            child.exception(t)
            child.outcome = Outcome.INCONCLUSIVE
        }
        return child.build()
    }

    private fun case(
        context: Context,
        key: String,
        title: String,
        attempt: (DisplayHarness) -> Throwable?
    ): ExperimentResult {
        val child = ResultBuilder("E2/own-display-presence/$key", title)
        child.api = "createVirtualDisplay + startActivity/Presentation as described in the title"
        try {
            AnchorSignal.resumedDisplayId = -1
            DisplayHarness(context, publicDisplay = false).use { h ->
                val error = attempt(h)
                child.observe("threw", error != null)
                if (error != null) child.exception(error)
                if (error == null && key != "own-activity-without-allowEmbedded") {
                    child.observe("anchorActivityResumedOnDisplay", h.awaitAnchorActivity(4000))
                }
                child.outcome = when {
                    error is SecurityException -> Outcome.BLOCKED
                    error != null -> Outcome.INCONCLUSIVE
                    else -> Outcome.SUPPORTED
                }
            }
        } catch (t: Throwable) {
            child.exception(t)
            child.outcome = Outcome.INCONCLUSIVE
        }
        return child.build()
    }
}
