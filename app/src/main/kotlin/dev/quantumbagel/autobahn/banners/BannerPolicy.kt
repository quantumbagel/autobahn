// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import android.app.NotificationManager

/** What a display may show of a notification, least first. */
internal enum class BannerDetail { APP, SENDER, TEXT }

/** The person's choice for the car display; [SAME] follows the phone's. */
internal enum class CarBanners(val detail: BannerDetail?) {
    SAME(null), APP(BannerDetail.APP), SENDER(BannerDetail.SENDER), TEXT(BannerDetail.TEXT);

    val names: Boolean get() = this == SENDER || this == TEXT
}

/** What may be done with notifications now. */
internal enum class BannerReach {
    /** Nothing is kept: access is off or gone, or the phone is locked with no car display to show alerts on. */
    NONE,

    /** The phone is locked during a car session: the car display says that something arrived, and from which app. */
    LOCKED,
    OPEN,
}

/** What a post says about itself, without its text. */
internal class BannerStamp(
    /** When its newest message was written, where the app says so. */
    val at: Long? = null,
    /** Its newest message is the person's own. */
    val own: Boolean = false,
    /** It only repeats the person's inline reply, unless its text changed too. */
    val replied: Boolean = false,
    /** The app asks that updates make no noise. */
    val once: Boolean = false,
    /** Posted without any alert. */
    val silent: Boolean = false,
)

/** What is remembered of a notification that was here, to know it again: never its text. */
internal class Seen(val at: Long?, val fingerprint: Int?)

internal enum class Arrival {
    NEW,

    /** A notification that was here says something new. */
    NEWS,

    /** The same again: an app often posts a chat anew when another one changes. */
    REPEAT,
    OWN,
}

/** Only metadata is needed to decide whether to look at any content. */
internal object BannerPolicy {
    /** About a minute of speech. */
    const val MAX_SPOKEN = 1_000
    const val MAX_CHOICES = 3
    private val LINK = Regex("https?://(?:www\\.)?([^/\\s?#]+)\\S*")
    private val NEW_LINE = Regex("(?<![.!?,:;\\s])\\s*[\\r\\n]+\\s*(?=\\S)")
    private const val SKIP_FLAGS = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT or
            Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_NO_CLEAR or Notification.FLAG_LOCAL_ONLY

    /**
     * [started]: the person unlocked the phone at least once since it was switched on. [carGoesOn]: they allowed the car while the
     * phone is locked.
     */
    fun reach(enabled: Boolean, granted: Boolean, started: Boolean, unlocked: Boolean, carSession: Boolean, carGoesOn: Boolean = false) = when {
        !enabled || !granted || !started -> BannerReach.NONE
        unlocked || carSession && carGoesOn -> BannerReach.OPEN
        carSession -> BannerReach.LOCKED
        else -> BannerReach.NONE
    }

    /** What the car display may show. A private notification still needs its own consent, whatever was chosen. */
    fun onCar(choice: CarBanners, visibility: Int, previews: Boolean, includePrivate: Boolean): BannerDetail {
        val wanted = choice.detail ?: if (previews) BannerDetail.TEXT else BannerDetail.APP
        return if (allowsPreview(visibility, true, includePrivate)) wanted else BannerDetail.APP
    }

    fun accepts(
        own: Boolean,
        sameUser: Boolean,
        managedProfile: Boolean,
        clearable: Boolean,
        flags: Int,
        visibility: Int,
        category: String?,
        /** The person lets this app's alerts in although it does not say what kind they are. */
        allowed: Boolean = false,
    ): Boolean {
        if (own || !sameUser || managedProfile) return false
        // A ringing alarm can't be swiped away and stays on its own device, and counts all the same.
        if (category == Notification.CATEGORY_ALARM) {
            if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        } else if (!clearable || flags and SKIP_FLAGS != 0) return false
        // PRIVATE needs separate consent for text. SECRET must not appear at all.
        if (visibility != Notification.VISIBILITY_PUBLIC && visibility != Notification.VISIBILITY_PRIVATE) return false
        return when (category) {
            Notification.CATEGORY_MESSAGE, Notification.CATEGORY_EMAIL, Notification.CATEGORY_SOCIAL,
            Notification.CATEGORY_EVENT, Notification.CATEGORY_REMINDER, Notification.CATEGORY_ALARM,
            Notification.CATEGORY_MISSED_CALL -> true

            null -> allowed
            else -> false
        }
    }

    /** [fingerprint] is of the text, null where it may not be read: then only the app's own word counts. */
    fun arrival(before: Seen?, stamp: BannerStamp, fingerprint: Int?): Arrival {
        val sameText = before?.fingerprint != null && before.fingerprint == fingerprint
        return when {
            stamp.own || (stamp.replied && (before == null || fingerprint == null || sameText)) -> Arrival.OWN
            before == null -> Arrival.NEW
            sameText -> Arrival.REPEAT
            before.fingerprint != null && fingerprint != null -> Arrival.NEWS
            stamp.at != null && before.at != null && stamp.at <= before.at -> Arrival.REPEAT
            else -> Arrival.NEWS
        }
    }

    /** AndroidX marks a notification made with `setSilent` this way. */
    fun silent(group: String?, alertBehavior: Int): Boolean =
        group == "silent" && alertBehavior != Notification.GROUP_ALERT_ALL

    fun allowsPreview(visibility: Int, optedIn: Boolean, includePrivate: Boolean = false): Boolean =
        optedIn && (visibility == Notification.VISIBILITY_PUBLIC ||
                (visibility == Notification.VISIBILITY_PRIVATE && includePrivate))

    /** Keep the sender or subject and the first useful body, without repeating the same title twice. */
    fun summary(title: CharSequence?, vararg bodies: CharSequence?): String? {
        val heading = line(title, 48)
        val body = bodies.firstNotNullOfOrNull { line(it)?.takeUnless { text -> text == heading } }
        return when {
            heading == null -> body
            body == null -> heading
            body.startsWith("$heading:") -> body
            else -> line("$heading: $body")
        }
    }

    /** An app's short answers, as far as they fit a button. A longer one is left out, never cut: it would be sent cut. */
    fun choices(source: Array<out CharSequence>?): List<String> =
        source.orEmpty().take(12).mapNotNull { c -> line(c, 41)?.takeIf { it.length <= 40 } }.distinct().take(MAX_CHOICES)

    /**
     * The whole message as it is read aloud: who, then all of it. A new line is a pause and a link is only its site's
     * name. Past [MAX_SPOKEN] it ends at a word and says [rest].
     */
    fun spoken(title: CharSequence?, body: CharSequence?, rest: String): String? {
        val heading = line(title, 48)
        val whole = words(body, MAX_SPOKEN + 1)?.takeUnless { it == heading }
        val text = when {
            whole == null || whole.length <= MAX_SPOKEN -> whole
            else -> whole.take(whole.lastIndexOf(' ', MAX_SPOKEN).takeIf { it > MAX_SPOKEN / 2 } ?: MAX_SPOKEN)
                .trimEnd { it == ' ' || it.isHighSurrogate() } + "… " + rest
        }
        return when {
            heading == null || text?.startsWith("$heading:") == true -> text
            text == null -> heading
            else -> "$heading: $text"
        }
    }

    /** [body] for the ear: a link is only its site's name, and a new line is a pause. */
    fun words(body: CharSequence?, limit: Int): String? =
        line(body?.take(limit * 4)?.replace(LINK) { it.groupValues[1] }?.replace(NEW_LINE, ". "), limit)

    fun allowsAlert(importance: Int, channelVisibility: Int, suppressed: Boolean): Boolean =
        !suppressed && importance >= NotificationManager.IMPORTANCE_DEFAULT &&
                channelVisibility != Notification.VISIBILITY_SECRET && channelVisibility != Notification.VISIBILITY_PRIVATE

    /** Plain, bounded text for both pixels and accessibility. Never carry spans, newlines or bidi overrides. */
    fun line(source: CharSequence?, limit: Int = 96): String? {
        if (source == null) return null
        val out = StringBuilder(limit)
        var space = false
        for (i in 0 until minOf(source.length, limit * 4)) {
            val c = source[i]
            if (c.isWhitespace() || c.isISOControl()) {
                space = out.isNotEmpty()
            } else if (c !in '\u202a'..'\u202e' && c !in '\u2066'..'\u2069') {
                if (space) out.append(' ')
                space = false
                out.append(c)
                if (out.length >= limit) break
            }
        }
        return out.take(limit).toString().trimEnd { it == ' ' || it.isHighSurrogate() }.ifEmpty { null }
    }
}
