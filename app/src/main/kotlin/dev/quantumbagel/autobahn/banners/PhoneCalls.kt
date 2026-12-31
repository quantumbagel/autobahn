// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.Display
import androidx.core.app.NotificationCompat
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidTelecom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A phone that rings, as the calling app's own notification says it. No generated toString: it names a person. */
internal class IncomingCall(
    val key: String,
    val packageName: String,
    val caller: String?,
    /** Null where neither the notification nor Android offers it. True once Android took the press. */
    val answer: (() -> Boolean)? = null,
    val decline: (() -> Boolean)? = null,
)

/** A call that goes on: the app that has it, who is on the line where that may be said, and its Hang up, as [IncomingCall] has Answer. */
internal class OngoingCall(val key: String, val packageName: String, val who: String?, val hangUp: (() -> Boolean)? = null)

internal val phoneCalls by lazy { PhoneCalls() }

/** The call that rings now, for the car display, and the one that goes on, for the edge. Autobahn never handles the call or its sound. Main thread. */
internal class PhoneCalls {
    private val current = MutableStateFlow<IncomingCall?>(null)
    val ringing: StateFlow<IncomingCall?> = current.asStateFlow()

    private val talking = MutableStateFlow<OngoingCall?>(null)
    val going: StateFlow<OngoingCall?> = talking.asStateFlow()

    fun goOn(call: OngoingCall) {
        val now = talking.value
        // Posted again every second too, for the time on the line.
        if (now == null || now.key != call.key || now.who != call.who || (now.hangUp != null) != (call.hangUp != null)) talking.value = call
    }

    /** Put away by the person; the same call does not come back. */
    private var hidden: String? = null

    fun ring(call: IncomingCall) {
        if (talking.value?.key == call.key) talking.value = null
        if (call.key == hidden) return
        val now = current.value
        // Dialers post again every second while it rings. The card, and a press on it, stays the same one.
        if (now != null && now.key == call.key && now.caller == call.caller &&
            (now.answer != null) == (call.answer != null) && (now.decline != null) == (call.decline != null)
        ) return
        current.value = call
    }

    fun hide() {
        hidden = current.value?.key
        current.value = null
    }

    /** It was answered, declined or missed, or may not be shown any more. */
    fun end(key: String) {
        if (hidden == key) hidden = null
        if (current.value?.key == key) current.value = null
        if (talking.value?.key == key) talking.value = null
    }

    fun clear() {
        hidden = null
        current.value = null
        talking.value = null
    }
}

/** What a call's notification says of it. */
internal enum class CallState { RINGS, GOES_ON }

/**
 * What a notification says of a call, or null where it is about none. Without Android's call style a dialer asks for the whole screen only
 * while it rings, and its lasting notification is a call that goes on.
 *
 * Android's own phone app ([fromDialer]) gives a lasting one no kind, and doesn't ask for the screen it has already, as over the lock. Then
 * the sound [mode] says that there is a call, and whether it rings.
 */
internal fun callState(category: String?, callType: Int, fullScreen: Boolean, lasting: Boolean, fromDialer: Boolean, mode: Int): CallState? {
    val rings = fromDialer && mode == AudioManager.MODE_RINGTONE
    return when (callType) {
        NotificationCompat.CallStyle.CALL_TYPE_INCOMING -> CallState.RINGS
        NotificationCompat.CallStyle.CALL_TYPE_ONGOING -> CallState.GOES_ON
        NotificationCompat.CallStyle.CALL_TYPE_UNKNOWN -> when {
            category != Notification.CATEGORY_CALL && !(fromDialer && lasting && (rings || mode == AudioManager.MODE_IN_CALL)) -> null
            fullScreen || rings -> CallState.RINGS
            else -> CallState.GOES_ON.takeIf { lasting }
        }

        else -> null
    }
}

internal fun Notification.callState(fromDialer: Boolean, mode: Int): CallState? = callState(
    category, extras.getInt(NotificationCompat.EXTRA_CALL_TYPE), fullScreenIntent != null, flags and Notification.FLAG_ONGOING_EVENT != 0, fromDialer, mode,
)

/** The phone app's own channel says it where the notification has no kind, as in Android's. */
internal fun missedCall(category: String?, channel: String?, fromDialer: Boolean): Boolean =
    category == Notification.CATEGORY_MISSED_CALL || category == null && fromDialer && channel?.contains("missed") == true

/** [phone]: Android's telecom service, for a call of the phone's own. It does what the notification has no marked button for. */
internal fun Notification.ongoingCall(context: Context, key: String, pkg: String, phone: AndroidTelecom?): OngoingCall = OngoingCall(
    key, pkg, caller(),
    button(context, pkg, NotificationCompat.EXTRA_HANG_UP_INTENT, NotificationCompat.CallStyle.CALL_TYPE_ONGOING) ?: phone?.let { it::end },
)

/** Who is on the line, or null where the notification keeps it to itself. */
private fun Notification.caller(): String? {
    @Suppress("DEPRECATION")
    val person = extras.get(NotificationCompat.EXTRA_CALL_PERSON) as? Person
    return if (visibility == Notification.VISIBILITY_SECRET) null
    else BannerPolicy.line(person?.name ?: extras.getCharSequence(Notification.EXTRA_TITLE), 48)
}

/** Answer, Decline and Hang up are only what Android's call style marks as such, from the app itself: never a guessed label. */
private fun Notification.button(context: Context, pkg: String, name: String, type: Int): (() -> Boolean)? {
    if (extras.getInt(NotificationCompat.EXTRA_CALL_TYPE) != type) return null
    @Suppress("DEPRECATION") // The typed getter is newer than Android 10 and broken on 13.
    return (extras.get(name) as? PendingIntent)?.takeIf { it.belongsTo(pkg) }?.let { { it.press(context) } }
}

internal fun Notification.incomingCall(context: Context, key: String, pkg: String, phone: AndroidTelecom?): IncomingCall {
    fun action(name: String) = button(context, pkg, name, NotificationCompat.CallStyle.CALL_TYPE_INCOMING)
    return IncomingCall(
        key, pkg, caller(), action(NotificationCompat.EXTRA_ANSWER_INTENT) ?: phone?.let { it::answer },
        action(NotificationCompat.EXTRA_DECLINE_INTENT) ?: phone?.let { it::end },
    )
}

private fun PendingIntent.press(context: Context): Boolean = try {
    val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        @Suppress("DEPRECATION") // Its replacements need Android 16.
        options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
    }
    send(context, 0, null, null, null, null, options.toBundle())
    true
} catch (_: PendingIntent.CanceledException) {
    false
} catch (_: RuntimeException) {
    false
}
