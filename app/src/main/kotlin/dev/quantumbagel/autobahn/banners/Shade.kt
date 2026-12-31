// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.net.Uri
import android.os.Build
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.settings.AndroidSwitch
import dev.quantumbagel.autobahn.assistant.android.settings.CarNeed
import dev.quantumbagel.autobahn.assistant.android.settings.SharedAccess
import dev.quantumbagel.autobahn.assistant.port.Handed
import dev.quantumbagel.autobahn.assistant.port.MessagesPort
import dev.quantumbagel.autobahn.assistant.port.MissedCall
import dev.quantumbagel.autobahn.assistant.port.WaitingConversation
import dev.quantumbagel.autobahn.assistant.port.WaitingLine
import dev.quantumbagel.autobahn.display.AppAlerts
import dev.quantumbagel.autobahn.display.DisplayPreferences
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android's notifications as they are at this moment, while the listener is connected. Nothing of them is kept here. */
internal object Shade {
    /** Those of the person's own profile. Null while Android has not connected the listener. */
    @Volatile
    var look: (() -> List<StatusBarNotification>)? = null
}

/**
 * The messages that wait in the phone's notifications, for the assistant. Each request looks at the notifications anew, so what came
 * before Autobahn started is there too, and nothing is kept. A reply goes out as the page's own does ([directReply]).
 *
 * It has a consent of its own ([BannerAccess.assistant]) and needs none of what a display may show. In a car session the phone's lock
 * makes no difference: the choice of what the car display shows while it is locked is about that page alone.
 */
internal class ShadeMessages(
    private val context: Context,
    private val slot: BannerSlot,
    private val access: BannerAccess = BannerAccess(context),
    private val preferences: DisplayPreferences = DisplayPreferences.get(context),
) : MessagesPort {
    override val off: String?
        get() = when {
            !access.assistant || !access.granted -> R.string.assistant_messages_off
            access.reach(access.assistant) == BannerReach.NONE -> R.string.assistant_messages_locked
            Shade.look == null -> R.string.assistant_messages_not_yet
            else -> null
        }?.let(context::getString)

    /** A notification that is a conversation, and what it says of it. */
    private class Seen(val sbn: StatusBarNotification, val it: WaitingConversation)

    private fun all(): List<Seen> {
        if (off != null) return emptyList()
        return Shade.look?.invoke().orEmpty().filter { ours(it) }.mapNotNull { sbn ->
            // Another app's parcel can be broken. Then only that one is missing.
            runCatching { conversation(sbn)?.let { Seen(sbn, it) } }.getOrNull()
        }.sortedByDescending { it.it.atMs }
    }

    private fun ours(sbn: StatusBarNotification): Boolean =
        sbn.packageName != context.packageName && sbn.notification.visibility != Notification.VISIBILITY_SECRET &&
                sbn.notification.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT) == 0 &&
                preferences.profile(sbn.packageName).alerts != AppAlerts.MUTED

    private fun conversation(sbn: StatusBarNotification): WaitingConversation? {
        val n = sbn.notification
        val spoken = n.conversation(sbn.postTime) ?: return null
        val pkg = sbn.packageName
        return WaitingConversation(
            // Another conversation in the same notification has another id, so an answer to this one can't reach it.
            "msg-" + sha("${sbn.key}|${n.conversationId() ?: spoken.who}"), pkg, label(pkg), spoken.who, spoken.group, spoken.lines,
            canReply = n.directReply(context, pkg) != null, canMarkRead = n.readAction(pkg) != null,
        )
    }

    private fun label(pkg: String): String = try {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() }
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        pkg
    }

    override suspend fun waiting(): List<WaitingConversation> = withContext(Dispatchers.IO) { all().map { it.it } }

    private suspend fun hand(id: String, block: (StatusBarNotification) -> Boolean?): Handed {
        // Looked up again: only what is there now can be answered.
        val sbn = withContext(Dispatchers.IO) { all().firstOrNull { it.it.id == id } }?.sbn ?: return Handed.MOVED
        return when (withContext(Dispatchers.IO) { block(sbn) }) {
            null -> Handed.UNSUPPORTED
            false -> Handed.FAILED
            true -> Handed.DONE.also { withContext(Dispatchers.Main.immediate) { slot.dealtWith(sbn.key) } }
        }
    }

    override suspend fun reply(id: String, text: String): Handed = hand(id) { it.notification.directReply(context, it.packageName)?.send?.invoke(text) }

    override suspend fun markRead(id: String): Handed = hand(id) { sbn ->
        sbn.notification.readAction(sbn.packageName)?.let { token -> runCatching { token.send(context, 0, null) }.isSuccess }
    }

    override suspend fun mute(id: String): Boolean {
        val key = withContext(Dispatchers.IO) { all().firstOrNull { it.it.id == id } }?.sbn?.key ?: return false
        return access.enabled && withContext(Dispatchers.Main.immediate) { slot.hush(key) }
    }

    override suspend fun heard(id: String) {
        val key = withContext(Dispatchers.IO) { all().firstOrNull { it.it.id == id } }?.sbn?.key ?: return
        withContext(Dispatchers.Main.immediate) { slot.heard(key) }
    }

    /** The calls the phone app and others say were missed. It takes the same consent, and no access to the call log. */
    suspend fun missed(): List<MissedCall> = withContext(Dispatchers.IO) {
        if (off != null) return@withContext emptyList()
        val dialer = context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        Shade.look?.invoke().orEmpty().filter { ours(it) && missedCall(it.notification.category, it.notification.channelId, it.packageName == dialer) }.mapNotNull { sbn ->
            runCatching {
                val n = sbn.notification
                fun words(name: String) = BannerPolicy.line(n.extras.getCharSequence(name), 48)
                // A phone app's title says that a call was missed, and its text who called. Others have it the other way round.
                val lines = listOf(Notification.EXTRA_TEXT, Notification.EXTRA_TITLE).let { if (sbn.packageName == dialer) it else it.reversed() }.mapNotNull(::words)
                val number = n.telephone() ?: lines.firstOrNull { NUMBER.matches(it) }
                (lines.firstOrNull() ?: number)?.let { MissedCall("missed-" + sha(sbn.key), it, number, label(sbn.packageName), sbn.postTime) }
            }.getOrNull()
        }.sortedByDescending { it.atMs }
    }

    private fun Notification.telephone(): String? {
        @Suppress("DEPRECATION") // The typed getter is newer than Android 10 and broken on 13.
        val people = extras.getParcelableArrayList<Person>(Notification.EXTRA_PEOPLE_LIST).orEmpty()
        return people.firstNotNullOfOrNull { p -> p.uri?.let(Uri::parse)?.takeIf { it.scheme == "tel" }?.schemeSpecificPart }?.takeIf { NUMBER.matches(it) }
    }

    private companion object {
        val NUMBER = Regex("[+\\u200e\\u202a]*[0-9][0-9 ()./\\u00a0\\u2011-]{2,}[\\u202c]?")

        fun sha(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}

/** Their rows on the page "Ready for the car". Each turns on one use of the notifications. */
internal fun notificationNeeds(context: Context, restricted: () -> Boolean): List<CarNeed> {
    val access = BannerAccess(context)
    fun use(on: () -> Boolean, want: () -> Unit) = object : AndroidSwitch {
        override fun on() = on() && access.granted

        override fun want() = want()

        override fun open() {
            if (!access.granted) access.openAndroidSettings()
        }

        override val shared = SharedAccess.NOTIFICATIONS

        override val restricted get() = restricted()
    }
    return listOf(
        CarNeed(
            "messages", R.string.assistant_messages_need, R.string.assistant_messages_need_why,
            switch = use({ access.assistant }) { access.forAssistant(true) },
        ),
        CarNeed("callers", R.string.call_need, R.string.call_need_why, switch = use({ access.calls }) { access.showCalls(true) }),
    )
}

/** What a notification says of a conversation. */
internal class SpokenConversation(val who: String, val group: Boolean, val lines: List<WaitingLine>)

/**
 * What came in this conversation since the person's own last message, or null where this is none, or nothing new. An app that doesn't post
 * its messages as a conversation counts by the kind it gives, with the text that is there.
 */
internal fun Notification.conversation(postedAt: Long): SpokenConversation? {
    val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(this)
    fun name(source: CharSequence?) = BannerPolicy.line(source, 48)
    if (style != null) {
        val new = style.messages.takeLastWhile { !style.wroteMyself(it) }.takeLast(MOST_LINES)
        val latest = new.lastOrNull() ?: return null
        val title = name(style.conversationTitle)
        val group = style.isGroupConversation && title != null
        val who = (if (group) title else name(latest.person?.name) ?: title ?: name(extras.getCharSequence(Notification.EXTRA_TITLE))) ?: return null
        val lines = new.map { m ->
            WaitingLine(
                BannerPolicy.words(m.text, MOST_TEXT).orEmpty(), m.timestamp.takeIf { it > 0 } ?: postedAt,
                if (group) name(m.person?.name) else null, media(m.dataMimeType),
            )
        }.filter { it.text.isNotEmpty() || it.media != null }
        return if (lines.isEmpty()) null else SpokenConversation(who, group, lines)
    }
    if (category != Notification.CATEGORY_MESSAGE) return null
    val who = name(extras.getCharSequence(Notification.EXTRA_TITLE)) ?: return null
    val text = BannerPolicy.words(extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT), MOST_TEXT) ?: return null
    return SpokenConversation(who, false, listOf(WaitingLine(text, postedAt)))
}

private fun media(type: String?): WaitingLine.Media? = when {
    type == null || type.startsWith("text/") -> null
    type.startsWith("image/") -> WaitingLine.Media.PICTURE
    type.startsWith("video/") -> WaitingLine.Media.VIDEO
    type.startsWith("audio/") -> WaitingLine.Media.VOICE
    else -> WaitingLine.Media.FILE
}

/** The app's own "Mark as read", by what Android calls it and never by its label. */
private fun Notification.readAction(pkg: String): PendingIntent? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val action = actions?.singleOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ } ?: return null
    return action.actionIntent?.takeIf { it.belongsTo(pkg) && !it.isActivity && !action.isAuthenticationRequired && action.remoteInputs.isNullOrEmpty() }
}

private const val MOST_LINES = 8
private const val MOST_TEXT = 1_500
