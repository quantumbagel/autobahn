// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.bannerSummary
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.banners.openNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A synthetic post and a real Android activity token. Does not enable a listener or post to the shade. */
@RunWith(AndroidJUnit4::class)
class S19_NotificationContextTest {
    @Test
    fun bottomBannerDismissAndOpenPreserveTheOriginalContext() {
        assumeTrue(Args.flag("syntheticBanner"))
        DeviceLock.requireUnlocked()
        Device.launch().use { scenario ->
            Device.await("unrestricted Home") { Device.onMain { homeBanners.hasHome } && !Device.home.drive.homeRestricted }
            val context = Device.app
            val action = PendingIntent.getActivity(
                context, 19, Intent(context, MainActivity::class.java).putExtra("fixture_thread", 72),
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val fixture = Notification.Builder(context, "fixture")
                .setContentTitle("Sam").setContentText("Meet at six").setContentIntent(action).build()
            val summary = fixture.bannerSummary()
            assertEquals("Sam: Meet at six", summary)
            val source = Device.activity(scenario)
            val dismiss = Device.string(R.string.home_banner_dismiss)
            var launches = 0
            fun show() {
                Device.onMain {
                    homeBanners.clear() // Or the same post again would be no news.
                    homeBanners.post("synthetic", context.packageName, true, open = { display ->
                        launches++
                        openNotification(context, context.packageName, fixture.contentIntent, display)
                    }) { summary }
                }
                Device.await("summary shown", 3_000) { Device.texts().any { "Sam: Meet at six" in it } }
            }
            try {
                show()
                Device.tapNode(dismiss)
                Device.await("dismissed") { Device.onMain { homeBanners.visible.value == null } }
                assertEquals(0, launches)
                show()
                val close = Device.awaitNode(dismiss)
                assertTrue(close.centerY() > Device.onMain { source.window.decorView.height } / 2)
                val monitor = Device.instrumentation.addMonitor(MainActivity::class.java.name, null, false)
                try {
                    Device.tap(close.left - Device.dp(48f), close.exactCenterY())
                    val target = checkNotNull(Device.instrumentation.waitForMonitorWithTimeout(monitor, 4_000))
                    try {
                        Device.await("its window is attached") { Device.onMain { target.window.decorView.display != null } }
                        assertEquals(1, launches)
                        assertEquals(72, target.intent.getIntExtra("fixture_thread", -1))
                        assertEquals(
                            Display.DEFAULT_DISPLAY,
                            Device.onMain { target.window.decorView.display.displayId })
                        assertNull(Device.onMain { homeBanners.visible.value })
                    } finally {
                        if (target !== source) Device.onMain { target.finish() }
                    }
                } finally {
                    Device.instrumentation.removeMonitor(monitor)
                }
            } finally {
                action.cancel()
                Device.onMain { homeBanners.clear() }
            }
        }
    }
}
