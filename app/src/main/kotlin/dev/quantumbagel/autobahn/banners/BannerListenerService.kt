// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.quantumbagel.autobahn.AutobahnApplication
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidTelecom
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.places.RouteNotice
import dev.quantumbagel.autobahn.places.RouteNotices
import dev.quantumbagel.autobahn.places.routeAhead
import dev.quantumbagel.autobahn.places.routeExit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay

/**
 * Never keeps a Notification, RemoteViews or extras. As Android connects it, it goes once through what is there already, as if each
 * had just come but without a banner: a ringing phone, a running route and a message don't wait for Autobahn to start. After that only
 * new posts count. After an unlock the ones already listed are looked up again, by key, for the content the lock took away. The
 * assistant looks at them only when the person asks ([Shade]).
 */
class BannerListenerService : NotificationListenerService() {
    private val access by lazy { BannerAccess(applicationContext) }
    private val preferences by lazy { DisplayPreferences.get(applicationContext) }
    private val scope by lazy {
        val problems = (application as AutobahnApplication).container.problems
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + problems)
    }
    private val sound by lazy { getSystemService(AudioManager::class.java) }
    private val telecom by lazy { AndroidTelecom(applicationContext) }

    /** An [AudioManager.OnModeChangedListener], which Android 10 and 11 don't have. */
    private var modeListener: Any? = null
    private var guard: Job? = null
    private var connected = false
    private val lock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) =
            if (intent.action == Intent.ACTION_USER_BACKGROUND) homeBanners.clearHistory() else follow()
    }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_USER_BACKGROUND)
        }
        // As in PhoneLockWatch: USER_PRESENT comes from SystemUI, and only Android may send any of these.
        ContextCompat.registerReceiver(this, lock, filter, ContextCompat.RECEIVER_EXPORTED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            modeListener = AudioManager.OnModeChangedListener { soundModeChanged() }.also { sound?.addOnModeChangedListener(mainExecutor, it) }
        }
        scope.launchKept {
            preferences.profiles.collectKept {
                homeBanners.mute(::muted)
                if (routeAhead.running.value?.let(::muted) == true) routeAhead.clear()
                if (listOfNotNull(phoneCalls.ringing.value?.packageName, phoneCalls.going.value?.packageName).any(::muted)) phoneCalls.clear()
            }
        }
    }

    // Also catch a keyguard or lost grant without a screen-off/disconnect callback. No idle polling.
    private fun watchAccess() {
        if (guard?.isActive == true) return
        guard = scope.launchKept {
            while (connected &&
                (homeBanners.hasData || phoneCalls.ringing.value != null || phoneCalls.going.value != null || routeAhead.running.value != null)) {
                delay(1_000)
                follow()
            }
        }
    }

    /** Brings what is listed in line with the lock and the grant: gone, only the app's name, or whole again. */
    private fun follow() {
        try {
            when (access.reach()) {
                BannerReach.NONE -> {
                    phoneCalls.clear()
                    routeAhead.clear()
                    homeBanners.clearHistory()
                }

                BannerReach.LOCKED -> homeBanners.lock()
                BannerReach.OPEN -> {
                    val keys = homeBanners.lockedKeys.takeIf { it.isNotEmpty() && connected } ?: return
                    val ranking = currentRanking
                    getActiveNotifications(keys.toTypedArray())?.forEach { offer(it, ranking, refresh = true) }
                    // What is still without its content has left the shade, or may not be shown any more.
                    homeBanners.lockedKeys.forEach(homeBanners::remove)
                }
            }
        } catch (_: RuntimeException) {
            homeBanners.clearHistory()
        }
    }

    override fun onListenerConnected() {
        connected = true
        Shade.look = {
            if (!personalProfile()) emptyList() else activeNotifications.orEmpty().filter { it.user == Process.myUserHandle() }
        }
        try {
            val ranking = currentRanking ?: return
            activeNotifications.orEmpty().sortedBy { it.postTime }.forEach { sbn ->
                try {
                    offerCall(sbn, ranking)
                    offerTurn(sbn)
                    offer(sbn, ranking, since = sbn.postTime)
                } catch (_: RuntimeException) {
                    // One broken parcel among them hides none of the others.
                    homeBanners.remove(sbn.key)
                }
            }
            watchAccess()
        } catch (_: RuntimeException) {
            homeBanners.clearHistory()
        }
    }

    override fun onListenerDisconnected() {
        connected = false
        Shade.look = null
        phoneCalls.clear()
        routeAhead.clear()
        homeBanners.clear()
    }

    override fun onDestroy() {
        connected = false
        Shade.look = null
        scope.cancel()
        phoneCalls.clear()
        routeAhead.clear()
        homeBanners.clear()
        unregisterReceiver(lock)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) (modeListener as? AudioManager.OnModeChangedListener)?.let { sound?.removeOnModeChangedListener(it) }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap) {
        if (!connected) return
        try {
            offerCall(sbn, rankingMap)
            offerTurn(sbn)
            offer(sbn, rankingMap)
            watchAccess()
        } catch (_: RuntimeException) {
            // Malformed third-party parcel or a system service that cannot confirm access: fail closed.
            phoneCalls.end(sbn.key)
            routeAhead.end(sbn.key)
            homeBanners.clearHistory()
        }
    }

    private fun offerCall(sbn: StatusBarNotification, rankingMap: RankingMap) {
        val notification = sbn.notification
        val rank = Ranking()
        val told = access.reach() != BannerReach.NONE &&
                sbn.packageName != packageName && sbn.user == Process.myUserHandle() && personalProfile() && !muted(sbn.packageName)
        val fromDialer = sbn.packageName == dialer()
        val state = if (told) notification.callState(fromDialer, sound?.mode ?: AudioManager.MODE_NORMAL) else null
        val phone = telecom.takeIf { fromDialer && it.controls }
        // Do Not Disturb and a paused app silence the phone, so they silence this too.
        val shown = state == CallState.RINGS && rankingMap.getRanking(sbn.key, rank) && !rank.isSuspended && rank.matchesInterruptionFilter()
        if (shown) phoneCalls.ring(notification.incomingCall(applicationContext, sbn.key, sbn.packageName, phone))
        else phoneCalls.end(sbn.key)
        if (state == CallState.GOES_ON) phoneCalls.goOn(notification.ongoingCall(applicationContext, sbn.key, sbn.packageName, phone))
    }

    /** The phone app can post before Android rings, and says nothing more once it does. */
    private fun soundModeChanged() {
        if (!connected) return
        try {
            val ranking = currentRanking ?: return
            activeNotifications.orEmpty().filter { it.packageName == dialer() }.forEach { offerCall(it, ranking) }
            watchAccess()
        } catch (_: RuntimeException) {
            phoneCalls.clear()
        }
    }

    /** Only a map app's ongoing notification is looked at, and only its three lines of text and its button that ends the route. */
    private fun offerTurn(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (!RouteNotices.known(pkg)) return
        val notification = sbn.notification
        val shown = access.reach() != BannerReach.NONE && sbn.user == Process.myUserHandle() && !muted(pkg) &&
                personalProfile() && notification.flags and Notification.FLAG_ONGOING_EVENT != 0 &&
                notification.visibility != Notification.VISIBILITY_SECRET
        if (!shown) return routeAhead.end(sbn.key)
        fun words(name: String) = notification.extras.getCharSequence(name)?.toString()?.replace('\n', '|')
            .let { BannerPolicy.line(it, 160) }
        val turn = RouteNotices.parse(
            RouteNotice(
                pkg, words(Notification.EXTRA_TITLE), words(Notification.EXTRA_TEXT), words(Notification.EXTRA_SUB_TEXT),
            ),
        )
        // Map apps have other ongoing notifications too, such as a download: those are no route.
        if (turn != null || notification.category == Notification.CATEGORY_NAVIGATION) {
            routeAhead.update(sbn.key, pkg, turn, notification.routeExit(applicationContext, pkg))
        }
        else routeAhead.end(sbn.key)
    }

    private fun offer(sbn: StatusBarNotification, rankingMap: RankingMap, refresh: Boolean = false, since: Long? = null) {
        val reach = access.reach()
        if (reach == BannerReach.NONE) {
            homeBanners.clearHistory()
            return
        }
        val locked = reach == BannerReach.LOCKED
        val pkg = sbn.packageName
        if (muted(pkg)) {
            homeBanners.remove(sbn.key)
            return
        }
        val notification = sbn.notification
        fun accepted(allowed: Boolean) = BannerPolicy.accepts(
            own = sbn.packageName == packageName,
            sameUser = sbn.user == Process.myUserHandle(),
            managedProfile = !personalProfile(),
            clearable = sbn.isClearable,
            flags = notification.flags,
            visibility = notification.visibility,
            category = notification.category,
            allowed = allowed,
        )
        // A missed call from the phone app counts, also from one that does not name the kind.
        if (!accepted(preferences.profile(pkg).everyAlert || pkg == dialer()) || !rankingMap.allows(sbn.key)) {
            if (accepted(allowed = true) && rankingMap.allows(sbn.key)) homeBanners.leaveOut(pkg)
            homeBanners.remove(sbn.key)
            return
        }
        val shows = if (locked) BannerDetail.APP else access.shows
        val context = applicationContext
        val permission = access
        val hidden = context.getString(R.string.message_code_hidden)
        val content = notification.contentIntent?.takeIf { it.canOpen(pkg) }
        val answer by lazy(LazyThreadSafetyMode.NONE) { notification.directReply(context, pkg) }
        homeBanners.post(
            sbn.key, pkg, shows, notification.category,
            open = content?.let { token ->
                { display -> openNotification(context, pkg, token, display) }
            },
            valid = { runCatching { permission.reach() == BannerReach.OPEN && !muted(pkg) && permission.shows >= shows }.getOrDefault(false) },
            readConversation = { notification.conversationId() },
            readReply = { answer?.send.takeUnless { locked } },
            readChoices = { answer?.choices.orEmpty() },
            readSpoken = { notification.spokenMessage(context.getString(R.string.message_rest_on_phone), hidden, it) },
            readSender = { notification.heading(notification.latestMessage(), hidden) },
            locked = locked,
            refresh = refresh,
            since = since,
            stamp = notification.stamp(),
        ) { notification.bannerSummary(hidden) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        phoneCalls.end(sbn.key)
        routeAhead.end(sbn.key)
        homeBanners.remove(sbn.key)
    }

    override fun onNotificationRankingUpdate(rankingMap: RankingMap) {
        if (!connected || !homeBanners.hasData) return
        try {
            if (access.reach() == BannerReach.NONE) homeBanners.clearHistory()
            else homeBanners.retain { rankingMap.allows(it) }
        } catch (_: RuntimeException) {
            homeBanners.clearHistory()
        }
    }

    /** The person wants nothing of this app: no alert, no call, no next turn. */
    private fun muted(pkg: String) = preferences.profile(pkg).muted

    private fun dialer(): String? = getSystemService(TelecomManager::class.java)?.defaultDialerPackage

    private fun personalProfile(): Boolean {
        val users = getSystemService(UserManager::class.java) ?: return false
        // Android 10 cannot identify a managed profile via the public API. Only trust the system user there.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) !users.isManagedProfile else users.isSystemUser
    }

    private fun RankingMap.allows(key: String): Boolean {
        val rank = Ranking()
        if (!getRanking(key, rank)) return false
        val channel = rank.channel ?: return false
        return BannerPolicy.allowsAlert(
            rank.importance, channel.lockscreenVisibility,
            suppressed = rank.isSuspended || rank.isAmbient || !rank.matchesInterruptionFilter() ||
                    rank.suppressedVisualEffects and NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK != 0,
        )
    }
}

private fun Notification.style() = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(this)

private fun Notification.latestMessage() = style()?.messages?.lastOrNull()

/** Android names nobody for the person's own messages; some apps name them all the same. */
internal fun NotificationCompat.MessagingStyle.wroteMyself(message: NotificationCompat.MessagingStyle.Message): Boolean {
    val writer = message.person ?: return true
    return writer.key != null && writer.key == user.key
}

internal fun Notification.stamp(): BannerStamp {
    val style = style()
    val latest = style?.messages?.lastOrNull()
    return BannerStamp(
        at = latest?.timestamp?.takeIf { it > 0 },
        own = latest != null && style.wroteMyself(latest),
        replied = latest == null && !extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY).isNullOrEmpty(),
        once = flags and Notification.FLAG_ONLY_ALERT_ONCE != 0,
        silent = BannerPolicy.silent(group, groupAlertBehavior),
    )
}

/** All that a notification says, to tell from it whether a number in one of its texts is a login code. */
private fun Notification.everything(): String = listOf(
    extras.getCharSequence(Notification.EXTRA_TITLE), extras.getCharSequence(Notification.EXTRA_TEXT),
    extras.getCharSequence(Notification.EXTRA_BIG_TEXT), extras.getCharSequence(Notification.EXTRA_SUB_TEXT),
    extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT),
).plus(extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty()).plus(style()?.messages.orEmpty().map { it.text })
    .filterNotNull().joinToString("\n")

private fun Notification.heading(latest: NotificationCompat.MessagingStyle.Message?, hidden: String): String? {
    val title = latest?.person?.name ?: extras.getCharSequence(Notification.EXTRA_TITLE)
    val sender = BannerPolicy.line(BannerPolicy.withoutCode(title, hidden), 48)
    val group = BannerPolicy.line(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE), 32)
    return if (group != null && sender != null && group != sender) "$group · $sender" else sender ?: group
}

/** What Hear it reads: every message since [since] in full, or the newest one, not the excerpt of [bannerSummary]. [hidden] stands for a login code. */
internal fun Notification.spokenMessage(rest: String, hidden: String, since: Long? = null): String? {
    val around = everything()
    fun say(text: CharSequence?) = BannerPolicy.withoutCode(text, hidden, around)
    val style = style()
    val latest = style?.messages?.lastOrNull()
    val unheard = style?.messages.orEmpty().filter { since != null && it.timestamp >= since && !style!!.wroteMyself(it) }
    if (unheard.size > 1) {
        val people = unheard.map { it.person?.name?.toString() }
        val group = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
        // One writer is named once, several each time it changes.
        val text = unheard.withIndex().joinToString("\n") { (i, message) ->
            val named = people.distinct().size > 1 && (i == 0 || people[i] != people[i - 1])
            (if (named) "${people[i]}: " else "") + (say(message.text) ?: "")
        }
        return BannerPolicy.spoken(group ?: people.distinct().singleOrNull(), text, rest)
    }
    val body = sequenceOf(
        latest?.text,
        extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
        extras.getCharSequence(Notification.EXTRA_TEXT),
        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull(),
    ).firstOrNull { !it.isNullOrBlank() }
    return BannerPolicy.spoken(heading(latest, hidden), say(body), rest)
}

internal fun Notification.bannerSummary(hidden: String): String? {
    val latest = latestMessage()
    val around = everything()
    fun say(text: CharSequence?) = BannerPolicy.withoutCode(text, hidden, around)
    return BannerPolicy.summary(
        heading(latest, hidden),
        say(latest?.text),
        say(extras.getCharSequence(Notification.EXTRA_TEXT)),
        say(extras.getCharSequence(Notification.EXTRA_BIG_TEXT)),
        say(extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull()),
        say(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)),
        say(extras.getCharSequence(Notification.EXTRA_SUB_TEXT)),
    )
}

internal fun Notification.conversationId(): String? {
    shortcutId?.takeIf { it.isNotBlank() && it.length <= 128 }?.let { return "shortcut:$it" }
    if (category != Notification.CATEGORY_MESSAGE) return null
    val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
        ?: extras.getCharSequence(Notification.EXTRA_TITLE)
    return BannerPolicy.line(title, 64)?.let { "title:$it" }
}

internal fun PendingIntent.belongsTo(pkg: String) = creatorPackage == pkg && creatorUserHandle == Process.myUserHandle()

// Before Android 12 a listener cannot verify the type. Never substitute a launcher intent for a missing link.
private fun PendingIntent.canOpen(pkg: String): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isActivity && belongsTo(pkg)

internal fun openNotification(context: Context, pkg: String, action: PendingIntent?, display: Int): Boolean {
    if (display < 0 || action == null) return false
    return try {
        if (!action.canOpen(pkg)) return false
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle()
        action.send(context, 0, null, null, null, null, options)
        true // Android accepted the send; this is not proof of which screen appeared.
    } catch (_: PendingIntent.CanceledException) {
        false
    } catch (_: RuntimeException) {
        false
    }
}
