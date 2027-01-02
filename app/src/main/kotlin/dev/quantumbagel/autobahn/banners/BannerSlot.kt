// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import dev.quantumbagel.autobahn.app.InternalProblems
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// Identity matters for late callbacks. No generated toString containing notification text. What may not be shown is not here at all.
internal class HomeBanner(
    val packageName: String,
    /** The sender and the message, null unless all of it may be shown. */
    val preview: String?,
    val category: String?,
    val open: ((Int) -> Boolean)?,
    val conversation: String? = null,
    val canReply: Boolean = false,
    val receivedAt: Long = System.currentTimeMillis(),
    /** Which notification this is, over its updates. Null once it was handed on to be opened. */
    val key: String? = null,
    /** The whole message as it is read aloud; null where its text may not be shown. */
    val spoken: String? = null,
    /** Short answers the posting app offers. */
    val choices: List<String> = emptyList(),
    /** Who wrote, null where only the app may be shown. */
    val sender: String? = null,
    /** The phone is locked: the car display says which app it is from, and nothing can be done with it but dismiss it. */
    val locked: Boolean = false,
    /** Shared only by uninterrupted updates of the same app-supplied conversation. */
    val thread: Any = Any(),
)

/** Newest conversation first. Never merge unrelated, unidentified posts from the same app. */
internal fun List<HomeBanner>.conversations(): List<List<HomeBanner>> =
    groupBy { it.packageName to (it.conversation ?: it) }.values.toList()

internal val homeBanners by lazy { BannerSlot(InternalProblems.mainScope()) }

/** Main-thread session shared by both surfaces. Only a claimed open action can run off-main. */
internal class BannerSlot(
    private val scope: CoroutineScope,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Entry(
        val banner: HomeBanner,
        val valid: () -> Boolean,
        val open: ((Int) -> Boolean)?,
        var reply: ((String) -> Boolean)?,
        var unread: Boolean = true,
        /** The oldest message in it that the person has not seen or heard. */
        val since: Long? = null,
        /** It asks to be noticed: neither the app nor the person made it silent. */
        val loud: Boolean = true,
    )

    /** One run of posts from the same conversation or, where the app names none, of the same notification. */
    private class Burst(var last: Long, var shown: Long)

    private class Pending(
        val key: String, val pkg: String, val valid: () -> Boolean, val send: (Int) -> Boolean, val original: (Int) -> Boolean,
    )

    private val entries = linkedMapOf<String, Entry>()
    private val seen = lastUsed<Seen>()
    /** Only the keys and unread flags of listed alerts survive a phone-only lock. */
    private val hidden = linkedMapOf<String, Boolean>()
    private val bursts = lastUsed<Burst>()
    private val pending = ConcurrentHashMap<(Int) -> Boolean, Pending>()
    private val items = MutableStateFlow<List<HomeBanner>>(emptyList())
    val history = items.asStateFlow()
    private val count = MutableStateFlow(0)
    val unread: StateFlow<Int> = count.asStateFlow()
    private val latest = MutableStateFlow<List<String>>(emptyList())

    /** Each display picks the newest unread app it doesn't already show. */
    val freshApps: StateFlow<List<String>> = latest.asStateFlow()
    private val current = MutableStateFlow<HomeBanner?>(null)
    val visible = current.asStateFlow()
    private var expiry: Job? = null

    /** The notification being read aloud: its banner stays, with its Stop, and the newest other one waits as [next]. */
    private var held: String? = null
    private var next: String? = null
    private var homes = 0
    val hasHome: Boolean get() = homes > 0

    /** A car display runs Autobahn: alerts go on there while the phone is locked. */
    @Volatile
    var carSession = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) hushed.clear()
            refreshLocked?.invoke()
        }

    /** The person allowed that car while the phone is locked: alerts can be answered there too. Opening one needs its apps to go on. */
    @Volatile
    var carGoesOn = false
        set(value) {
            if (field == value) return
            field = value
            refreshLocked?.invoke()
        }

    /** Conversations and notifications that show no banner until the car is gone. */
    private val hushed = HashSet<String>()

    /**
     * "Only calls for this drive": messages are listed and don't pop up, until the car is gone. A ringing alarm and a missed call still do.
     * Not kept: a drive that is over must not leave the next one silent.
     */
    @Volatile
    var onlyCalls = false
        set(value) {
            field = value
            if (value && current.value?.let { it.category !in COMES_ANYWAY } == true) hide()
        }

    private val leftOut = MutableStateFlow<Set<String>>(emptySet())

    /** Apps whose alerts were left out only because they do not say what kind they are. Package names, for Settings. */
    val unsorted: StateFlow<Set<String>> = leftOut.asStateFlow()

    fun leaveOut(packageName: String) {
        if (leftOut.value.size < LIMIT) leftOut.value += packageName
    }

    /** Some entries lost their content to the phone's lock and can have it back ([refresh] in [post]). */
    val lockedKeys: List<String> get() = hidden.keys.toList() + entries.filterValues { it.banner.locked }.keys
    var refreshLocked: (() -> Unit)? = null
    val hasData: Boolean get() = entries.isNotEmpty() || pending.isNotEmpty()
    var activeKey: String? = null
        private set
    private var activeBurst: String? = null

    fun attach(): () -> Unit {
        // Recheck the shared grant and keyguard before a returning host draws retained content.
        if (entries.values.lastOrNull()?.valid?.invoke() == false) {
            if (carSession) lock() else conceal()
        }
        homes++
        return {
            homes--
            if (!hasHome && held == null) hide() // A sheet or temporary app can briefly replace both hosts.
        }
    }

    fun post(
        key: String,
        packageName: String,
        /** How much of it may be shown. The rest isn't read. */
        shows: BannerDetail,
        category: String? = null,
        open: ((Int) -> Boolean)? = null,
        valid: () -> Boolean = { true },
        readConversation: () -> String? = { null },
        readReply: () -> ((String) -> Boolean)? = { null },
        /** All that is new since the message of that time, in full. */
        readSpoken: (since: Long?) -> String? = { null },
        readChoices: () -> List<String> = { emptyList() },
        readSender: () -> String? = { null },
        locked: Boolean = false,
        /** The same notification again after the phone was locked: its content comes back where it stands. */
        refresh: Boolean = false,
        /** It was there before Autobahn looked, since then. It is listed, and doesn't ask to be noticed. */
        since: Long? = null,
        stamp: BannerStamp = BannerStamp(),
        readText: () -> CharSequence?,
    ) {
        val silent = onlyCalls && category !in COMES_ANYWAY
        val before = entries[key]
        val hiddenUnread = hidden.remove(key)
        if (refresh && before == null && hiddenUnread == null) return
        invalidate(key)
        if (stamp.own) return answered(key, stamp)
        val preview = if (shows == BannerDetail.TEXT) BannerPolicy.line(readText()) else null
        val sender = if (preview != null || shows == BannerDetail.SENDER) readSender() else null
        val conversation = if (preview != null || sender != null) readConversation() else null
        val reply = if (preview != null) readReply() else null
        val oldest = before?.takeIf { it.unread }?.since ?: stamp.at
        val spoken = if (preview != null) readSpoken(oldest) else null
        val fingerprint = preview?.let { readSpoken(stamp.at) ?: it }?.hashCode()
        val arrival = if (refresh) Arrival.REPEAT else BannerPolicy.arrival(seen[key], stamp, fingerprint)
        if (arrival == Arrival.OWN) return answered(key, stamp)
        seen[key] = Seen(stamp.at, fingerprint)
        // It was dismissed or opened, and nothing was added to it since.
        if (arrival == Arrival.REPEAT && before == null && hiddenUnread == null) return
        val again = arrival == Arrival.REPEAT && before != null
        val name = if (conversation != null) "$packageName/$conversation" else key
        val quiet = refresh || since != null || stamp.silent || (stamp.once && arrival == Arrival.NEWS) || key in hushed || name in hushed
        val loud = !silent && !quiet
        val banner = HomeBanner(
            packageName, preview, category, open?.let { Deferred() }, conversation, reply != null,
            key = key, spoken = spoken,
            choices = if (reply != null) readChoices() else emptyList(),
            receivedAt = if (again) before.banner.receivedAt else since ?: System.currentTimeMillis(),
            sender = sender, locked = locked,
            thread = before?.banner?.takeIf {
                !locked && !it.locked && it.packageName == packageName && conversation != null && conversation == it.conversation
            }?.thread ?: Any(),
        )
        if (again) {
            entries[key] = Entry(banner, valid, open, reply, before.unread, oldest, before.loud && !silent)
            publish()
            if (current.value === before.banner) current.value = banner
            return
        }
        entries.remove(key)
        entries[key] = Entry(banner, valid, open, reply, unread = !refresh || hiddenUnread != false, since = oldest, loud = loud)
        if (entries.size > LIMIT) drop(entries.keys.first())
        publish()
        if (silent) {
            if (current.value?.packageName == packageName && held == null) hide()
            return
        }
        when {
            activeKey == key && (quiet || held == key) -> current.value = banner
            // With no Home to show it on it is in the list, and does not pop up late.
            quiet || !hasHome -> Unit
            held != null -> next = key
            else -> popUp(key, banner, name)
        }
    }

    /** A run of posts is one banner: while it is up the newest takes its place, after that they are only listed. */
    private fun popUp(key: String, banner: HomeBanner, name: String) {
        val time = now()
        val burst = bursts[name]?.takeIf { time - it.last < BURST_GAP_MS && time - it.shown < BURST_MS }
        when {
            burst == null -> {
                bursts[name] = Burst(time, time)
                show(key, banner)
            }

            activeBurst == name && activeKey != null -> {
                burst.last = time
                activeKey = key
                current.value = banner
            }

            else -> burst.last = time
        }
        if (activeKey == key) activeBurst = name
    }

    /** The person answered, here or elsewhere: the message is dealt with. */
    private fun answered(key: String, stamp: BannerStamp) {
        // Its text stays known, so that the app's next post of the same is no news either.
        seen[key] = Seen(stamp.at, seen[key]?.fingerprint)
        drop(key)
    }

    private fun show(key: String, banner: HomeBanner) {
        // An update can change the destination, but cannot extend this banner's lifetime.
        if (activeKey != key) {
            hide()
            activeKey = key
            expire()
        }
        current.value = banner
    }

    private fun expire() {
        expiry = scope.launch {
            delay(SHOWN_MS)
            hide()
        }
    }

    /** Keeps [banner] up while it is read aloud, until [release]. */
    fun hold(banner: HomeBanner) {
        val key = find(banner)?.key ?: return
        hide()
        held = key
        next = null
        activeKey = key
        current.value = banner
    }

    /** The reading of [key] is over: the alert that waited is shown, or the banner leaves as any other. */
    fun release(key: String) {
        if (held != key) return
        held = null
        val waiting = next
        next = null
        val banner = waiting?.let { entries[it]?.banner }
        if (banner != null) show(waiting, banner)
        else if (activeKey == key && expiry == null) expire()
    }

    /** Whether [key] may be read aloud now. */
    fun mayHear(key: String): Boolean = entries[key]?.takeIf { it.banner.spoken != null }?.valid?.invoke() == true

    fun mayHear(item: HomeBanner): Boolean = latest(item)?.let { !it.locked && it.key != null && mayHear(it.key) } == true

    /** Drop text and every pending action. A quiet lookup can restore only rows still in the list. */
    fun reconcile() {
        held = null
        next = null
        hide()
        lock()
        refreshLocked?.invoke() ?: clearHistory()
    }

    fun conceal() {
        for ((key, entry) in entries) hidden[key] = entry.unread
        while (hidden.size > LIMIT) hidden.remove(hidden.keys.first())
        clearHistory(keepKeys = true)
    }

    /**
     * The phone was locked in a car that isn't allowed then. All but the apps and the kinds of alerts leaves memory, and nothing can be
     * opened, heard or answered until it is unlocked.
     */
    fun lock() {
        pending.clear()
        for ((key, entry) in entries) {
            val old = entry.banner
            if (old.locked) continue
            val redacted = HomeBanner(old.packageName, null, old.category, null, receivedAt = old.receivedAt, key = key, locked = true)
            entries[key] = Entry(redacted, { false }, null, null, entry.unread, entry.since, entry.loud)
            if (current.value === old) current.value = redacted
        }
        publish()
    }

    private fun publish() {
        items.value = entries.values.map { it.banner }.asReversed()
        count.value = entries.values.count { it.unread }
        latest.value = entries.values.filter { it.unread && it.loud }.map { it.banner.packageName }.asReversed().distinct()
    }

    fun markRead(banner: HomeBanner) {
        if (!hasHome) return
        val entry = find(banner)?.value ?: return
        if (current.value === banner && held == null) hide()
        if (entry.unread) {
            entry.unread = false
            publish()
        }
    }

    /** The notification [key] was read out by the assistant: it is no news any more, and stays in the list. */
    fun heard(key: String) {
        val entry = entries[key]?.takeIf { it.unread } ?: return
        if (current.value === entry.banner && held == null) hide()
        entry.unread = false
        publish()
    }

    /** It was answered or marked as read, not from here. */
    fun dealtWith(key: String) = drop(key)

    /** No more banners from the conversation of [key] until the car is gone. False where none runs. */
    fun hush(key: String): Boolean {
        if (!carSession) return false
        hushed += key
        entries[key]?.banner?.let { b -> b.conversation?.let { hushed += "${b.packageName}/$it" } }
        if (activeKey == key && held == null) hide()
        return true
    }

    private fun find(banner: HomeBanner) = entries.entries.firstOrNull { it.value.banner === banner }

    /**
     * [banner] as it is now. After an update that is only the same conversation when the app says which one it is: some
     * apps use one notification for whoever wrote last.
     */
    fun latest(banner: HomeBanner): HomeBanner? {
        val now = entries[banner.key ?: return null]?.banner ?: return null
        return now.takeIf { it.thread === banner.thread && it.packageName == banner.packageName }
    }

    fun canAct(banner: HomeBanner): Boolean =
        hasHome && !banner.locked && find(banner)?.value?.valid?.invoke() == true

    // The token is unique even across identical reposts. No original PendingIntent escapes the slot.
    private inner class Deferred : (Int) -> Boolean {
        override fun invoke(display: Int): Boolean {
            val claim = pending[this] ?: return false
            val valid = runCatching { claim.valid() }.getOrDefault(false)
            // Check identity *after* Binder calls: removal or revocation may have raced the check.
            val opened = pending.remove(this, claim) && valid && claim.send(display)
            if (opened) scope.launch { if (entries[claim.key]?.banner?.open === claim.original) drop(claim.key) }
            return opened
        }
    }

    /**
     * Claim before handing off to the asynchronous host. No display is required to stay attached. The notification stays in the
     * list, as seen, until it was opened: one that can't be opened is there for later. Null while it is on its way already.
     */
    fun consume(banner: HomeBanner, fromHistory: Boolean = false): HomeBanner? {
        if ((!fromHistory && current.value !== banner) || !canAct(banner)) return null
        val (key, entry) = find(banner) ?: return null
        val action = entry.open ?: return null
        val original = banner.open ?: return null
        if (pending.values.any { it.original === original }) return null
        val token = Deferred()
        if (key == activeKey) hide()
        release(key)
        entry.unread = false
        publish()
        if (pending.size >= LIMIT) pending.keys.firstOrNull()?.let { pending.remove(it) }
        pending[token] = Pending(key, banner.packageName, entry.valid, action, original)
        scope.launch {
            delay(30_000L)
            // Each attempt has its own token. The timeout needn't retain the action after cancellation.
            pending.remove(token)
        }
        // The launcher needs no notification content, just the package and one-use capability.
        return HomeBanner(banner.packageName, null, null, token)
    }

    /** Release just this attempt so the person can tap the notification again. */
    fun abandon(claim: HomeBanner) {
        claim.open?.let { pending.remove(it) }
    }

    fun reply(banner: HomeBanner, text: String): Boolean {
        if (text.isBlank() || text.length > MAX_REPLY || !canAct(banner)) return false
        val (key, entry) = find(banner) ?: return false
        val send = entry.reply ?: return false
        entry.reply = null
        if (!send(text)) return false
        drop(key)
        return true
    }

    /** Nothing of the [muted] apps stays. */
    fun mute(muted: (String) -> Boolean) {
        current.value?.let { if (muted(it.packageName)) hide() }
        for ((token, claim) in pending) if (muted(claim.pkg)) pending.remove(token)
        if (entries.values.removeAll { muted(it.banner.packageName) }) publish()
    }

    fun retain(allowed: (String) -> Boolean) {
        for ((token, claim) in pending) if (!allowed(claim.key)) pending.remove(token)
        if (entries.keys.removeAll { !allowed(it) }) {
            activeKey?.let { if (it !in entries) hide() }
            publish()
            held?.let { if (it !in entries) release(it) }
        }
    }

    private fun invalidate(key: String) {
        for ((token, claim) in pending) if (claim.key == key) pending.remove(token)
    }

    /** It left Android's shade, or may not be shown: should it come back, it is new. */
    fun remove(key: String) {
        hidden.remove(key)
        seen.remove(key)
        drop(key)
    }

    private fun drop(key: String) {
        invalidate(key)
        if (key == activeKey) hide()
        if (entries.remove(key) != null) publish()
        release(key)
    }

    fun dismiss(banner: HomeBanner) {
        find(banner)?.let { drop(it.key) }
    }

    private fun hide() {
        expiry?.cancel()
        expiry = null
        activeKey = null
        activeBurst = null
        current.value = null
    }

    fun clearHistory(keepKeys: Boolean = false) {
        if (!keepKeys) hidden.clear()
        pending.clear()
        held = null
        next = null
        hide()
        entries.clear()
        publish()
    }

    /** Also forgets which notifications were here. */
    fun clear() {
        clearHistory()
        seen.clear()
        bursts.clear()
        leftOut.value = emptySet()
    }

    /** Bounded: an app can post under any number of names. */
    private fun <T> lastUsed(): LinkedHashMap<String, T> = object : LinkedHashMap<String, T>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, T>) = size > REMEMBERED
    }

    companion object {
        private const val SHOWN_MS = 5_000L

        /** Posts closer together than this belong to one burst, which after [BURST_MS] may show a banner again. */
        private const val BURST_GAP_MS = 10_000L
        private const val BURST_MS = 60_000L
        private const val REMEMBERED = 200

        /** What nobody means to miss when they want calls only. */
        private val COMES_ANYWAY = setOf(Notification.CATEGORY_ALARM, Notification.CATEGORY_MISSED_CALL)
        const val LIMIT = 40
        const val MAX_REPLY = 500
    }
}
