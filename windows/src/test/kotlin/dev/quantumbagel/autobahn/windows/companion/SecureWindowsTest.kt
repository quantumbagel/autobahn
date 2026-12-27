// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The secure flag in `dumpsys window windows`. The header lines follow the API 37 excerpt in [TouchDiagnosticsTest]; the
 * `fl=` lines are synthetic, after AOSP's `WindowManager.LayoutParams.toString` (names since Android 9, a number before).
 */
class SecureWindowsTest {
    private val app = "com.example.bank"

    private fun window(
        n: Int, title: String, flags: String, display: Int = 5, surface: Boolean = true, type: String = "BASE_APPLICATION",
    ) = """
  Window #$n Window{14e206$n u0 $title}:
    mDisplayId=$display rootTaskId=77 mSession=Session{fe6c505 2318:u0a10157} mClient=android.os.BinderProxy@331e78b
    mOwnerUid=10157 showForAllUsers=false package=${title.substringBefore('/')} appop=NONE
    mAttrs={(0,0)(fillxfill) sim={adjust=pan} ty=$type fmt=TRANSPARENT wanim=0x103030d
      $flags
      pfl=NO_MOVE_ANIMATION SECURE_LOOKALIKE FIT_INSETS_CONTROLLED}
    mHasSurface=$surface isReadyForDisplay()=$surface"""

    private fun dump(vararg windows: String) = "WINDOW MANAGER WINDOWS (dumpsys window windows)" + windows.joinToString("") + "\n"

    private val open = "fl=LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR HARDWARE_ACCELERATED"
    private val secret = "fl=LAYOUT_IN_SCREEN SECURE HARDWARE_ACCELERATED"

    @Test
    fun theWindowsOwnFlagDecides() {
        assertEquals(true, SecureWindows.look(dump(window(0, "$app/$app.Login", secret)), 5, app))
        assertEquals(false, SecureWindows.look(dump(window(0, "$app/$app.Login", open)), 5, app))
        assertEquals("the only flag", true, SecureWindows.look(dump(window(0, "$app/.A", "fl=SECURE")), 5, app))
        assertEquals("other spellings", true, SecureWindows.look(dump(window(0, "$app/.A", "fl=FULLSCREEN|SECURE")), 5, app))
    }

    @Test
    fun aNumberIsReadAsFlagsToo() {
        assertEquals(true, SecureWindows.look(dump(window(0, "$app/.A", "fl=#81812100")), 5, app))
        assertEquals(false, SecureWindows.look(dump(window(0, "$app/.A", "fl=#81810100")), 5, app))
        assertEquals(true, SecureWindows.look(dump(window(0, "$app/.A", "fl=0x2000")), 5, app))
    }

    @Test
    fun onlyTheTopWindowOfThatAppOnThatDisplayCounts() {
        val dialogOver = dump(window(0, "$app/$app.Dialog", open), window(1, "$app/$app.Login", secret))
        assertEquals("a plain dialog can be seen", false, SecureWindows.look(dialogOver, 5, app))
        val elsewhere = dump(window(0, "$app/$app.Login", secret, display = 0), window(1, "$app/$app.List", open))
        assertEquals("the same app on the phone", false, SecureWindows.look(elsewhere, 5, app))
        val another = dump(window(0, "com.other/com.other.A", secret), window(1, "$app/$app.List", open))
        assertEquals(false, SecureWindows.look(another, 5, app))
        assertEquals("display 5 is not 55", null, SecureWindows.look(dump(window(0, "$app/.A", secret, display = 55)), 5, app))
        val lookalike = dump(window(0, "$app.pro/.A", secret))
        assertNull("another package with the same beginning", SecureWindows.look(lookalike, 5, app))
    }

    @Test
    fun aWindowThatIsNotDrawnYetAndASplashSayNothing() {
        assertNull(SecureWindows.look(dump(window(0, "$app/.A", secret, surface = false)), 5, app))
        val splash = window(0, "$app/.Splash", secret, type = "APPLICATION_STARTING")
        assertNull(SecureWindows.look(dump(splash), 5, app))
        assertEquals(false, SecureWindows.look(dump(splash, window(1, "$app/.A", open)), 5, app))
    }

    @Test
    fun textItDoesNotKnowIsNeverCalledSecure() {
        assertNull(SecureWindows.look("", 5, app))
        assertNull(SecureWindows.look("Can't find service: window\n", 5, app))
        assertNull("no flags in it", SecureWindows.look(dump(window(0, "$app/.A", "flags: SECURE")), 5, app))
        assertNull("not a number", SecureWindows.look(dump(window(0, "$app/.A", "fl=#zz")), 5, app))
        assertEquals("private flags are others", false, SecureWindows.look(dump(window(0, "$app/.A", "fl=")), 5, app))
    }
}
