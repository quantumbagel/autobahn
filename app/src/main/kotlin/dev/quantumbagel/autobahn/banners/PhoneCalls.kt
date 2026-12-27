// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.os.Build
import android.view.Display
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A phone that rings, as the calling app's own notification says it. No generated toString: it names a person. */
internal class IncomingCall(
    val key: String,
    val packageName: String,
    val caller: String?,
    /** Null where the notification offers no such button. True once Android took the press. */
    val answer: (() -> Boolean)? = null,
    val decline: (() -> Boolean)? = null,
)

internal val phoneCalls by lazy { PhoneCalls() }

/** The call that rings now, for the car display. Autobahn never handles the call or its sound. Main thread. */
internal class PhoneCalls {
    private val current = MutableStateFlow<IncomingCall?>(null)
    val ringing: StateFlow<IncomingCall?> = current.asStateFlow()

    /** Put away by the person; the same call does not come back. */
    private var hidden: String? = null

    fun ring(call: IncomingCall) {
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
    }

    fun clear() {
        hidden = null
        current.value = null
    }
}

/** Whether a notification is a phone that rings, not a call that goes on. */
internal fun rings(category: String?, callType: Int, fullScreen: Boolean): Boolean = when (callType) {
    NotificationCompat.CallStyle.CALL_TYPE_INCOMING -> true
    // Dialers without Android's call style ask for the whole screen only while it rings.
    NotificationCompat.CallStyle.CALL_TYPE_UNKNOWN -> category == Notification.CATEGORY_CALL && fullScreen
    else -> false
}

internal fun Notification.rings() =
    rings(category, extras.getInt(NotificationCompat.EXTRA_CALL_TYPE), fullScreenIntent != null)

/** Answer and Decline are only what Android's call style marks as such, from the app itself: never a guessed label. */
internal fun Notification.incomingCall(context: Context, key: String, pkg: String): IncomingCall {
    val styled = extras.getInt(NotificationCompat.EXTRA_CALL_TYPE) == NotificationCompat.CallStyle.CALL_TYPE_INCOMING
    @Suppress("DEPRECATION") // The typed getter is newer than Android 10 and broken on 13.
    fun action(name: String): (() -> Boolean)? =
        (extras.get(name) as? PendingIntent)?.takeIf { styled && it.belongsTo(pkg) }?.let { { it.press(context) } }

    @Suppress("DEPRECATION")
    val person = extras.get(NotificationCompat.EXTRA_CALL_PERSON) as? Person
    val caller = if (visibility == Notification.VISIBILITY_SECRET) null else {
        BannerPolicy.line(person?.name ?: extras.getCharSequence(Notification.EXTRA_TITLE), 48)
    }
    return IncomingCall(
        key, pkg, caller, action(NotificationCompat.EXTRA_ANSWER_INTENT), action(NotificationCompat.EXTRA_DECLINE_INTENT),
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
