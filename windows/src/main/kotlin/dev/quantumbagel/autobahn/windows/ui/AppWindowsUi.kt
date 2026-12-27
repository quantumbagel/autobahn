// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.windows.EnableGuide
import dev.quantumbagel.autobahn.windows.LostReason
import dev.quantumbagel.autobahn.windows.ModeLabel
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.R
import dev.quantumbagel.autobahn.windows.label
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuController

/** "App windows: off / starting / on / needs restart / not supported". Tapping it usually opens the App windows page. */
@Composable
fun AppWindowsChip(mode: ModeState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    AssistChip(onClick = onClick, label = { Text(chipText(mode)) }, modifier = modifier)
}

@Composable
fun chipText(mode: ModeState): String = stringResource(
    when (mode.label()) {
        ModeLabel.OFF -> R.string.windows_chip_off
        ModeLabel.CONNECTING -> R.string.windows_chip_connecting
        ModeLabel.ON -> R.string.windows_chip_on
        ModeLabel.NEEDS_RESTART -> R.string.windows_chip_needs_restart
        ModeLabel.UNSUPPORTED -> R.string.windows_chip_unsupported
    },
)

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
 * The App windows page: the state and what it means (with Turn off while on). While it is off, what the helper may do,
 * which stands before every way to start it, then set up on this phone with Shizuku ([shizuku]: one sentence and one
 * action) and, one step away, from a computer with this install's command to copy. How to stop the helper without the
 * button is one step away too, and the technical details come last. [onTurnOff] is called by Turn off.
 *
 * [showState]: name the state over its sentence, except Off, whose sentence stands alone. A caller whose own title
 * already says that App windows is needed leaves the name out.
 *
 * [shizuku] defaults to one for the real Shizuku; the page attaches it while shown and detaches it when it leaves.
 * Nothing on the page starts the helper except the person tapping Turn on (or Try again).
 */
@Composable
fun TurnOnAppWindowsPage(
    guide: EnableGuide,
    mode: ModeState,
    onTurnOff: () -> Unit,
    modifier: Modifier = Modifier,
    shizuku: ShizukuController = rememberShizukuController(guide.apkPath),
    showState: Boolean = true,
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
    val onDevice by shizuku.state.collectAsState()
    val settingUp = label == ModeLabel.OFF || label == ModeLabel.NEEDS_RESTART
    // Kept here, so a helper that connects and is lost again does not close what the person had open.
    var computer by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    var stopping by rememberSaveable { mutableStateOf(false) }
    var technical by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showState && mode != ModeState.Off) Text(
            appWindowsStateWord(mode),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        if (mode == ModeState.Connecting) Progress(stringResource(R.string.windows_guide_status_connecting))
        statusText(mode)?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        if (mode is ModeState.On) {
            // Not the accent: it pauses both displays, so it must not look like the way forward.
            Button(
                onClick = onTurnOff,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text(stringResource(R.string.windows_guide_turn_off)) }
        }

        if (settingUp) {
            Heading(stringResource(R.string.windows_guide_know_heading))
            HelperFacts()
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OnDeviceRoute(onDevice, shizuku)
                ComputerRoute(guide, computer) { computer = it }
            }
        }
        // No helper runs or can be started where the mode is not supported.
        if (mode !is ModeState.Unsupported) {
            // Nothing is left to decide once it is started, so what it may do is one step away then.
            if (!settingUp) Disclosure(stringResource(R.string.windows_guide_know_heading), about, { about = it }) {
                HelperFacts()
            }
            StopRoute(guide, stopping) { stopping = it }
        }

        val details = details(mode)
        val shizukuDetails = settingUp && hasShizukuDetails(onDevice)
        if (details.isNotEmpty() || shizukuDetails) {
            Disclosure(stringResource(R.string.windows_guide_details_heading), technical, { technical = it }) {
                details.forEach {
                    Text(
                        it, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (shizukuDetails) ShizukuDetails(onDevice)
            }
        }
    }
}

/** What the helper may do, who can start it and how long it stays. Always in view where it can be started. */
@Composable
private fun HelperFacts() {
    for (fact in listOf(
        R.string.windows_guide_know_privileges, R.string.windows_guide_know_only_autobahn,
        R.string.windows_guide_know_anyone, R.string.windows_guide_know_details,
    )) Text(stringResource(fact), style = MaterialTheme.typography.bodyLarge)
}

/**
 * Set up from a computer: the steps with this install's command to copy, behind one "Use a computer instead" step.
 */
@Composable
private fun ComputerRoute(guide: EnableGuide, open: Boolean, onChange: (Boolean) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Disclosure(stringResource(R.string.windows_guide_use_computer), open, onChange) {
        guide.steps.forEachIndexed { index, step ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "${index + 1}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = muted,
                    modifier = Modifier.widthIn(min = 16.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
    }
}

/** The ways to stop the helper besides Turn off, and to keep it from being started again. */
@Composable
private fun StopRoute(guide: EnableGuide, open: Boolean, onChange: (Boolean) -> Unit) {
    Disclosure(stringResource(R.string.windows_guide_off_heading), open, onChange) {
        guide.turnOff.forEach { line ->
            if (guide.stopCommand in line) {
                line.substringBefore(guide.stopCommand).trim().takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyLarge)
                }
                CommandBlock(guide.stopCommand, clipLabel = guide.title)
            } else {
                Text(line, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** A row that shows or hides [content] below it, and tells a screen reader which it is. */
@Composable
private fun Disclosure(
    label: String,
    open: Boolean,
    onChange: (Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = stringResource(if (open) R.string.windows_guide_shown else R.string.windows_guide_hidden)
    TextButton(
        onClick = { onChange(!open) },
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .semantics {
                stateDescription = state
                if (open) collapse { onChange(false); true } else expand { onChange(true); true }
            },
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Icon(
            painterResource(R.drawable.windows_ic_expand), contentDescription = null,
            modifier = Modifier.padding(start = 12.dp).size(24.dp).rotate(if (open) 180f else 0f),
        )
    }
    if (open) Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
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
 * wrongly), selectable, with Copy.
 */
@Composable
private fun CommandBlock(command: String, clipLabel: String) {
    val context = LocalContext.current
    var copied by remember(command) { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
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
            val description = stringResource(R.string.windows_guide_copy_description)
            Button(
                onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText(clipLabel, command))
                    copied = true
                },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier
                    .align(Alignment.End)
                    .heightIn(min = 56.dp)
                    .semantics { contentDescription = description },
            ) {
                Text(stringResource(if (copied) R.string.windows_guide_copied else R.string.windows_guide_copy))
            }
        }
    }
}

/** What the state means, or null where the page says it another way. */
@Composable
private fun statusText(mode: ModeState): String? = when (mode) {
    ModeState.Off -> stringResource(R.string.windows_guide_status_off)
    ModeState.Connecting -> null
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

/** The technical facts, last and muted: the helper's version, and the reason it stopped or cannot run here. */
@Composable
private fun details(mode: ModeState): List<String> {
    fun reason(detail: String): String? = detail.takeIf { it.isNotBlank() }
    return when (mode) {
        is ModeState.On -> listOf(stringResource(R.string.windows_guide_details_version, mode.companionVersion))
        is ModeState.Lost -> {
            val r = mode.reason
            val version = (r as? LostReason.CompanionOutdated)?.companionVersion
            val detail = when (r) {
                is LostReason.CompanionStopped -> r.detail
                is LostReason.CompanionOutdated -> r.detail
                is LostReason.HandshakeFailed -> r.detail
            }
            listOfNotNull(
                version?.let { stringResource(R.string.windows_guide_details_version, it) },
                reason(detail)?.let { stringResource(R.string.windows_guide_details_reason, it) },
            )
        }

        is ModeState.Unsupported -> listOf(stringResource(R.string.windows_guide_details_reason, mode.reason))
        ModeState.Off, ModeState.Connecting -> emptyList()
    }
}
