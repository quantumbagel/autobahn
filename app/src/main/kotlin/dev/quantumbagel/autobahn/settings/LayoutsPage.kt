// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.profiles.LayoutShareSheet
import dev.quantumbagel.autobahn.render.PlanDrawing
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.ListRow
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import kotlinx.coroutines.launch

/**
 * Saved layouts: windows that were worth a name. One opens as a set; what is changed in that set later leaves the saved one as it is.
 * Without [textEntry] nothing can be named.
 */
@Composable
internal fun LayoutsPage(ui: HomeUiState, container: AppContainer, textEntry: Boolean, typingBlocked: String?, onHome: () -> Unit, onIntent: (HomeIntent) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val doc = ui.document
    var naming by remember { mutableStateOf<Naming?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    SharedLayouts(ui, container, container.layoutSharing, onIntent)
    if (textEntry && doc != null && !doc.layout.isBare) {
        val suggested = automaticName(doc, ui.namedScreens, container)
        SecondaryButton(stringResource(R.string.layouts_save), { naming = Naming(null, suggested) }, Modifier.fillMaxWidth(), icon = R.drawable.ic_add)
    } else if (!textEntry) typingBlocked?.let { Body(it, muted = true) }
    if (ui.savedScreens.isEmpty()) Body(stringResource(R.string.screens_none), muted = true)
    for (screen in ui.savedScreens) key(screen.name) {
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
            ListRow(
                title = screen.name, detail = container.contentNames(screen.layout), onClick = { open = screen.name.takeIf { it != open } },
                leading = { LayoutDrawing(container, screen.layout, doc?.rail ?: RailConfig(), ui.profile) },
            )
            if (open == screen.name) {
                PrimaryButton(stringResource(R.string.layouts_open), { onIntent(EditIntent.SwitchTo(screen.name)); onHome() }, Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                    if (textEntry) SecondaryButton(
                        stringResource(R.string.screens_rename_confirm), { naming = Naming(screen.name, screen.name) }, Modifier.weight(1f), icon = R.drawable.ic_edit,
                    )
                    SecondaryButton(
                        stringResource(R.string.layout_share), { scope.launch { LayoutShareSheet.open(context, container.layoutSharing, screen.name) } },
                        Modifier.weight(1f), icon = R.drawable.ic_share,
                    )
                    SecondaryButton(stringResource(R.string.screens_delete_confirm), { deleting = screen.name }, Modifier.weight(1f), icon = R.drawable.ic_trash)
                }
            }
        }
    }
    naming?.takeIf { textEntry }?.let { asked ->
        NameDialog(asked, ui.namedScreens, onDismiss = { naming = null }) { name ->
            naming = null
            onIntent(if (asked.from == null) EditIntent.SaveAs(name) else EditIntent.RenameScreen(asked.from, name))
        }
    }
    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.screens_delete_title, name)) },
            text = { Text(stringResource(R.string.screens_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    onIntent(EditIntent.DeleteScreen(name, confirmed = true))
                }) { Text(stringResource(R.string.screens_delete_confirm)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** What is being named: a new layout, or [from] by another name. */
private class Naming(val from: String?, val suggested: String)

@Composable
private fun NameDialog(asked: Naming, taken: List<String>, onDismiss: () -> Unit, onName: (String) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue(asked.suggested)) }
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    // After the tap that entered it, which puts the cursor where it landed.
    LaunchedEffect(focused) { if (focused) field = field.copy(selection = TextRange(0, field.text.length)) }
    val duplicate = taken.any { ScreenNames.same(it, field.text.trim()) && it != asked.from }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(asked.from?.let { stringResource(R.string.screens_rename_title, it) } ?: stringResource(R.string.save_as_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                OutlinedTextField(
                    field, { field = it.copy(text = it.text.take(ScreenLimits.MAX_NAME_LENGTH)) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.save_as_label)) }, singleLine = true, interactionSource = interactions,
                )
                if (duplicate) Text(stringResource(R.string.layout_name_taken))
            }
        },
        confirmButton = {
            TextButton(onClick = { onName(field.text.trim()) }, enabled = !duplicate && ScreenNames.normalize(field.text) != null) {
                Text(stringResource(if (asked.from == null) R.string.action_save else R.string.screens_rename_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** "Maps and Music": a name for what is on screen, from what its windows are called. */
@Composable
private fun automaticName(doc: ScreenDocument, taken: List<String>, container: AppContainer): String = ScreenNames.automatic(
    doc.layout.panes.filter { it.content != PaneContent.Empty }.map { container.contentName(it.content, LocalResources.current) }, taken,
    and = stringResource(R.string.layout_name_and), comma = stringResource(R.string.layout_name_comma), fallback = stringResource(R.string.layout_name_plain),
)

@Composable
private fun AppContainer.contentNames(layout: ScreenLayout): String =
    layout.panes.filter { it.content != PaneContent.Empty }.map { contentName(it.content, LocalResources.current) }.joinToString()

/** [layout] on this display, drawn. */
@Composable
internal fun LayoutDrawing(container: AppContainer, layout: ScreenLayout, rail: RailConfig, profile: DisplayProfile, height: Double = 40.0) {
    val solved = remember(layout, rail, profile) { container.solver.solve(ScreenDocument(revision = 1, layout = layout, rail = rail), profile) }
    PlanDrawing(solved.panes.map { it.boundsDp }, solved.contentDp, height / solved.contentDp.height, LocalPalette.current.onSurfaceMuted.toColor())
}
