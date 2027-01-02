// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.net.Uri
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.port.Handed
import dev.quantumbagel.autobahn.assistant.port.MessagesPort
import dev.quantumbagel.autobahn.assistant.port.MissedCall
import dev.quantumbagel.autobahn.assistant.port.WaitingConversation
import dev.quantumbagel.autobahn.assistant.port.WaitingLine
import dev.quantumbagel.autobahn.display.DisplayPreferences
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The listener supplies live notifications. We keep no notification text or actions here. */
internal object Shade {
    /** Those of the person's own profile. Null while Android has not connected the listener. */
    @Volatile
    var look: (() -> List<StatusBarNotification>)? = null

    // A key can be reused in the same millisecond. Keep only a serial number for each active post.
    private val next = AtomicLong()
    private val posts = ConcurrentHashMap<String, Long>()
    fun posted(key: String) { posts[key] = next.incrementAndGet() }
    fun removed(key: String) { posts.remove(key) }
    fun serial(key: String): Long? = posts[key]
    fun disconnect() {
        look = null
        posts.clear()
    }

    fun identity(key: String, shortcut: String?, time: Long): String =
        "${key.length}:$key|" + (shortcut ?: "post:$time:${posts[key]}")
}

/**
 * The messages that wait in the phone's notifications, for the assistant. Each request looks at the notifications anew, so what came
 * before Autobahn started is there too, and nothing is kept. A reply goes out as the page's own does ([directReply]).
 *
 * The lock applies to speech and cards too. An app-only row on an untrusted car grants no access to the message.
 */
internal class ShadeMessages(
    private val context: Context,
    private val slot: BannerSlot,
    private val access: BannerAccess = BannerAccess(context),
    private val preferences: DisplayPreferences = DisplayPreferences.get(context),
    private val trustedCar: () -> Boolean = { false },
) : MessagesPort {
    override val off: String?
        get() = when {
            !access.on -> R.string.assistant_messages_off
            !access.reach(carGoesOn = trustedCar()).allowsMessages -> R.string.assistant_messages_locked
            Shade.look == null -> R.string.assistant_messages_not_yet
            else -> null
        }?.let(context::getString)

    /** A notification that is a conversation, and what it says of it. */
    private class Seen(val sbn: StatusBarNotification, val it: WaitingConversation) {
        private val serial = Shade.serial(sbn.key)
        val current get() = serial == Shade.serial(sbn.key)
    }

    private fun all(): List<Seen> {
        if (off != null) return emptyList()
        return Shade.look?.invoke().orEmpty().filter { ours(it) }.mapNotNull { sbn ->
            // Another app's parcel can be broken. Then only that one is missing.
            runCatching { conversation(sbn)?.let { Seen(sbn, it) } }.getOrNull()
        }.sortedByDescending { it.it.atMs }.takeIf { off == null }.orEmpty()
    }

    private fun ours(sbn: StatusBarNotification): Boolean =
        sbn.packageName != context.packageName &&
                sbn.notification.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT) == 0 &&
                !preferences.profile(sbn.packageName).muted

    private fun conversation(sbn: StatusBarNotification): WaitingConversation? {
        val n = sbn.notification
        val spoken = n.conversation(sbn.postTime) ?: return null
        val pkg = sbn.packageName
        return WaitingConversation(
            // Another conversation in the same notification has another id, so an answer to this one can't reach it.
            "msg-" + sha(Shade.identity(sbn.key, n.conversationId(), sbn.postTime)), pkg, label(pkg), spoken.who, spoken.group, spoken.lines,
            canReply = n.directReply(context, pkg) != null,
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
        val (item, result) = withContext(Dispatchers.IO) {
            val item = all().firstOrNull { it.it.id == id } ?: return@withContext null
            if (off != null || !ours(item.sbn) || !item.current) return@withContext null
            item to block(item.sbn)
        } ?: return Handed.MOVED
        return when (result) {
            null -> Handed.UNSUPPORTED
            false -> Handed.FAILED
            true -> Handed.DONE.also { withContext(Dispatchers.Main.immediate) { if (item.current) slot.dealtWith(item.sbn.key) } }
        }
    }

    override suspend fun reply(id: String, text: String): Handed = hand(id) { it.notification.directReply(context, it.packageName)?.send?.invoke(text) }

    override suspend fun markRead(id: String): Handed = hand(id) { sbn ->
        sbn.notification.readAction(sbn.packageName)?.let { token -> runCatching { token.send(context, 0, null) }.isSuccess }
    }

    override suspend fun mute(id: String): Boolean {
        val item = withContext(Dispatchers.IO) { all().firstOrNull { it.it.id == id } } ?: return false
        return withContext(Dispatchers.Main.immediate) { off == null && item.current && slot.hush(item.sbn.key) }
    }

    override suspend fun heard(id: String) {
        val item = withContext(Dispatchers.IO) { all().firstOrNull { it.it.id == id } } ?: return
        withContext(Dispatchers.Main.immediate) { if (off == null && item.current) slot.heard(item.sbn.key) }
    }

    /** The calls the phone app and others say were missed. It takes no access to the call log. */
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
        }.sortedByDescending { it.atMs }.takeIf { off == null }.orEmpty()
    }

    private fun Notification.telephone(): String? {
        @Suppress("DEPRECATION") // The typed getter is broken on Android 13.
        val people = extras.getParcelableArrayList<Person>(Notification.EXTRA_PEOPLE_LIST).orEmpty()
        return people.firstNotNullOfOrNull { p -> p.uri?.let(Uri::parse)?.takeIf { it.scheme == "tel" }?.schemeSpecificPart }?.takeIf { NUMBER.matches(it) }
    }

    private companion object {
        val NUMBER = Regex("[+\\u200e\\u202a]*[0-9][0-9 ()./\\u00a0\\u2011-]{2,}[\\u202c]?")

        fun sha(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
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
    val action = actions?.singleOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ } ?: return null
    return action.actionIntent?.takeIf { it.belongsTo(pkg) && !it.isActivity && !action.isAuthenticationRequired && action.remoteInputs.isNullOrEmpty() }
}

private const val MOST_LINES = 8
private const val MOST_TEXT = 1_500
