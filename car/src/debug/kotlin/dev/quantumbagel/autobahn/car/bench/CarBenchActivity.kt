// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.bench

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.CarUi
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.link.message.KeyCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Debug-only screen for the in-process bench: start a simulated head unit (wide, compact, or the real-shaped unit, which
 * behaves as the earlier project's evidence says one car did; still simulated, not a car), watch the projected
 * picture's stats, and send taps and keys through the real session. Uses the app's installed car UI if there is one,
 * otherwise a counter. No car and no computer needed (TCP mode needs the desk simulator).
 */
class CarBenchActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var stats: TextView

    private val refresh = object : Runnable {
        override fun run() {
            stats.text = bench?.summary() ?: "Not started. Results here are a SIMULATED receiver, not a car."
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun button(label: String, action: () -> Unit) = column.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
        })
        button("Connect wide (1744×720 in 1920×1080)") { start(HeadUnitProfile.WIDE, CarBench.Mode.IN_MEMORY) }
        button("Connect compact (800×480)") { start(HeadUnitProfile.COMPACT, CarBench.Mode.IN_MEMORY) }
        button("Connect real-shaped (wide, no Home, Talk without release, late focus)") {
            start(HeadUnitProfile.REAL_SHAPED, CarBench.Mode.IN_MEMORY)
        }
        button("Connect over TCP 127.0.0.1:5277 (desk simulator)") { start(HeadUnitProfile.WIDE, CarBench.Mode.TCP) }
        button("Tap picture centre") {
            val b = bench ?: return@button
            val pic = b.profile.visible
            scope.launch { b.sim?.tapFrame(pic.x + pic.width / 2, pic.y + pic.height / 2) }
        }
        button("Back") { scope.launch { bench?.sim?.key(KeyCode.BACK) } }
        button("Home") { scope.launch { bench?.sim?.key(KeyCode.HOME) } }
        button("Talk") { scope.launch { bench?.sim?.key(KeyCode.SEARCH) } }
        button("Unplug") { bench?.unplug() }
        button("Stop") { bench?.stop() }
        stats = TextView(this).apply { setTextIsSelectable(true) }
        column.addView(stats)
        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun start(profile: HeadUnitProfile, mode: CarBench.Mode) {
        val b = bench ?: CarBench(
            applicationContext, scope,
            CarProjection.config?.ui ?: CarUi(content = { BenchCounterScreen(counter) }),
        ).also { bench = it }
        b.profile = profile
        b.mode = mode
        b.connect()
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private companion object {
        // The bench outlives the activity (rotation, leaving the screen); Stop or Unplug ends its session.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val counter = BenchCounterState()

        @Volatile
        var bench: CarBench? = null
    }
}
