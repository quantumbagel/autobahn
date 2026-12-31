// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import dev.quantumbagel.autobahn.app.InternalProblems
import dev.quantumbagel.autobahn.display.AppAlerts
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class BannerTarget { AUTO, LEFT, RIGHT, FULLSCREEN, PHONE }

// Identity matters for late callbacks. No generated toString containing notification text.
internal class HomeBanner(
    val packageName: String,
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
    val sender: String? = null,
    /** What each display may show. Content that neither may show is not here at all. */
    private val onPhone: BannerDetail = if (preview != null) BannerDetail.TEXT else BannerDetail.APP,
    val onCar: BannerDetail = onPhone,
    /** The phone is locked: this can be seen on the car display, and nothing can be done with it but dismiss it. */
    val locked: Boolean = false,
) {
    fun detail(car: Boolean): BannerDetail = if (car) onCar else onPhone

    /** What to show on the car display or the phone; null: only the app and what kind of alert it is. */
    fun text(car: Boolean): String? = when (detail(car)) {
        BannerDetail.APP -> null
        BannerDetail.SENDER -> sender
        BannerDetail.TEXT -> preview
    }
}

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
        var banner: HomeBanner,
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
        val key: String, val pkg: String, val valid: () -> Boolean, val send: (Int) -> Boolean,
    )

    private val entries = linkedMapOf<String, Entry>()
    private val seen = lastUsed<Seen>()
    private val bursts = lastUsed<Burst>()
    private val pending = ConcurrentHashMap<(Int) -> Boolean, Pending>()
    private val items = MutableStateFlow<List<HomeBanner>>(emptyList())
    val history = items.asStateFlow()
    private val count = MutableStateFlow(0)
    val unread: StateFlow<Int> = count.asStateFlow()
    private val latest = MutableStateFlow<String?>(null)

    /** The app of the newest notification that asks to be noticed and has not been seen: whose icon the edge shows. */
    val fresh: StateFlow<String?> = latest.asStateFlow()
    private val current = MutableStateFlow<HomeBanner?>(null)
    val visible = current.asStateFlow()
    private val blocked = MutableStateFlow(false)
    val restricted = blocked.asStateFlow()
    private var expiry: Job? = null

    /** The notification being read aloud: its banner stays, with its Stop, and the newest other one waits as [next]. */
    private var held: String? = null
    private var next: String? = null
    private var homes = 0
    private var restrictedHomes = 0
    val hasHome: Boolean get() = homes > 0

    /** A car display runs Autobahn: alerts go on there while the phone is locked. */
    @Volatile
    var carSession = false
        set(value) {
            field = value
            if (!value) hushed.clear()
        }

    /** The person allowed that car while the phone is locked: alerts can be answered there too. Opening one needs its apps to go on. */
    @Volatile
    var carGoesOn = false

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
    val lockedKeys: List<String> get() = entries.filterValues { it.banner.locked }.keys.toList()
    val hasData: Boolean get() = entries.isNotEmpty() || pending.isNotEmpty()
    var activeKey: String? = null
        private set
    private var activeBurst: String? = null

    fun attach(restricted: Boolean): () -> Unit {
        // Recheck the shared grant and keyguard before a returning host draws retained content.
        if (entries.values.lastOrNull()?.valid?.invoke() == false) {
            if (carSession) lock(BannerDetail.APP) else clearHistory()
        }
        homes++
        if (restricted && ++restrictedHomes == 1) {
            blocked.value = true
            pending.clear()
            if (current.value?.preview != null) hide()
            // Even the other display must lose the old pixels, grouping and reply capability.
            for (entry in entries.values) {
                val old = entry.banner
                if (old.preview == null) continue
                entry.reply = null
                entry.banner = HomeBanner(
                    old.packageName, null, old.category, entry.open?.let { Deferred() },
                    receivedAt = old.receivedAt, key = old.key,
                )
            }
            publish()
        }
        return {
            if (restricted) blocked.value = --restrictedHomes > 0
            homes--
            if (!hasHome && held == null) hide() // A sheet or temporary app can briefly replace both hosts.
        }
    }

    fun post(
        key: String,
        packageName: String,
        previews: Boolean,
        category: String? = null,
        open: ((Int) -> Boolean)? = null,
        /** The person's choice for this app. */
        alerts: AppAlerts = AppAlerts.BANNER,
        valid: () -> Boolean = { true },
        readConversation: () -> String? = { null },
        readReply: () -> ((String) -> Boolean)? = { null },
        /** All that is new since the message of that time, in full. */
        readSpoken: (since: Long?) -> String? = { null },
        readChoices: () -> List<String> = { emptyList() },
        /** What the car display may show, where the person chose that apart from the phone. */
        onCar: BannerDetail = if (previews) BannerDetail.TEXT else BannerDetail.APP,
        readSender: () -> String? = { null },
        locked: Boolean = false,
        /** The same notification again after the phone was locked: its content comes back where it stands. */
        refresh: Boolean = false,
        /** It was there before Autobahn looked, since then. It is listed, and doesn't ask to be noticed. */
        since: Long? = null,
        stamp: BannerStamp = BannerStamp(),
        readText: () -> CharSequence?,
    ) {
        if (alerts == AppAlerts.MUTED) {
            remove(key)
            return
        }
        val silent = alerts == AppAlerts.SILENT || onlyCalls && category !in COMES_ANYWAY
        val before = entries[key]
        if (refresh && before == null) return
        invalidate(key)
        if (stamp.own) return answered(key, stamp)
        val text = !blocked.value && (previews || onCar == BannerDetail.TEXT)
        val preview = if (text) BannerPolicy.line(readText()) else null
        val sender = if (preview != null || (!blocked.value && onCar == BannerDetail.SENDER)) readSender() else null
        val conversation = if (preview != null || sender != null) readConversation() else null
        val reply = if (preview != null) readReply() else null
        val oldest = before?.takeIf { it.unread }?.since ?: stamp.at
        val spoken = if (preview != null) readSpoken(oldest) else null
        val fingerprint = preview?.let { readSpoken(stamp.at) ?: it }?.hashCode()
        val arrival = if (refresh) Arrival.REPEAT else BannerPolicy.arrival(seen[key], stamp, fingerprint)
        if (arrival == Arrival.OWN) return answered(key, stamp)
        seen[key] = Seen(stamp.at, fingerprint)
        // It was dismissed or opened, and nothing was added to it since.
        if (arrival == Arrival.REPEAT && before == null) return
        val again = arrival == Arrival.REPEAT && before != null
        val name = if (conversation != null) "$packageName/$conversation" else key
        val quiet = since != null || stamp.silent || (stamp.once && arrival == Arrival.NEWS) || key in hushed || name in hushed
        val loud = !silent && !quiet
        val banner = HomeBanner(
            packageName, preview, category, open?.let { Deferred() }, conversation, reply != null,
            key = key, spoken = spoken,
            choices = if (reply != null) readChoices() else emptyList(),
            receivedAt = if (again) before.banner.receivedAt else since ?: System.currentTimeMillis(),
            sender = sender, onPhone = if (previews) BannerDetail.TEXT else BannerDetail.APP,
            onCar = if (blocked.value) BannerDetail.APP else onCar, locked = locked,
        )
        if (again) {
            entries[key] = Entry(banner, valid, open, reply, before.unread, oldest, before.loud && !silent)
            publish()
            if (current.value === before.banner) current.value = banner
            return
        }
        entries.remove(key)
        entries[key] = Entry(banner, valid, open, reply, since = oldest, loud = loud)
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

    /** Whether [key] may be read aloud now: also from a locked phone, where the person lets the car show its text. */
    fun mayHear(key: String): Boolean {
        val entry = entries[key]?.takeIf { !blocked.value && it.banner.spoken != null } ?: return false
        return entry.banner.locked || entry.valid()
    }

    /**
     * The phone was locked during a car session. What it does not let the car display show ([keep]) leaves memory, and
     * nothing can be opened or answered until it is unlocked.
     */
    fun lock(keep: BannerDetail) {
        pending.clear()
        for (entry in entries.values) {
            val old = entry.banner
            if (old.locked) continue
            val detail = minOf(old.onCar, keep)
            entry.reply = null
            entry.banner = HomeBanner(
                old.packageName, old.preview.takeIf { detail == BannerDetail.TEXT }, old.category,
                entry.open?.let { Deferred() }, old.conversation.takeIf { detail != BannerDetail.APP },
                receivedAt = old.receivedAt, key = old.key, spoken = old.spoken.takeIf { detail == BannerDetail.TEXT },
                sender = old.sender.takeIf { detail != BannerDetail.APP },
                onPhone = BannerDetail.APP, onCar = detail, locked = true,
            )
            if (current.value === old) current.value = entry.banner
        }
        publish()
    }

    private fun publish() {
        items.value = entries.values.map { it.banner }.asReversed()
        count.value = entries.values.count { it.unread }
        latest.value = entries.values.lastOrNull { it.unread && it.loud }?.banner?.packageName
    }

    fun markRead(banner: HomeBanner) {
        if (blocked.value || !hasHome) return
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
        return now.takeIf { it === banner || (it.conversation != null && it.conversation == banner.conversation) }
    }

    fun canAct(banner: HomeBanner): Boolean =
        hasHome && !blocked.value && find(banner)?.value?.valid?.invoke() == true

    // The token is unique even across identical reposts. No original PendingIntent escapes the slot.
    private inner class Deferred : (Int) -> Boolean {
        override fun invoke(display: Int): Boolean {
            val claim = pending[this] ?: return false
            val valid = runCatching { !blocked.value && claim.valid() }.getOrDefault(false)
            // Check identity *after* Binder calls: removal or revocation may have raced the check.
            val opened = pending.remove(this, claim) && valid && claim.send(display)
            if (opened) scope.launch { if (entries[claim.key]?.banner?.open === this@Deferred) drop(claim.key) }
            return opened
        }
    }

    /**
     * Claim before handing off to the asynchronous host. No display is required to stay attached. The notification stays in the
     * list, as seen, until it was opened: one that can't be opened is there for later. Null while it is on its way already.
     */
    fun consume(banner: HomeBanner, fromHistory: Boolean = false, allowed: () -> Boolean = { true }): HomeBanner? {
        if ((!fromHistory && current.value !== banner) || !canAct(banner) || !allowed()) return null
        val (key, entry) = find(banner) ?: return null
        val action = entry.open ?: return null
        val token = banner.open ?: return null
        if (pending.containsKey(token)) return null
        val valid = entry.valid
        if (key == activeKey) hide()
        release(key)
        entry.unread = false
        publish()
        if (pending.size >= LIMIT) pending.keys.firstOrNull()?.let { pending.remove(it) }
        val claim = Pending(key, banner.packageName, { allowed() && valid() }, action)
        pending[token] = claim
        scope.launch {
            delay(30_000L)
            pending.remove(token, claim)
        }
        // The launcher needs no notification content, just the package and one-use capability.
        return HomeBanner(banner.packageName, null, null, token)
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

    fun applyAlerts(alerts: (String) -> AppAlerts) {
        current.value?.let { if (alerts(it.packageName) != AppAlerts.BANNER) hide() }
        for ((token, claim) in pending) if (alerts(claim.pkg) == AppAlerts.MUTED) pending.remove(token)
        if (entries.values.removeAll { alerts(it.banner.packageName) == AppAlerts.MUTED }) publish()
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

    fun clearHistory() {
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
