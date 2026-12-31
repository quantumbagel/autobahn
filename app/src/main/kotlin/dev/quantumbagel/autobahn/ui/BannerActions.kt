// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.HomeBanner
import dev.quantumbagel.autobahn.banners.MessageReader
import dev.quantumbagel.autobahn.banners.Spoken
import dev.quantumbagel.autobahn.banners.SpokenMessages
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.theme.Dash

/**
 * Whether an alert opens on the phone's own screen and not in its app's window: without App windows, and while the [car] display runs the
 * apps ([appsOnCar]), so that the phone never puts a message on the car's. The car display opens nothing on the phone, which is put away.
 */
internal fun opensOnPhone(car: Boolean, appsOnCar: Boolean, windowsOn: Boolean): Boolean = !car && (appsOnCar || !windowsOn)

/**
 * What can be done with [item], or with [replying] the answer to it. [open] is null where there is nothing to open it in. [handed] gets
 * the name of the app that took an answer, [muted] that of the app that is silent now and a way to take that back.
 */
@Composable
internal fun BannerActions(
    item: HomeBanner, messages: SpokenMessages, allowed: () -> Boolean, replying: Boolean,
    reply: () -> Unit, open: (() -> Unit)?, handed: (String) -> Unit, muted: (String, () -> Unit) -> Unit,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val app = bannerApp(item.packageName)
    val reader = messages.reader
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
        // The title names the app, or who gets the answer; then the app is said here.
        BannerIdentity(item, app, false, Modifier.fillMaxWidth(), named = replying)
        if (replying) {
            ReplyPanel(item, messages, allowed) {
                close()
                handed(app.label)
            }
            return@Column
        }
        val hear = reader.offers(item)
        if (hear || item.canReply) {
            Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                if (hear) HearButton(item, reader, allowed, Modifier.weight(1f))
                if (item.canReply) ReplyButton({ if (allowed() && homeBanners.canAct(item)) reply() }, Modifier.weight(1f))
            }
        }
        reader.problem(item)?.let { Body(it, muted = true) }
        when {
            item.locked -> Body(stringResource(R.string.message_unlock_first), muted = true)
            item.open == null || open == null -> Body(stringResource(R.string.desktop_notification_no_action), muted = true)
            else -> SecondaryButton(stringResource(R.string.home_banner_open_button), open, Modifier.fillMaxWidth())
        }
        // A locked phone changes no settings.
        if (!item.locked) SecondaryButton(stringResource(R.string.home_banner_mute, app.label), {
            if (allowed() && homeBanners.canAct(item)) {
                val preferences = DisplayPreferences.get(context)
                preferences.mute(item.packageName)
                homeBanners.mute { preferences.profile(it).muted }
                close()
                muted(app.label) { preferences.mute(item.packageName, false) }
            }
        }, Modifier.fillMaxWidth())
    }
}

/** On the car display Reply starts to listen, and shows so before it is pressed. */
@Composable
internal fun ReplyButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val car = LocalDashSurface.current == DashSurface.CAR
    SecondaryButton(
        stringResource(R.string.home_banner_reply), onClick, modifier,
        icon = if (car) R.drawable.ic_mic else R.drawable.ic_reply,
    )
}

/** Hear it, or stop it: the same reading on both displays, whichever one it was started on. */
@Composable
internal fun HearButton(item: HomeBanner, reader: MessageReader, allowed: () -> Boolean, modifier: Modifier = Modifier) {
    val reading = reader.reads(item)
    HearOrStop(reading, { if (reading) reader.stop() else reader.read(item, allowed) }, modifier)
}

/** Half a car panel holds only "Stop", which is also what ends the car connection: spoken, it says what it stops. */
@Composable
internal fun HearOrStop(reading: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val spoken = stringResource(if (reading) R.string.message_stop else R.string.message_hear)
    SecondaryButton(
        stringResource(if (reading) R.string.home_banner_stop else R.string.message_hear), onClick,
        modifier.semantics { contentDescription = spoken },
        icon = if (reading) R.drawable.ic_stop else R.drawable.ic_hear,
    )
}

/** [HearButton] where a banner has room for an icon only. */
@Composable
internal fun HearIcon(item: HomeBanner, reader: MessageReader, allowed: () -> Boolean) {
    val reading = reader.reads(item)
    IconAction(
        if (reading) R.drawable.ic_stop else R.drawable.ic_hear,
        stringResource(if (reading) R.string.message_stop else R.string.message_hear),
    ) { if (reading) reader.stop() else reader.read(item, allowed) }
}

/** Whether [item] can be heard, or stopped. */
@Composable
internal fun MessageReader.offers(item: HomeBanner): Boolean =
    item.spoken != null || reads(item)

@Composable
private fun MessageReader.reads(item: HomeBanner): Boolean {
    val now by state.collectAsState()
    return now?.let { it.problem == null && it.key == item.key } == true
}

/** Why [item] could not be read aloud, or null. */
@Composable
internal fun MessageReader.problem(item: HomeBanner): String? {
    val now by state.collectAsState()
    val problem = now?.takeIf { it.key == item.key }?.problem ?: return null
    return stringResource(spokenProblem(problem))
}

@StringRes
internal fun spokenProblem(problem: Spoken): Int = when (problem) {
    Spoken.NO_VOICE -> R.string.message_no_voice
    Spoken.SOUND_BUSY -> R.string.message_sound_busy
    Spoken.CAR_REFUSED -> R.string.message_car_refused
    Spoken.DONE, Spoken.STOPPED, Spoken.FAILED -> R.string.message_read_failed
}
