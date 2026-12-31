// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.day

import android.text.format.DateUtils
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.day.DayList
import dev.quantumbagel.autobahn.assistant.day.DayRefusal
import dev.quantumbagel.autobahn.onboarding.rememberNotificationPermission
import dev.quantumbagel.autobahn.settings.ExpandMark
import dev.quantumbagel.autobahn.settings.GroupRow
import dev.quantumbagel.autobahn.settings.SettingRow
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.Note
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The person's timers, reminders and lists, to look at and to remove. They are made by voice. What was removed last can be brought back. */
@Composable
internal fun DayPage(phone: DayOnPhone) {
    val day = phone.day
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by day.book.state.collectAsState()
    val lists by day.lists.state.collectAsState()
    var undo by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var failed by remember { mutableStateOf(false) }
    var looked by remember { mutableLongStateOf(0L) }
    LifecycleResumeEffect(phone) {
        looked++
        onPauseOrDispose {}
    }

    /** [change] on a worker, and how to take it back. */
    fun change(back: ((String) -> Boolean)?, change: () -> String?) {
        scope.launch {
            val token = withContext(Dispatchers.IO) {
                try {
                    Result.success(change())
                } catch (e: IOException) {
                    Result.failure(e)
                } catch (_: DayRefusal) {
                    // Gone already, which was wanted.
                    Result.success(null)
                }
            }
            failed = token.isFailure
            undo = token.getOrNull()?.let { t -> back?.let { { it(t) } } }
        }
    }

    Missing(phone, looked)
    if (day.book.lost || day.lists.lost) Body(stringResource(R.string.day_lost))
    if (failed) Body(stringResource(R.string.day_not_saved))
    undo?.let { take ->
        SecondaryButton(stringResource(R.string.action_undo), { undo = null; change(null) { take(); null } }, icon = R.drawable.ic_undo)
    }

    val timers = state?.timers.orEmpty()
    SectionTitle(stringResource(R.string.day_timers))
    if (timers.isEmpty()) Note(stringResource(R.string.day_no_timers))
    else {
        // It counts only while somebody looks at it.
        var second by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { while (true) { delay(1_000L - System.currentTimeMillis() % 1_000L); second++ } }
        SettingsGroup {
            timers.forEach { t ->
                val left = remember(second, t) { day.now().let { (t.ends.wall(it) - it.wallMs + 999) / 1000 } }
                GroupRow(
                    t.label.replaceFirstChar { it.uppercase() },
                    detail = if (t.endedAtMs != null || left <= 0) stringResource(R.string.day_timer_up) else DateUtils.formatElapsedTime(left),
                    end = {
                        IconAction(R.drawable.ic_stop, stringResource(R.string.day_stop_one, t.label)) {
                            change(day.book::takeBackTimers) { day.book.stopTimers(setOf(t.id)) }
                        }
                    },
                )
            }
        }
    }

    val reminders = state?.reminders.orEmpty()
    SectionTitle(stringResource(R.string.day_reminders))
    if (reminders.isEmpty()) Note(stringResource(R.string.day_no_reminders))
    else SettingsGroup {
        reminders.sortedBy { it.nextAt(day.now()) ?: Long.MAX_VALUE }.forEach { r ->
            val told = r.toldAtMs?.takeIf { r.once && r.again == null }
            GroupRow(
                r.text,
                detail = if (told != null) stringResource(R.string.day_told, day.at(told)) else (r.again?.let { day.at(it.wall(day.now())) } ?: day.whenOf(r)).replaceFirstChar { it.uppercase() },
                end = {
                    IconAction(R.drawable.ic_trash, stringResource(R.string.day_remove_one, r.text)) {
                        change(day.book::takeBackReminders) { day.book.remove(r.id) }
                    }
                },
            )
        }
    }

    SectionTitle(stringResource(R.string.day_lists))
    if (lists.orEmpty().isEmpty()) Note(stringResource(R.string.day_no_lists))
    lists.orEmpty().forEach { l ->
        OneList(
            l, onShare = { DayOnPhone.shareText(context, l.name, l.text) },
            onEntry = { e, take -> change({ day.lists.takeBack(it) != null }) { if (take) day.lists.take(l, listOf(e)).second else day.lists.mark(l, listOf(e), !e.done).second } },
            onDelete = { change({ day.lists.takeBack(it) != null }) { day.lists.delete(l) } },
        )
    }
    Note(stringResource(R.string.day_kept))
}

/** What Android still has to allow, with the one step that does. */
@Composable
private fun Missing(phone: DayOnPhone, looked: Long) {
    val context = LocalContext.current
    var asked by remember { mutableLongStateOf(0L) }
    val exact = remember(looked, asked) { phone.permissions.exactAlarms }
    val notifications = remember(looked, asked) { phone.permissions.notifications }
    val ask = rememberNotificationPermission { asked++ }
    if (exact && notifications) return
    val allow = stringResource(R.string.setup_do_allow)
    SettingsGroup {
        if (!notifications) SettingRow(stringResource(R.string.day_allow_notifications), detail = stringResource(R.string.day_allow_notifications_why), warning = true, action = allow) {
            if (!ask()) phone.openNotificationSettings(context)
        }
        if (!exact) SettingRow(stringResource(R.string.day_allow_exact), detail = stringResource(R.string.day_allow_exact_why), warning = true, action = allow) {
            phone.permissions.exactAlarmPage()?.let { page -> runCatching { context.startActivity(page) } }
        }
    }
}

@Composable
private fun OneList(
    l: DayList, onShare: () -> Unit, onEntry: (dev.quantumbagel.autobahn.assistant.day.ListEntry, Boolean) -> Unit, onDelete: () -> Unit,
) {
    var open by rememberSaveable(l.name) { mutableStateOf(false) }
    val left = l.entries.count { !it.done }
    SettingsGroup(Modifier.fillMaxWidth()) {
        SettingRow(
            l.name, detail = if (left == 0) stringResource(R.string.day_list_empty) else pluralStringResource(R.plurals.day_list_open, left, left),
            end = { ExpandMark(open) },
        ) { open = !open }
        if (!open) return@SettingsGroup
        l.entries.forEach { e ->
            SettingRow(
                e.text, icon = if (e.done) R.drawable.ic_check else null, detail = if (e.done) stringResource(R.string.day_entry_done) else null,
                end = { IconAction(R.drawable.ic_trash, stringResource(R.string.day_remove_one, e.text)) { onEntry(e, true) } },
            ) { if (!l.isNotes) onEntry(e, false) }
        }
        if (l.entries.isNotEmpty()) SettingRow(stringResource(R.string.day_share), icon = R.drawable.ic_share, end = {}, onClick = onShare)
        SettingRow(stringResource(R.string.day_delete_list), icon = R.drawable.ic_trash, end = {}, onClick = onDelete)
    }
}
