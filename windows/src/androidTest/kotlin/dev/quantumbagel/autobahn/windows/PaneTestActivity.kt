// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import dev.quantumbagel.autobahn.windows.ui.AppWindowsChip
import dev.quantumbagel.autobahn.windows.ui.TurnOnAppWindowsPage
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.Constraints
import dev.quantumbagel.autobahn.windows.pane.AppPane
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneDisplayParams
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import java.util.concurrent.CopyOnWriteArrayList

/** One composed pane: its id, generation, app and rectangle in this window's pixels. */
data class PaneSpec(
    val paneId: Int,
    val generation: Int,
    val target: PaneTarget,
    val rect: Rect,
    val interactionAllowed: Boolean = true,
    val params: PaneDisplayParams = PaneDisplayParams(),
    /** A live gate (`AppPane(interactionAllowedProvider = …)`); when set it alone decides. */
    val gate: (() -> Boolean)? = null,
)

/**
 * Stands in for Autobahn's dashboard: a full-screen window with composed [AppPane]s (from [specs]) and, for tests
 * that use the View directly, a layer for [AppPaneView]s. System bars are hidden so a 480 dp pane fits.
 */
class PaneTestActivity : ComponentActivity() {
    val specs = mutableStateListOf<PaneSpec>()
    val controllers = HashMap<Int, AppPaneController>()
    val events = CopyOnWriteArrayList<PaneEvent>()

    /** The same events with the uptime they arrived at, and every notice. */
    val timedEvents = CopyOnWriteArrayList<Pair<Long, PaneEvent>>()
    val notices = CopyOnWriteArrayList<PaneNotice>()

    /** Called on the main thread with every event as it arrives (tests that must react at once). */
    @Volatile
    var eventHook: ((PaneEvent) -> Unit)? = null
    var guideOpened = 0
    lateinit var viewLayer: FrameLayout
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.DKGRAY) }
        root.addView(ComposeView(this).apply { setContent { Panes() } })
        viewLayer = FrameLayout(this)
        root.addView(viewLayer)
        setContentView(root)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    fun controller(paneId: Int): AppPaneController = controllers.getOrPut(paneId) { AppPaneController() }

    /** The composed pane's view (for reading its state and geometry). */
    fun paneView(paneId: Int): AppPaneView? = controllers[paneId]?.view

    /** When true, the window shows the chip and the turn-on page instead of panes. */
    val showGuide = mutableStateOf(false)

    @Composable
    private fun Panes() {
        if (showGuide.value) {
            val host = WindowHost.get(this)
            val mode by host.mode.collectAsState()
            Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.White)) {
                AppWindowsChip(mode, onClick = {})
                TurnOnAppWindowsPage(host.guide, mode, onTurnOff = { host.stopCompanion() })
            }
            return
        }
        Box(Modifier.fillMaxSize()) {
            for (spec in specs) {
                key(spec.paneId) {
                    AppPane(
                        paneId = spec.paneId,
                        generation = spec.generation,
                        target = spec.target,
                        onOpenGuide = { guideOpened++ },
                        modifier = Modifier.layout { measurable, constraints ->
                            val placeable = measurable.measure(Constraints.fixed(spec.rect.width(), spec.rect.height()))
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                placeable.place(
                                    spec.rect.left,
                                    spec.rect.top
                                )
                            }
                        },
                        interactionAllowed = spec.interactionAllowed,
                        displayParams = spec.params,
                        controller = controller(spec.paneId),
                        onEvent = {
                            events += it
                            timedEvents += android.os.SystemClock.uptimeMillis() to it
                            eventHook?.invoke(it)
                        },
                        onNotice = { notices += it },
                        interactionAllowedProvider = spec.gate,
                    )
                }
            }
        }
    }
}
