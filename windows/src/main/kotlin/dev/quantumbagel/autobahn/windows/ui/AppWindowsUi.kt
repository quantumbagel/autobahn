// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.windows.EnableGuide
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeLabel
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.R
import dev.quantumbagel.autobahn.windows.label
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuController
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuState

/** Short App windows status for rows and headings. */
@Composable
fun appWindowsStateWord(mode: ModeState): String = stringResource(
    when (mode.label()) {
        ModeLabel.OFF -> R.string.windows_state_off
        ModeLabel.CONNECTING -> R.string.windows_state_connecting
        ModeLabel.ON -> R.string.windows_state_on
        ModeLabel.NEEDS_RESTART -> R.string.windows_state_needs_restart
        ModeLabel.UNSUPPORTED -> R.string.windows_state_unsupported
    },
)

/**
 * The App windows page: the state and what it means (with Turn off while on). While it is off, the way to the helper on this phone with
 * Shizuku ([shizuku], [OnDeviceRoute]), each stop drawn by the host's [stop]. What went wrong stands where it happened, with its reason.
 * One step away are the way from a computer, with this install's command to copy or share, and "What is this?" (what the helper may do and
 * how to stop it without the button). [onTurnOff] is called by Turn off.
 *
 * [showState]: name the state over its sentence, except Off, whose sentence stands alone. A caller whose own title
 * already says that App windows is needed leaves the name out.
 *
 * [shizuku] defaults to one for the real Shizuku; the page attaches it while shown and detaches it when it leaves.
 * The page itself starts the helper only when the person taps Turn on (or Try again). A host may start it too: [starting]
 * says it is about to, and [onAsked] tells it that the person pressed the button of the Shizuku steps, whichever it was.
 * [again]: the helper ran here before, so only what is left is shown. Without Shizuku that was from a computer, so those steps are open
 * from the start. [lead] is what the page is for, and [footer] comes last.
 */
@Composable
fun TurnOnAppWindowsPage(
    guide: EnableGuide,
    mode: ModeState,
    onTurnOff: () -> Unit,
    stop: StopDrawing,
    modifier: Modifier = Modifier,
    shizuku: ShizukuController = rememberShizukuController(guide.apkPath),
    showState: Boolean = true,
    starting: Boolean = false,
    onAsked: () -> Unit = {},
    again: Boolean = false,
    lead: String? = null,
    footer: @Composable ColumnScope.() -> Unit = {},
) {
    val label = mode.label()
    DisposableEffect(shizuku) {
        shizuku.attach()
        onDispose { shizuku.detach() }
    }
    // Back from Shizuku (started it, allowed the app there): look again. Looking never starts anything. Opening the
    // page is no return: it keeps the reason a start asked for in a window failed.
    var returning by remember(shizuku) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (returning) shizuku.refresh()
        returning = true
    }
    LaunchedEffect(shizuku, label) { shizuku.onMode(label) }
    val looked by shizuku.state.collectAsState()
    val onDevice = if (starting && looked == ShizukuState.Ready) ShizukuState.Starting else looked
    val underway = onDevice == ShizukuState.Starting || onDevice == ShizukuState.Started
    val settingUp = label == ModeLabel.OFF || label == ModeLabel.NEEDS_RESTART
    // Kept here, so a helper that connects and is lost again does not close what the person had open.
    var computer by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    val computerFirst = again && onDevice == ShizukuState.NotInstalled
    if (computerFirst) LaunchedEffect(Unit) { computer = true }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showState && mode != ModeState.Off) Text(
            appWindowsStateWord(mode),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        lead?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge) }
        // A new start is under way, so why the last one ended is no longer the news.
        if (!underway) statusText(mode)?.let {
            Says(it)
            reasonOf(mode)?.let { reason -> Detail(stringResource(R.string.windows_guide_details_reason, reason)) }
        }
        if (mode is ModeState.On) {
            // Not the green: it pauses both displays, so it must not look like the way forward.
            PageButton(stringResource(R.string.windows_guide_turn_off), onTurnOff, Modifier.fillMaxWidth())
        }

        // A returning helper may have used either route. Keep both within reach.
        if (settingUp && computerFirst) ComputerRoute(guide, computer) { computer = it }
        // Started from here, the line stays until Home takes over. From a computer there is none to show.
        if (settingUp || mode == ModeState.Connecting && underway) OnDeviceRoute(onDevice, shizuku, again, stop, onAsked)
        else if (mode == ModeState.Connecting) Says(stringResource(R.string.windows_guide_status_connecting))
        if (settingUp && !computerFirst) ComputerRoute(guide, computer) { computer = it }
        Disclosure(stringResource(R.string.windows_guide_know_heading), about, { about = it }) {
            // No helper runs or can be started where the mode is not supported.
            if (mode !is ModeState.Unsupported) {
                HelperFacts()
                Heading(stringResource(R.string.windows_guide_off_heading))
                WaysToStop(guide)
            }
            versionOf(mode)?.let {
                Heading(stringResource(R.string.windows_guide_details_heading))
                Detail(stringResource(R.string.windows_guide_details_version, it))
            }
        }
        footer()
    }
}

/** What the helper is for, what it may do, who can start it and how long it stays. */
@Composable
private fun HelperFacts() {
    for (fact in listOf(
        R.string.windows_guide_know_purpose, R.string.windows_guide_know_privileges,
        R.string.windows_guide_know_only_autobahn, R.string.windows_guide_know_bluetooth, R.string.windows_guide_know_again,
        R.string.windows_guide_know_anyone,
    )) Detail(stringResource(fact))
}

/** What stands one step away, small as every explanation in the settings. */
@Composable
internal fun Detail(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/**
 * Set up from a computer: the steps with this install's command to copy, behind one "Use a computer instead" step.
 */
@Composable
private fun ComputerRoute(guide: EnableGuide, open: Boolean, onChange: (Boolean) -> Unit) {
    Disclosure(stringResource(R.string.windows_guide_use_computer), open, onChange) {
        Detail(stringResource(R.string.windows_guide_access))
        Steps(guide.steps) { step ->
            if (guide.command in step) {
                step.substringBefore(guide.command).trim().takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyLarge)
                }
                CommandBlock(guide.command, clipLabel = guide.title)
                step.substringAfter(guide.command).trim().takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                Text(step, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** The ways to stop the helper besides Turn off, and to keep it from being started again. */
@Composable
private fun WaysToStop(guide: EnableGuide) {
    guide.turnOff.forEach { line ->
        if (guide.stopCommand in line) {
            line.substringBefore(guide.stopCommand).trim().takeIf { it.isNotEmpty() }?.let {
                Detail(it)
            }
            CommandBlock(guide.stopCommand, clipLabel = guide.title)
        } else {
            Detail(line)
        }
    }
}

/** A row that shows or hides [content] below it, and tells a screen reader which it is. */
@Composable
internal fun Disclosure(
    label: String,
    open: Boolean,
    onChange: (Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = stringResource(if (open) R.string.windows_guide_shown else R.string.windows_guide_hidden)
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(GROUP).background(c.surface).edged(GROUP)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { onChange(!open) }.heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics {
                    stateDescription = state
                    if (open) collapse { onChange(false); true } else expand { onChange(true); true }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, Modifier.weight(1f), c.onSurface, style = MaterialTheme.typography.titleMedium)
            Icon(
                painterResource(R.drawable.windows_ic_expand), contentDescription = null,
                modifier = Modifier.padding(start = 12.dp).size(24.dp).rotate(if (open) 180f else 0f), tint = c.onSurfaceVariant,
            )
        }
        if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), Arrangement.spacedBy(12.dp), content = content)
    }
}

/** A quiet heading over a group, like the app's section titles. */
@Composable
private fun Heading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp).semantics { heading() },
    )
}

/**
 * A command in a monospace block that scrolls sideways (the command is never broken into lines a person might type
 * wrongly), selectable. It is for a computer, so Share, which can take it there, comes before Copy.
 */
@Composable
private fun CommandBlock(command: String, clipLabel: String) {
    val context = LocalContext.current
    var copied by remember(command) { mutableStateOf(false) }
    var failure by remember(command) { mutableStateOf<Int?>(null) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = BUTTON,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionContainer {
                Text(
                    command,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                    softWrap = false,
                    maxLines = 1,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
            }
            val copies = stringResource(R.string.windows_guide_copy_description)
            val shares = stringResource(R.string.windows_guide_share_description)
            FlowRow(Modifier.align(Alignment.End), Arrangement.spacedBy(8.dp, Alignment.End), Arrangement.spacedBy(8.dp)) {
                PageButton(stringResource(R.string.windows_guide_share), {
                    failure = if (share(context, command)) null else R.string.windows_guide_share_failed
                }, Modifier.semantics { contentDescription = shares })
                PageButton(
                    stringResource(if (copied) R.string.windows_guide_copied else R.string.windows_guide_copy),
                    {
                        copied = runCatching {
                            val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
                            clipboard.setPrimaryClip(ClipData.newPlainText(clipLabel, command))
                        }.isSuccess
                        failure = if (copied) null else R.string.windows_guide_copy_failed
                    },
                    Modifier.semantics { contentDescription = copies },
                )
            }
            failure?.let { Says(stringResource(it)) }
        }
    }
}

private fun share(context: Context, text: String): Boolean = try {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: RuntimeException) {
    false
}

/** What the state means, or null where the page says it another way. */
@Composable
private fun statusText(mode: ModeState): String? = when (mode) {
    ModeState.Off, ModeState.Connecting -> null
    is ModeState.On -> stringResource(R.string.windows_guide_status_on)
    is ModeState.Lost -> lostText(mode.reason)
    is ModeState.Unsupported -> stringResource(R.string.windows_guide_status_unsupported)
}

@Composable
private fun lostText(reason: LostReason): String = when (reason) {
    is LostReason.CompanionStopped -> stringResource(R.string.windows_lost_stopped)
    is LostReason.CompanionOutdated -> stringResource(R.string.windows_lost_outdated)
    is LostReason.HandshakeFailed -> stringResource(R.string.windows_lost_handshake)
}

/** Why the helper stopped or can't run here, in its own words. */
private fun reasonOf(mode: ModeState): String? = when (mode) {
    is ModeState.Lost -> when (val r = mode.reason) {
        is LostReason.CompanionStopped -> r.detail
        is LostReason.CompanionOutdated -> null
        is LostReason.HandshakeFailed -> r.detail
    }

    is ModeState.Unsupported -> mode.reason
    else -> null
}?.takeIf { it.isNotBlank() }

private fun versionOf(mode: ModeState): String? = when (mode) {
    is ModeState.On -> mode.companionVersion
    is ModeState.Lost -> (mode.reason as? LostReason.CompanionOutdated)?.companionVersion
    else -> null
}
