// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Excerpts of real API 37 emulator output (2026-12-19), shortened; the probe just started on display 2. */
class TouchDiagnosticsTest {
    private val probe = "dev.quantumbagel.autobahn.probe"

    private val inputWhileSplash = """
Input Dispatcher State:
  FocusedApplications:
    displayId=2, name='ActivityRecord{69204624 u0 dev.quantumbagel.autobahn.probe/.EmbeddableActivity t77}', dispatchingTimeout=5000ms
    displayId=0, name='ActivityRecord{81561027 u0 dev.quantumbagel.autobahn.windows.test/dev.quantumbagel.autobahn.windows.PaneTestActivity t76}', dispatchingTimeout=60000ms
  FocusedWindows: <none>
  FocusRequests:
    displayId=2, name='14e2068 dev.quantumbagel.autobahn.probe/dev.quantumbagel.autobahn.probe.EmbeddableActivity' result='NOT_VISIBLE'
    displayId=0, name='c8975cd dev.quantumbagel.autobahn.windows.test/dev.quantumbagel.autobahn.windows.PaneTestActivity' result='NOT_FOCUSABLE'
  Pointer Capture Mode Requested: UNCAPTURED
    Windows:
      0: name=PointerEventDispatcherOverlay2, id=119, displayId=2, inputConfig=NOT_FOCUSABLE | TRUSTED_OVERLAY | SPY | DO_NOT_PILFER, alpha=1, frame=[0,0][0,0], globalScale=1, ownerPid=611
      1: name=54c9a1 Splash Screen dev.quantumbagel.autobahn.probe, id=125, displayId=2, inputConfig=NOT_FOCUSABLE | NOT_TOUCHABLE, alpha=1, frame=[3,0][531,440], globalScale=1, ownerPid=879
      2: name=14e2068 dev.quantumbagel.autobahn.probe/dev.quantumbagel.autobahn.probe.EmbeddableActivity, id=129, displayId=2, inputConfig=NOT_VISIBLE, alpha=0.807129, frame=[22,0][22,0], globalScale=1, ownerPid=2318
""".trimIndent()

    private val inputReady = """
  FocusedWindows:
    displayId=2, name='14e2068 dev.quantumbagel.autobahn.probe/dev.quantumbagel.autobahn.probe.EmbeddableActivity'
  FocusRequests:
    displayId=2, name='14e2068 dev.quantumbagel.autobahn.probe/dev.quantumbagel.autobahn.probe.EmbeddableActivity' result='OK'
      2: name=14e2068 dev.quantumbagel.autobahn.probe/dev.quantumbagel.autobahn.probe.EmbeddableActivity, id=129, displayId=2, inputConfig=0x0, alpha=1, frame=[0,0][528,440], globalScale=1, ownerPid=2318
"""

    private val windowsWhileSplash = """
WINDOW MANAGER WINDOWS (dumpsys window windows)
  Window #0 Window{54c9a1 u0 Splash Screen dev.quantumbagel.autobahn.probe}:
    mDisplayId=2 taskId=77 mSession=Session{3f9d17f 879:u0a10121} mClient=android.os.BinderProxy@65afe08
    mAttrs={(0,0)(fillxfill) sim={adjust=pan} layoutInDisplayCutoutMode=always ty=APPLICATION_STARTING fmt=TRANSLUCENT wanim=0x103030d
  Window #1 Window{14e2068 u0 dev.quantumbagel.autobahn.probe/dev.quantumbagel.autobahn.probe.EmbeddableActivity}:
    mDisplayId=2 taskId=77 mSession=Session{fe6c505 2318:u0a10157} mClient=android.os.BinderProxy@331e78b
    mAttrs={(0,0)(fillxfill) ty=BASE_APPLICATION fmt=TRANSPARENT
"""

    @Test
    fun whileTheSplashIsUpTheAppWindowIsNotVisibleAndNothingHasFocus() {
        val i = TouchDiagnostics.parseInput(inputWhileSplash, 2, probe)
        assertNull(i.focusedWindow)
        assertEquals("NOT_VISIBLE", i.focusRequest)
        assertEquals("NOT_VISIBLE [22,0][22,0]", i.appWindow)
        assertEquals(
            listOf(
                "Splash Screen dev.quantumbagel.autobahn.probe {NOT_FOCUSABLE | NOT_TOUCHABLE [3,0][531,440]}",
                "dev.quantumbagel.autobahn.probe/dev.quantumbagel.autobahn.probe.EmbeddableActivity {NOT_VISIBLE [22,0][22,0]}",
            ),
            i.windows,
        )
        assertEquals(
            "Splash Screen dev.quantumbagel.autobahn.probe",
            TouchDiagnostics.startingWindow(windowsWhileSplash, 2)
        )
        assertNull("another display", TouchDiagnostics.startingWindow(windowsWhileSplash, 3))
    }

    @Test
    fun whenReadyTheAppWindowIsFocusedAndTouchable() {
        val i = TouchDiagnostics.parseInput(inputReady, 2, probe)
        assertEquals(
            "dev.quantumbagel.autobahn.probe/dev.quantumbagel.autobahn.probe.EmbeddableActivity",
            i.focusedWindow
        )
        assertEquals("OK", i.focusRequest)
        assertEquals("0x0 [0,0][528,440]", i.appWindow)
        assertNull(
            "the other display's request is not this one's",
            TouchDiagnostics.parseInput(inputReady, 0, probe).focusRequest
        )
    }

    @Test
    fun unknownTextGivesNullsNotExceptions() {
        val i = TouchDiagnostics.parseInput("nothing useful\n", 2, probe)
        assertEquals(TouchDiagnostics.Input(null, null, null, emptyList()), i)
        assertNull(TouchDiagnostics.startingWindow("", 2))
        assertNull(TouchDiagnostics.parseInput(inputReady, 2, null).appWindow)
    }

    @Test
    fun notReadyWhileTheSplashIsUpReadyWhenTheWindowTakesTouches() {
        val early = TouchDiagnostics.readiness(inputWhileSplash, 2, probe)
        assertEquals(false, early.ready)
        assertEquals("a starting window is on the display (Splash Screen $probe {NOT_FOCUSABLE | NOT_TOUCHABLE [3,0][531,440]})", early.reason)
        val noSplash = inputWhileSplash.lines().filter { !it.contains("Splash Screen") }.joinToString("\n")
        assertEquals(false, TouchDiagnostics.readiness(noSplash, 2, probe).ready)
        assertEquals(true, TouchDiagnostics.readiness(inputReady, 2, probe).ready)
        assertEquals("another app's window is not this one", false, TouchDiagnostics.readiness(inputReady, 2, "com.android.deskclock").ready)
        assertEquals("unreadable: not a reason to block", null, TouchDiagnostics.readiness("FocusedWindows: <none>", 2, probe).ready)
    }

    @Test
    fun aWindowThatIsStillMovingIsNotReadyUntilItIsAtRest() {
        val moving = inputReady.replace("frame=[0,0][528,440]", "frame=[14,0][542,440]")
        val first = TouchDiagnostics.readiness(moving, 2, probe, 528, 440, previousFrame = "[46,0][574,440]")
        assertEquals(false, first.ready)
        assertEquals("the app's window is still moving ([14,0][542,440])", first.reason)
        assertEquals("[14,0][542,440]", first.frame)
        assertEquals("unchanged since the last look: at rest", true, TouchDiagnostics.readiness(moving, 2, probe, 528, 440, "[14,0][542,440]").ready)
        assertEquals("the whole display: at rest at once", true, TouchDiagnostics.readiness(inputReady, 2, probe, 528, 440, null).ready)
        assertEquals("[0,0][528,440]", TouchDiagnostics.frameOf("0x0 [0,0][528,440]"))
        assertNull(TouchDiagnostics.frameOf("0x0"))
    }

    /** Real API 37 output 100 ms after the probe's display was resized from 370x330 to 370x440 (shortened). */
    private val inputAfterResize = """
      0: name=transition snapshot: Display{#2857 state=ON size=370x440 ROTATION_0}#110370, id=110370, displayId=2857, inputConfig=NO_INPUT_CHANNEL, alpha=1, frame=[0,0][370,330], globalScale=1, touchableRegion=<empty>
      1: name=PointerEventDispatcherOverlay2857, id=110346, displayId=2857, inputConfig=NOT_FOCUSABLE | TRUSTED_OVERLAY | SPY | DO_NOT_PILFER, alpha=1, frame=[0,0][0,0], globalScale=1
      2: name=transition snapshot: Display{#2857 state=ON size=370x330 ROTATION_0}#110367, id=110367, displayId=2857, inputConfig=NO_INPUT_CHANNEL, alpha=1, frame=[0,0][370,440], globalScale=1, touchableRegion=<empty>
      3: name=8f7ab5d dev.quantumbagel.autobahn.probe/dev.quantumbagel.autobahn.probe.EmbeddableActivity, id=110356, displayId=2857, inputConfig=0x0, alpha=1, frame=[0,0][370,330], globalScale=1
      4: name=211714c ActivityRecordInputSink dev.quantumbagel.autobahn.probe/.EmbeddableActivity, id=110361, displayId=2857, inputConfig=NO_INPUT_CHANNEL | NOT_FOCUSABLE | NOT_TOUCHABLE, alpha=1, frame=[0,0][0,0], globalScale=1
"""

    @Test
    fun aResizedDisplayIsReadyOnlyWithoutSnapshotsAndAtRest() {
        val covered = TouchDiagnostics.readiness(inputAfterResize, 2857, probe, 370, 440, "[0,0][370,330]")
        assertEquals(false, covered.ready)
        assertEquals("transition snapshot covers the display", covered.reason)
        val noSnapshot = inputAfterResize.lines().filter { !it.contains("transition snapshot") }.joinToString("\n")
        assertEquals("the old frame, first look: still moving", false, TouchDiagnostics.readiness(noSnapshot, 2857, probe, 370, 440, null).ready)
        assertEquals(true, TouchDiagnostics.readiness(noSnapshot.replace("frame=[0,0][370,330]", "frame=[0,0][370,440]"), 2857, probe, 370, 440, null).ready)
        val below = TouchDiagnostics.parseInput(noSnapshot, 2857, probe).windows
        assertNull("the input sink below the app's window covers nothing", TouchDiagnostics.coveringSink(below, probe))
    }

    // ------------------------------------------------------------------------------------------------ variants (#3)

    private val act = "$probe/$probe.EmbeddableActivity"

    /** The same ready window as other builds print it. */
    private val variants = mapOf(
        "AOSP 17 (as observed)" to "      2: name=14e2068 $act, id=129, displayId=2, inputConfig=0x0, alpha=1, frame=[0,0][528,440], globalScale=1, ownerPid=2318",
        "AOSP 14 quoted names" to "      2: name='14e2068 $act', id=129, displayId=2, inputConfig=0x0, alpha=1.00, frame=[0,0][528,440], globalScale=1.000000, applicationInfo.name=, applicationInfo.packageName=$probe, ownerPid=2318",
        "AOSP 15 fields reordered" to "      2: name='14e2068 $act', id=129, displayId=2, inputConfig=0x0, alpha=1.00, frame=[0,0][528,440], globalScale=1.000000, touchableRegion=[0,0][528,440], ownerPid=2318, ownerUid=10157",
        "an extra field" to "      2: name=14e2068 $act, id=129, displayId=2, layerStack=2, inputConfig=0x0, alpha=1, frame=[0,0][528,440], globalScale=1",
        "Window{} names" to "      2: name=Window{14e2068 u0 $act}, id=129, displayId=2, inputConfig=0x0, alpha=1, frame=[0,0][528,440], globalScale=1",
        "AOSP 13 (no inputConfig)" to "      2: name='14e2068 $act', displayId=2, portalToDisplayId=-1, paused=false, focusable=true, hasWallpaper=false, visible=true, alpha=1.00, flags=0x81810120, type=BASE_APPLICATION, frame=[0,0][528,440], globalScale=1.000000",
    )

    @Test
    fun item3_theParserReadsTheVariantsOfOtherBuilds() {
        for ((what, line) in variants) {
            val dump = "    Windows:\n$line\n"
            val r = TouchDiagnostics.readiness(dump, 2, probe, 528, 440)
            assertEquals("$what: ${r.reason}", true, r.ready)
            assertEquals(what, "[0,0][528,440]", TouchDiagnostics.parseInput(dump, 2, probe).appWindow?.let(TouchDiagnostics::frameOf))
            val hidden = TouchDiagnostics.readiness(
                dump.replace("inputConfig=0x0", "inputConfig=NOT_VISIBLE").replace("visible=true", "visible=false"), 2, probe, 528, 440,
            )
            assertEquals("$what, not visible", false, hidden.ready)
        }
    }

    /** One UI-like: display 0 full of launcher and multi-window roots, a pane display 68 with the hosted app. */
    private val samsungLike = """
Input Dispatcher State:
  FocusedDisplayId: 0
  FocusedWindows:
    displayId=0, name='a1b2c3d com.sec.android.app.launcher/com.sec.android.app.launcher.activities.LauncherActivity'
    displayId=68, name='14e2068 $act'
  FocusRequests:
    displayId=68, name='14e2068 $act' result='OK'
    Windows:
      0: name='PointerEventDispatcherOverlay0', id=10, displayId=0, inputConfig=NOT_FOCUSABLE | TRUSTED_OVERLAY | SPY, alpha=1.00, frame=[0,0][0,0], globalScale=1.000000
      1: name='StatusBar', id=11, displayId=0, inputConfig=NOT_FOCUSABLE | TRUSTED_OVERLAY, alpha=1.00, frame=[0,0][2560,96], globalScale=1.000000
      2: name='a1b2c3d com.sec.android.app.launcher/com.sec.android.app.launcher.activities.LauncherActivity', id=12, displayId=0, inputConfig=0x0, alpha=1.00, frame=[0,0][2560,1600], globalScale=1.000000, isSamsungSpecific=true
      3: name='e1e1e1e SplitRoot', id=13, displayId=0, inputConfig=NOT_TOUCHABLE | NO_INPUT_CHANNEL, alpha=1.00, frame=[0,0][2560,1600], globalScale=1.000000
      4: name='PointerEventDispatcherOverlay68', id=20, displayId=68, inputConfig=NOT_FOCUSABLE | TRUSTED_OVERLAY | SPY, alpha=1.00, frame=[0,0][0,0], globalScale=1.000000
      5: name='14e2068 $act', id=21, displayId=68, inputConfig=0x0, alpha=1.00, frame=[0,0][1200,900], globalScale=1.000000, dexMode=false
      6: name='0f0f0f0 Desk', id=22, displayId=680, inputConfig=0x0, alpha=1.00, frame=[0,0][10,10], globalScale=1.000000
"""

    @Test
    fun item3_aSamsungLikeDumpIsReadForThePaneDisplayOnly() {
        assertEquals(true, TouchDiagnostics.readiness(samsungLike, 68, probe, 1200, 900).ready)
        val i = TouchDiagnostics.parseInput(samsungLike, 68, probe)
        assertEquals(act, i.focusedWindow)
        assertEquals("OK", i.focusRequest)
        assertEquals("display 680 is not display 68", 1, i.windows.size)
        assertEquals(false, TouchDiagnostics.readiness(samsungLike, 68, "com.sec.android.app.launcher", 1200, 900).ready)
    }

    @Test
    fun item3_noLineOfThePaneDisplayIsUnknownNotNotReady() {
        assertNull("another display only", TouchDiagnostics.readiness(samsungLike, 69, probe, 1200, 900).ready)
        assertNull("a format whose window lines this parser does not see", TouchDiagnostics.readiness("Windows:\n  #5 $act display 68 touchable\n", 68, probe).ready)
        assertNull("no state on the lines", TouchDiagnostics.readiness("      5: name=x $act, id=1, displayId=68, frame=[0,0][1,1]\n", 68, probe).ready)
    }

    @Test
    fun theCaptureNamesPackagesNeverActivitiesOrOtherWindowTitles() {
        val c = TouchDiagnostics.capture(samsungLike, 68, probe)
        assertTrue(c, c.contains("$probe/…"))
        assertTrue(c, !c.contains("EmbeddableActivity") && !c.contains("LauncherActivity"))
        assertTrue(c, c.contains("fields name,id,displayId,inputConfig,alpha,frame,globalScale,dexMode"))
        assertTrue(c, c.contains("readiness true"))
        val zero = TouchDiagnostics.capture(samsungLike, 0, null)
        assertTrue(zero, zero.contains("<other window>") && !zero.contains("StatusBar"))
    }

    @Test
    fun item13_whetherAMovedAppIsStillListedOnTheOldDisplay() {
        assertEquals(true, TouchDiagnostics.listedOn(samsungLike, 68, probe))
        assertEquals(false, TouchDiagnostics.listedOn(samsungLike, 0, probe))
        assertNull(TouchDiagnostics.listedOn("nothing", 0, probe))
    }
}
