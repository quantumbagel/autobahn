// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Rect
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.BannerDetail
import dev.quantumbagel.autobahn.banners.bannerSummary
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.banners.openNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A synthetic post and a real Android activity token. Does not enable a listener or post to the shade. */
@RunWith(AndroidJUnit4::class)
class S19_NotificationContextTest {
    @Test
    fun dismissingAndOpeningFromThePagePreserveTheOriginalContext() {
        assumeTrue(Args.flag("syntheticBanner"))
        DeviceLock.requireUnlocked()
        Device.launch().use { scenario ->
            Device.await("Home") { Device.onMain { homeBanners.hasHome } }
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
            var launches = 0
            fun show(answers: List<String> = emptyList()): Rect {
                Device.onMain {
                    homeBanners.clear() // Or the same post again would be no news.
                    homeBanners.post("synthetic", context.packageName, BannerDetail.TEXT, open = { display ->
                        launches++
                        openNotification(context, context.packageName, fixture.contentIntent, display)
                    }, readReply = { if (answers.isEmpty()) null else ({ false }) }, readChoices = { answers }) { summary }
                }
                return Device.scrollToText(source, "Sam: Meet at six")
            }
            try {
                Device.openNotifications()
                Device.swipeAway(show())
                Device.await("dismissed") { Device.onMain { homeBanners.history.value.isEmpty() } }
                show()
                Device.tapNode(Device.string(R.string.home_banner_dismiss))
                Device.await("dismissed by its cross") { Device.onMain { homeBanners.history.value.isEmpty() } }
                assertEquals(0, launches)
                // Reply opens in the page, which scrolls to the last answer. The next post leaves it again.
                val answers = List(12) { "Answer ${it + 1}" }
                show(answers)
                Device.scrollToAndTap(source, Device.string(R.string.home_banner_reply))
                Device.scrollTo(source, answers.last())
                // A press on the row gives its display to the claimed action, which is the phone's own while no window has the app.
                show()
                val monitor = Device.instrumentation.addMonitor(MainActivity::class.java.name, null, false)
                try {
                    Device.onMain {
                        val claim = checkNotNull(homeBanners.consume(homeBanners.history.value.single(), fromHistory = true))
                        checkNotNull(claim.open)(Display.DEFAULT_DISPLAY)
                    }
                    val target = checkNotNull(Device.instrumentation.waitForMonitorWithTimeout(monitor, 4_000))
                    try {
                        Device.await("its window is attached") { Device.onMain { target.window.decorView.display != null } }
                        assertEquals(1, launches)
                        assertEquals(72, target.intent.getIntExtra("fixture_thread", -1))
                        assertEquals(
                            Display.DEFAULT_DISPLAY,
                            Device.onMain { target.window.decorView.display.displayId })
                        assertNull(Device.onMain { homeBanners.visible.value })
                        assertEquals(0, Device.onMain { homeBanners.history.value.size })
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
