// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BannerPolicyTest {
    private fun accepts(
        own: Boolean = false,
        sameUser: Boolean = true,
        managed: Boolean = false,
        clearable: Boolean = true,
        flags: Int = 0,
        visibility: Int = Notification.VISIBILITY_PUBLIC,
        category: String? = Notification.CATEGORY_MESSAGE,
    ) = BannerPolicy.accepts(own, sameUser, managed, clearable, flags, visibility, category)

    @Test
    fun requiresOptInComponentGrantAndAPhoneThatIsUnlockedOrDrivesACarDisplay() {
        fun reach(enabled: Boolean = true, granted: Boolean = true, started: Boolean = true, unlocked: Boolean = true, car: Boolean = false) =
            BannerPolicy.reach(enabled, granted, started, unlocked, car)
        assertEquals(BannerReach.OPEN, reach())
        assertEquals(BannerReach.OPEN, reach(car = true))
        assertEquals(BannerReach.NONE, reach(unlocked = false))
        assertEquals(BannerReach.LOCKED, reach(unlocked = false, car = true))
        assertEquals(BannerReach.NONE, reach(enabled = false, car = true))
        assertEquals(BannerReach.NONE, reach(granted = false, car = true))
        assertEquals("before the first unlock", BannerReach.NONE, reach(started = false, unlocked = false, car = true))
    }

    @Test
    fun theCarDisplayFollowsThePhoneUntilThePersonChoosesOtherwise() {
        val public = Notification.VISIBILITY_PUBLIC
        val private = Notification.VISIBILITY_PRIVATE
        fun onCar(choice: CarBanners, visibility: Int = public, previews: Boolean = false, includePrivate: Boolean = false) =
            BannerPolicy.onCar(choice, visibility, previews, includePrivate)
        assertEquals(BannerDetail.APP, onCar(CarBanners.SAME))
        assertEquals(BannerDetail.TEXT, onCar(CarBanners.SAME, previews = true))
        assertEquals(BannerDetail.APP, onCar(CarBanners.SAME, private, previews = true))
        assertEquals(BannerDetail.APP, onCar(CarBanners.APP, previews = true))
        assertEquals(BannerDetail.SENDER, onCar(CarBanners.SENDER))
        assertEquals(BannerDetail.TEXT, onCar(CarBanners.TEXT))
        assertEquals("private text needs its own consent", BannerDetail.APP, onCar(CarBanners.TEXT, private))
        assertEquals(BannerDetail.TEXT, onCar(CarBanners.TEXT, private, includePrivate = true))
        assertEquals(BannerDetail.APP, onCar(CarBanners.TEXT, Notification.VISIBILITY_SECRET, includePrivate = true))
    }

    @Test
    fun onlyPersonalPostsFromOtherAppsAndNeverSecretOnes() {
        assertTrue(accepts())
        assertFalse(accepts(own = true))
        assertFalse(accepts(sameUser = false))
        assertFalse(accepts(managed = true))
        assertTrue(accepts(visibility = Notification.VISIBILITY_PRIVATE))
        assertFalse(accepts(visibility = Notification.VISIBILITY_SECRET))
        assertFalse(accepts(visibility = 42))
    }

    @Test
    fun privateMessagesNeedTheirOwnOptInAndSecretTextIsNeverAllowed() {
        assertTrue(BannerPolicy.allowsPreview(Notification.VISIBILITY_PRIVATE, optedIn = true, includePrivate = true))
        assertFalse(BannerPolicy.allowsPreview(Notification.VISIBILITY_PRIVATE, optedIn = false, includePrivate = true))
        assertFalse(BannerPolicy.allowsPreview(Notification.VISIBILITY_SECRET, optedIn = true, includePrivate = true))
        assertFalse(BannerPolicy.allowsPreview(Notification.VISIBILITY_PRIVATE, optedIn = true))
        assertFalse(BannerPolicy.allowsPreview(Notification.VISIBILITY_SECRET, optedIn = true))
        assertFalse(BannerPolicy.allowsPreview(Notification.VISIBILITY_PUBLIC, optedIn = false))
        assertTrue(BannerPolicy.allowsPreview(Notification.VISIBILITY_PUBLIC, optedIn = true))
    }

    @Test
    fun skipsNoiseSummariesAndLocalOnlyPosts() {
        assertFalse(accepts(clearable = false))
        for (flag in listOf(
            Notification.FLAG_GROUP_SUMMARY, Notification.FLAG_FOREGROUND_SERVICE, Notification.FLAG_NO_CLEAR,
            Notification.FLAG_ONGOING_EVENT, Notification.FLAG_LOCAL_ONLY,
        )) assertFalse(accepts(flags = flag or Notification.FLAG_AUTO_CANCEL))
        for (category in listOf(
            null, Notification.CATEGORY_SERVICE, Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_SYSTEM, Notification.CATEGORY_NAVIGATION,
        )) assertFalse(accepts(category = category))
        assertTrue(accepts(category = Notification.CATEGORY_EMAIL, flags = Notification.FLAG_AUTO_CANCEL))
    }

    @Test
    fun respectsRankingAndChannelPrivacy() {
        val normal = NotificationManager.IMPORTANCE_DEFAULT
        val visible = Notification.VISIBILITY_PUBLIC
        assertTrue(BannerPolicy.allowsAlert(normal, visible, suppressed = false))
        assertFalse(BannerPolicy.allowsAlert(NotificationManager.IMPORTANCE_LOW, visible, suppressed = false))
        assertFalse(BannerPolicy.allowsAlert(normal, visible, suppressed = true))
        assertFalse(BannerPolicy.allowsAlert(normal, Notification.VISIBILITY_PRIVATE, suppressed = false))
        assertFalse(BannerPolicy.allowsAlert(normal, Notification.VISIBILITY_SECRET, suppressed = false))
    }

    @Test
    fun summariesPreferTheLatestUsefulMessageAndDoNotDuplicateTheSender() {
        assertEquals("Sam: Almost there", BannerPolicy.summary("Sam", "Almost\nthere", "older"))
        assertEquals("Sam: Hello", BannerPolicy.summary("Sam", "Sam: Hello"))
        assertEquals("Trip: Gate 5", BannerPolicy.summary("Trip", " ", null, "Trip", "Gate 5"))
        assertEquals("Reminder", BannerPolicy.summary("Reminder", null, "Reminder"))
        assertEquals("Body only", BannerPolicy.summary(null, "Body only"))
        assertNull(BannerPolicy.summary(null, "\t", null))
        assertEquals(96, BannerPolicy.summary("Sam", "x".repeat(200))!!.length)
    }

    @Test
    fun boundsPlainTextWithoutSplittingASurrogatePair() {
        assertNull(BannerPolicy.line(null))
        assertNull(BannerPolicy.line(" \n\t\u202e"))
        assertEquals("Meet at six", BannerPolicy.line(" \u202eMeet\n at\t\u0000six  "))
        assertEquals("x".repeat(96), BannerPolicy.line("x".repeat(5000)))
        assertEquals("abc", BannerPolicy.line("abc\ud83d\ude80", limit = 4))
    }

    @Test
    fun hearingAMessageGivesAllOfItNotTheExcerpt() {
        val long = "word ".repeat(150).trim()
        assertEquals("Sam: $long", BannerPolicy.spoken("Sam", long, "The rest is on your phone."))
        assertEquals("Sam: Hi. Call me! Now", BannerPolicy.spoken("Sam", "Hi\n\nCall me!\nNow", ""))
        assertEquals("Sam: Hello", BannerPolicy.spoken("Sam", "Sam: Hello", ""))
        assertEquals("Sam", BannerPolicy.spoken("Sam", " ", ""))
        assertEquals("Body", BannerPolicy.spoken(null, "Body", ""))
        assertNull(BannerPolicy.spoken(null, null, ""))
        assertEquals("Sam: Look example.com now", BannerPolicy.spoken("Sam", "Look https://www.example.com/a?b=c now", ""))
    }

    @Test
    fun aVeryLongMessageEndsAtAWordAndSaysWhereTheRestIs() {
        val spoken = BannerPolicy.spoken("Sam", "word ".repeat(5_000), "The rest is on your phone.")!!
        assertTrue(spoken.length < BannerPolicy.MAX_SPOKEN + 60)
        assertTrue(spoken.endsWith("word\u2026 The rest is on your phone."))
    }

    @Test
    fun alarmsAndMissedCallsCountAlsoWhileTheyRing() {
        val ringing = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR or Notification.FLAG_LOCAL_ONLY or
                Notification.FLAG_FOREGROUND_SERVICE
        assertTrue(accepts(category = Notification.CATEGORY_ALARM, clearable = false, flags = ringing))
        assertFalse(accepts(category = Notification.CATEGORY_ALARM, flags = Notification.FLAG_GROUP_SUMMARY))
        assertFalse(accepts(category = Notification.CATEGORY_ALARM, visibility = Notification.VISIBILITY_SECRET))
        assertTrue(accepts(category = Notification.CATEGORY_MISSED_CALL))
        assertFalse("a call that goes on is not an alert", accepts(category = Notification.CATEGORY_CALL))
    }

    @Test
    fun anAppWithoutACategoryIsLetInOneByOneAndNothingElseWithIt() {
        fun allowed(category: String?, flags: Int = 0, clearable: Boolean = true) = BannerPolicy.accepts(
            own = false, sameUser = true, managedProfile = false, clearable = clearable, flags = flags,
            visibility = Notification.VISIBILITY_PUBLIC, category = category, allowed = true,
        )
        assertTrue(allowed(null))
        assertFalse(allowed(null, flags = Notification.FLAG_ONGOING_EVENT))
        assertFalse(allowed(null, clearable = false))
        for (category in listOf(
            Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_CALL,
        )) assertFalse(allowed(category))
    }

    @Test
    fun aRepeatIsToldFromNewsByTextOrWhereItMayNotBeReadByTime() {
        fun arrival(before: Seen?, at: Long?, fingerprint: Int?, own: Boolean = false, replied: Boolean = false) =
            BannerPolicy.arrival(before, BannerStamp(at, own, replied), fingerprint)
        assertEquals(Arrival.NEW, arrival(null, 1, 7))
        assertEquals(Arrival.REPEAT, arrival(Seen(1, 7), 1, 7))
        assertEquals("a corrected message", Arrival.NEWS, arrival(Seen(1, 7), 1, 8))
        assertEquals(Arrival.NEWS, arrival(Seen(1, 7), 2, 8))
        assertEquals("text hidden, same message", Arrival.REPEAT, arrival(Seen(1, 7), 1, null))
        assertEquals("text hidden, newer message", Arrival.NEWS, arrival(Seen(1, null), 2, null))
        assertEquals("nothing to tell them apart by: shown", Arrival.NEWS, arrival(Seen(null, null), null, null))
        assertEquals(Arrival.OWN, arrival(Seen(1, 7), 2, 8, own = true))
        assertEquals(Arrival.OWN, arrival(Seen(null, 7), null, 7, replied = true))
        assertEquals("an answer to the reply", Arrival.NEWS, arrival(Seen(null, 7), null, 8, replied = true))
    }

    @Test
    fun onlyAndroidXSilentPostsAreSilent() {
        assertTrue(BannerPolicy.silent("silent", Notification.GROUP_ALERT_SUMMARY))
        assertFalse(BannerPolicy.silent("silent", Notification.GROUP_ALERT_ALL))
        assertFalse("the group's summary makes the noise", BannerPolicy.silent("chats", Notification.GROUP_ALERT_SUMMARY))
        assertFalse(BannerPolicy.silent(null, Notification.GROUP_ALERT_CHILDREN))
    }
}
