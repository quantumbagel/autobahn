// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointProblem
import dev.quantumbagel.autobahn.assistant.android.provider.Unreachable
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import dev.quantumbagel.autobahn.assistant.android.ui.BodyText
import dev.quantumbagel.autobahn.assistant.android.ui.Field
import dev.quantumbagel.autobahn.assistant.android.ui.GROUP_CORNER
import dev.quantumbagel.autobahn.assistant.android.ui.IconButtonLabelled
import dev.quantumbagel.autobahn.assistant.android.ui.LocalPaper
import dev.quantumbagel.autobahn.assistant.android.ui.PHONE_TARGET
import dev.quantumbagel.autobahn.assistant.android.ui.Toggle
import dev.quantumbagel.autobahn.assistant.android.ui.edged
import dev.quantumbagel.autobahn.assistant.android.ui.labelLines
import dev.quantumbagel.autobahn.assistant.android.ui.recognitionText
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * The assistant's settings: state in, [SettingsIntent]s out. [onBack] leaves the main page (null: the main page has
 * no back arrow, for a host that shows it as a column beside its own list); sub-pages go back to the main page. With
 * [besideList] the content starts under the title instead of sitting in the middle.
 * Each thing has one place: what Android allows is on the host's Setup, what goes where on Privacy. What it may do in which app is on the
 * app's own page, among the host's settings.
 * [onTry] opens Talk with a sentence in its text field, or with none for a first question; null where there is no Talk to go to.
 * The main page lists them in the order of [SETTINGS_ORDER]. Each page says what is sent where once, at the control it concerns.
 */
@Composable
fun AssistantSettingsScreen(
    state: AssistantSettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    besideList: Boolean = false,
    onTry: ((String) -> Unit)? = null,
) {
    // Android's switches, the speech engine's voices or Talk may have changed what these pages show.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onIntent(SettingsIntent.Refresh) }
    val toMain = { onIntent(SettingsIntent.Open(SettingsPage.MAIN)) }
    // Android's Back does what the arrow does. The handler added last is asked first, and a host may add its own after this
    // screen in the same composition, so this one waits until that is done.
    var hosted by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { hosted = true }
    if (hosted && state.page != SettingsPage.MAIN) BackHandler(onBack = toMain)
    val title = stringResource(
        when (state.page) {
            SettingsPage.MAIN -> R.string.assistant_settings_title
            SettingsPage.SAYINGS -> R.string.assistant_sayings_title
            SettingsPage.PROVIDER -> R.string.assistant_task_title
            SettingsPage.VOICE -> R.string.assistant_settings_voice
            SettingsPage.ASKING -> R.string.assistant_asking_title
            SettingsPage.SEARCH -> R.string.assistant_settings_search
            SettingsPage.MEMORY -> R.string.assistant_settings_memory
            SettingsPage.PRIVACY -> R.string.assistant_settings_privacy
        },
    )
    SettingsPageFrame(title, if (state.page == SettingsPage.MAIN) onBack else toMain, besideList, modifier) {
        when (state.page) {
            SettingsPage.MAIN -> MainPage(state, onIntent, onTry)
            SettingsPage.SAYINGS -> SayingsPage(state, onIntent, onTry)
            SettingsPage.PROVIDER -> AssistantSetup(state) { onIntent(ModelPageAction(state.modelRevision, it)) }
            SettingsPage.VOICE -> VoicePage(state, onRefresh = { onIntent(SettingsIntent.Refresh) }) {
                onIntent(ModelPageAction(state.modelRevision, it))
            }

            SettingsPage.ASKING -> AskingPage(state, onIntent)
            SettingsPage.SEARCH -> SearchPage(state, onIntent)
            SettingsPage.MEMORY -> MemoryPage(state, onIntent)
            SettingsPage.PRIVACY -> PrivacyPage(state, onIntent)
        }
    }
}

/** The main page's rows: first what it is good for and what it takes to work, then what it may do, then who gets to know what, and what it knows. */
private val SETTINGS_ORDER: List<SettingsPage> = listOf(
    SettingsPage.SAYINGS, SettingsPage.PROVIDER, SettingsPage.SEARCH, SettingsPage.VOICE, SettingsPage.ASKING,
    SettingsPage.PRIVACY, SettingsPage.MEMORY,
)

@Composable
private fun SettingsPageFrame(
    title: String,
    onBack: (() -> Unit)?,
    besideList: Boolean,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = MaterialTheme.colorScheme
    // The same ground as the host's own pages: a field, and the groups on it are paper.
    CompositionLocalProvider(LocalPaper provides false) { Column(modifier.fillMaxSize().background(c.background)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                IconButtonLabelled(R.drawable.assistant_ic_back, stringResource(R.string.assistant_back), onBack)
                Spacer(Modifier.width(4.dp))
            } else {
                Spacer(Modifier.width(20.dp).height(PHONE_TARGET))
            }
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = c.onSurface,
                maxLines = labelLines(),
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        }
        // The whole width scrolls; the content keeps the 640 dp reading column in the middle of it.
        Column(
            Modifier.fillMaxWidth().verticalScroll(key(title) { rememberScrollState() }),
            horizontalAlignment = if (besideList) Alignment.Start else Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
            Spacer(Modifier.height(24.dp))
        }
    } }
}

private val RowShape = RoundedCornerShape(GROUP_CORNER)

/** Rows that belong together, on one sheet of paper with hairlines from where the words begin, as the app's own pages have them. Each paints its own ground. */
@Composable
internal fun Rows(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    val line = if (c.outlineVariant == Color.White) c.outlineVariant else c.surfaceVariant
    CompositionLocalProvider(LocalPaper provides true) {
        Column(
            modifier.fillMaxWidth().clip(RowShape).edged(RowShape).drawBehind {
                drawRect(line)
                drawRect(c.surface, size = Size(16.dp.toPx(), size.height))
            },
            verticalArrangement = Arrangement.spacedBy(1.dp),
            content = content,
        )
    }
}

/** What every row in [Rows] looks like. [modifier] makes it a control; without one the row only informs. */
@Composable
internal fun PlainRow(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    warning: Boolean = false,
    muted: Boolean = false,
    end: @Composable () -> Unit = {},
) = Row(
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).then(modifier).heightIn(min = 58.dp)
        .padding(horizontal = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
        Text(
            title, style = MaterialTheme.typography.titleMedium,
            color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
        detail?.let { BodyText(it, muted = true, warning = warning) }
    }
    end()
}

@Composable
internal fun SwitchRow(
    title: String,
    detail: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) = PlainRow(title, Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange), detail) {
    Toggle(checked, enabled)
}

@Composable
internal fun NavRow(title: String, detail: String?, page: SettingsPage, onIntent: (SettingsIntent) -> Unit, warning: Boolean = false) =
    NavRow(title, detail, warning) { onIntent(SettingsIntent.Open(page)) }

/** For a page that isn't one of the assistant's. */
@Composable
internal fun NavRow(title: String, detail: String?, warning: Boolean = false, onOpen: () -> Unit) =
    PlainRow(title, Modifier.clickable(role = Role.Button, onClick = onOpen), detail, warning) { Chevron() }

@Composable
private fun Chevron(open: Boolean = false) = Icon(
    painterResource(R.drawable.assistant_ic_chevron),
    contentDescription = null,
    tint = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.rotate(if (open) 90f else 0f),
)

/** At the end of a row that deletes something, after a question. */
@Composable
internal fun TrashMark() = Icon(
    painterResource(R.drawable.assistant_ic_trash), contentDescription = null,
    tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp),
)

/** One of the [Choices]; the chosen one has the check. */
@Composable
internal fun RadioRow(label: String, selected: Boolean, detail: String? = null, onClick: () -> Unit) =
    PlainRow(label, Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick), detail) {
        // Its room is there before, so that no text moves under the finger.
        Box(Modifier.size(24.dp)) {
            if (selected) Icon(painterResource(R.drawable.assistant_ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }

/** [RadioRow]s of which one is chosen. */
@Composable
internal fun Choices(content: @Composable ColumnScope.() -> Unit) = Rows(Modifier.selectableGroup(), content)

/** The row that opens and closes what belongs to it; [summary] is what that stands at now. */
@Composable
private fun OpeningRow(title: String, summary: String?, open: Boolean, onToggle: () -> Unit) {
    val shown = stringResource(if (open) R.string.assistant_ui_opened else R.string.assistant_ui_closed)
    PlainRow(title, Modifier.clickable(role = Role.Button, onClick = onToggle).semantics { stateDescription = shown }, summary) { Chevron(open) }
}

/** A row among [Rows] that opens more of them in place. For what is seldom looked at. [whenOpen] stands there then instead of its [summary]. */
@Composable
internal fun FoldRow(
    title: String, summary: String?, modifier: Modifier = Modifier, whenOpen: String? = summary, content: @Composable ColumnScope.() -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    OpeningRow(title, if (open) whenOpen else summary, open) { open = !open }
    if (open) Column(modifier, verticalArrangement = Arrangement.spacedBy(1.dp), content = content)
}

/** A sentence among [Rows], about those it stands with. */
@Composable
internal fun RowNote(text: String) = BodyText(
    text, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 16.dp, vertical = 8.dp), muted = true,
)

/** One thing that is kept, with the button that forgets it after a question. */
@Composable
private fun ForgetRow(title: String, detail: String, description: String, onForget: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    PlainRow(title, detail = detail) { IconButtonLabelled(R.drawable.assistant_ic_trash, description, { asking = true }) }
    if (asking) ConfirmForget(
        stringResource(R.string.assistant_forget_title, title), stringResource(R.string.assistant_ui_memory_restart),
        onDismiss = { asking = false }, onConfirm = onForget,
    )
}

/** A row that opens more than rows right below it: texts, fields and buttons. The host keeps [open]. */
@Composable
internal fun Disclosure(
    title: String,
    summary: String?,
    open: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Rows { OpeningRow(title, summary, open, onToggle) }
    if (open) content()
}

/** A [Disclosure] that starts closed and that nothing else opens. */
@Composable
internal fun Disclosure(title: String, summary: String? = null, content: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(false) }
    Disclosure(title, summary, open, { open = !open }, content)
}

/** What changes by itself or by a press elsewhere on the page is read out. */
@Composable
internal fun Announced(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    verticalArrangement = Arrangement.spacedBy(4.dp),
    content = content,
)

/** The quiet label above a group of rows. */
@Composable
internal fun Section(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(top = 16.dp, start = 4.dp).semantics { heading() },
)

/** A sentence that matters at this control (cost, privacy, storage). Plain text, not a box. */
@Composable
internal fun Note(text: String, modifier: Modifier = Modifier, warning: Boolean = false) =
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 4.dp),
    )

/** A text field with its button at its side, on the height of its frame. */
@Composable
internal fun FieldRow(field: @Composable (Modifier) -> Unit, button: @Composable (Modifier) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    field(Modifier.weight(1f))
    button(Modifier)
}

/** A text field with its own Save. [secret] fields are masked and kept only in plain `remember`, never saved state. */
@Composable
internal fun FieldWithSave(
    label: String,
    initial: String,
    onSave: (String) -> Unit,
    error: String? = null,
    secret: Boolean = false,
    saveLabel: String = stringResource(R.string.assistant_save),
    note: @Composable (draft: String) -> Unit = {},
) {
    var text by remember(initial) { mutableStateOf(initial) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FieldRow({
            Field(
                text, { typed -> text = typed }, label, it, note = error, error = error != null, secret = secret,
                keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri, autoCorrectEnabled = false),
            )
        }) {
            BigButton(
                saveLabel,
                {
                    onSave(text)
                    if (secret) text = ""
                },
                it, enabled = if (secret) text.isNotBlank() else text != initial,
            )
        }
        note(text)
    }
}

/** A saved address whose query seems to carry a key: it works, but say where that key is kept (review N5). */
@Composable
internal fun QueryCredentialWarning(endpoint: String) {
    val name = EndpointPolicy.queryCredential(endpoint) ?: return
    Note(stringResource(R.string.assistant_endpoint_query_credential, name), warning = true)
}

@Composable
internal fun endpointError(p: EndpointProblem?): String? = p?.let {
    stringResource(
        when (it) {
            EndpointProblem.BLANK -> R.string.assistant_endpoint_blank
            EndpointProblem.NOT_A_URL -> R.string.assistant_endpoint_not_url
            EndpointProblem.NOT_HTTPS -> R.string.assistant_endpoint_not_https
            EndpointProblem.HAS_CREDENTIALS -> R.string.assistant_endpoint_credentials
        },
    )
}

/**
 * One key or token under its [title]. A saved one is a closed row with its mask; the field to replace it and Remove are
 * inside. Anything wrong with it, and its first entry, are open.
 */
@Composable
internal fun CredentialBlock(
    field: CredentialField,
    title: String,
    state: AssistantSettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    allowEntry: Boolean = true,
    label: String = stringResource(R.string.assistant_key_label),
) {
    val vault = state.credentials[field] ?: VaultState.Empty
    val problem = state.credentialProblem?.takeIf { it.first == field }?.second?.let { stringResource(secretText(it)) }
    val change: @Composable () -> Unit = {
        if (allowEntry) {
            key(field, vault) {
                FieldWithSave(
                    label, "", { onIntent(SettingsIntent.SetCredential(field, it)) }, problem, secret = true,
                    saveLabel = stringResource(
                        if (vault is VaultState.Empty) R.string.assistant_key_save else R.string.assistant_key_replace
                    ),
                )
            }
            Note(stringResource(R.string.assistant_key_storage))
        }
        if (vault !is VaultState.Empty) BigButton(
            stringResource(R.string.assistant_key_remove),
            { onIntent(SettingsIntent.RemoveCredential(field)) }, Modifier.fillMaxWidth(),
        )
    }
    if (vault is VaultState.Configured) {
        var open by remember(vault) { mutableStateOf(false) }
        Disclosure(
            title, stringResource(R.string.assistant_key_set, vault.masked),
            open || (allowEntry && problem != null), { open = !open },
        ) { change() }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Section(title)
        when (vault) {
            VaultState.Unreadable -> Note(stringResource(R.string.assistant_key_unreadable), warning = true)
            is VaultState.RemovalUnverified -> Note(stringResource(R.string.assistant_key_removal_unverified), warning = true)
            else -> Note(stringResource(R.string.assistant_key_none))
        }
        change()
    }
}

@Composable
private fun MainPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit, onTry: ((String) -> Unit)?) {
    val s = state.settings
    // A test that runs or failed keeps the form here, with what it said, also when the assistant was on before.
    val unfinished = state.testing || state.testResult.let { it != null && it != ConnectionTestResult.Ok }
    val settingUp = !state.isSetUp || unfinished
    Column {
        // Whatever is wrong with its setup, an assistant that is on can be turned off.
        if (s.enabled || state.taskConfigured && !unfinished) Rows {
            SwitchRow(
                stringResource(R.string.assistant_settings_switch),
                stringResource(
                    if (!s.enabled && state.lastTestFailure != null) R.string.assistant_ui_turn_on_untested
                    else R.string.assistant_models_switch_detail
                ),
                s.enabled,
            ) { onIntent(SettingsIntent.SetEnabled(it)) }
        }
        Announced {
            if (s.enabled && state.testResult == ConnectionTestResult.Ok) Note(stringResource(R.string.assistant_setup_done), Modifier.padding(top = 12.dp))
        }
    }
    // It works from here on, so that is what comes next, and what Android has to allow after it.
    if (s.enabled && state.testResult == ConnectionTestResult.Ok) {
        onTry?.let { BigButton(stringResource(R.string.assistant_first_question), { it("") }, Modifier.fillMaxWidth(), primary = true) }
    }
    if (settingUp) {
        AssistantSetup(state) { onIntent(ModelPageAction(state.modelRevision, it)) }
    }
    // Before the first provider there is nothing to set, and nothing kept that somebody may want to delete.
    if (!state.taskConfigured && state.memory.isEmpty() && state.peopleNames.isEmpty() && state.recordings.isEmpty()) return
    if (settingUp) Section(stringResource(R.string.assistant_setup_rest))
    Rows {
        if (s.enabled) SetupRow(state, onIntent)
        SETTINGS_ORDER.forEach { page ->
            if (page == SettingsPage.PROVIDER && settingUp) return@forEach
            val row = pageRow(page, state) ?: return@forEach
            NavRow(row.title, row.detail, page, onIntent, row.warning)
        }
    }
}

/** The way to the host's Setup while Android hasn't allowed something the person could use. There nobody asks in the car. */
@Composable
private fun SetupRow(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val waiting = state.needsWaiting.size
    if (waiting > 0) NavRow(
        stringResource(R.string.assistant_setup_page), pluralStringResource(R.plurals.assistant_setup_page_waiting, waiting, waiting),
        warning = state.assistedControl == ServiceState.STUCK,
    ) { onIntent(SettingsIntent.SetUp(OwnPage.SETUP)) }
}

private class PageRow(val title: String, val detail: String?, val warning: Boolean = false)

/** A page by its name, with how it stands now or, where the name doesn't say it, what is on it. */
@Composable
private fun pageRow(page: SettingsPage, state: AssistantSettingsUiState): PageRow? {
    val s = state.settings
    return when (page) {
        SettingsPage.MAIN -> null
        // The tools that say it are there only while the assistant is on.
        SettingsPage.SAYINGS ->
            if (s.enabled) PageRow(stringResource(R.string.assistant_sayings_title), null) else null

        SettingsPage.VOICE ->
            PageRow(stringResource(R.string.assistant_settings_voice), stringResource(R.string.assistant_settings_voice_detail))

        SettingsPage.PROVIDER -> {
            val failure = state.lastTestFailure
            PageRow(
                stringResource(R.string.assistant_task_title),
                when {
                    state.credentials[CredentialField.PROVIDER_KEY] == VaultState.Unreadable ->
                        stringResource(R.string.assistant_ui_enter_key_again)

                    !state.taskConfigured -> stringResource(R.string.assistant_task_missing)
                    failure != null -> stringResource(testResultText(failure))
                    else -> stringResource(
                        R.string.assistant_ui_provider_summary,
                        TaskPreset.forEndpoint(s.provider.endpoint)?.let { stringResource(it.label()) }.orEmpty(), s.provider.model,
                    )
                },
                warning = !state.taskConfigured || failure != null,
            )
        }

        SettingsPage.SEARCH -> PageRow(stringResource(R.string.assistant_settings_search), searchSummary(state), warning = state.searchUnfinished)

        SettingsPage.MEMORY -> PageRow(
            stringResource(R.string.assistant_settings_memory),
            if (state.memory.isEmpty()) null
            else pluralStringResource(R.plurals.assistant_ui_memory_summary, state.memory.size, state.memory.size),
        )

        SettingsPage.ASKING -> PageRow(stringResource(R.string.assistant_asking_title), stringResource(s.asking.label()))

        SettingsPage.PRIVACY ->
            PageRow(stringResource(R.string.assistant_settings_privacy), privacySummary(state), warning = state.recordingProblem != null)
    }
}

internal fun TaskPreset.label(): Int = when (this) {
    TaskPreset.CLAUDE -> R.string.assistant_task_claude
    TaskPreset.OPENAI -> R.string.assistant_task_openai
    TaskPreset.GEMINI -> R.string.assistant_task_gemini
    TaskPreset.OPENROUTER -> R.string.assistant_task_openrouter
    TaskPreset.CUSTOM -> R.string.assistant_task_custom
}

/** What it costs and what happens to what it gets, by the services' own pages on 30 December 2026. */
internal fun TaskPreset.terms(): Int = when (this) {
    // https://platform.claude.com/docs/en/about-claude/pricing, https://privacy.claude.com/en/articles/7996868
    TaskPreset.CLAUDE -> R.string.assistant_terms_no_training
    // https://developers.openai.com/api/docs/guides/your-data
    TaskPreset.OPENAI -> R.string.assistant_terms_no_training
    TaskPreset.GEMINI -> R.string.assistant_terms_gemini
    // https://openrouter.ai/docs/faq, https://openrouter.ai/docs/guides/privacy/data-collection
    TaskPreset.OPENROUTER -> R.string.assistant_terms_openrouter
    TaskPreset.CUSTOM -> R.string.assistant_terms_custom
}

/**
 * How a key is made there, by the services' own pages on 30 December 2026. That a subscription to their chat is billed separately:
 * https://support.claude.com/en/articles/9876003 and https://help.openai.com/en/articles/9039756. Some plans come with a credit for keys.
 */
internal fun TaskPreset.steps(): Int = when (this) {
    TaskPreset.CLAUDE -> R.string.assistant_steps_claude
    TaskPreset.OPENAI -> R.string.assistant_steps_openai
    TaskPreset.GEMINI -> R.string.assistant_steps_gemini
    TaskPreset.OPENROUTER -> R.string.assistant_steps_openrouter
    TaskPreset.CUSTOM -> R.string.assistant_steps_custom
}

/** The sentence for a connection test's answer. Pure, so the mapping is tested on the JVM. */
fun testResultText(r: ConnectionTestResult): Int = when (r) {
    ConnectionTestResult.Ok -> R.string.assistant_test_ok
    is ConnectionTestResult.Unauthorized -> R.string.assistant_test_unauthorized
    is ConnectionTestResult.NoCredit -> R.string.assistant_test_no_credit
    is ConnectionTestResult.Unreachable -> when (r.why) {
        Unreachable.NO_SUCH_HOST -> R.string.assistant_test_no_host
        Unreachable.REFUSED -> R.string.assistant_test_refused
        Unreachable.TIMED_OUT -> R.string.assistant_test_timed_out
        Unreachable.TLS -> R.string.assistant_test_tls
        Unreachable.NETWORK -> R.string.assistant_test_network
    }

    ConnectionTestResult.Malformed -> R.string.assistant_test_malformed
    is ConnectionTestResult.ToolsRefused -> R.string.assistant_test_tools_refused
    is ConnectionTestResult.UnexpectedStatus ->
        if (r.status == 404) R.string.assistant_failure_not_found else R.string.assistant_test_unexpected

    ConnectionTestResult.NotConfigured -> R.string.assistant_test_not_configured
}

/** The HTTP status behind a test's answer, for the details line under it; null when there is none. */
fun testResultStatus(r: ConnectionTestResult): Int? = when (r) {
    is ConnectionTestResult.Unauthorized -> r.status
    is ConnectionTestResult.NoCredit -> r.status
    is ConnectionTestResult.ToolsRefused -> r.status
    is ConnectionTestResult.UnexpectedStatus -> r.status
    else -> null
}

@Composable
private fun VoicePage(state: AssistantSettingsUiState, onRefresh: () -> Unit, onIntent: (SettingsIntent) -> Unit) {
    val s = state.settings
    Rows {
        LanguageRow(state, onIntent)
        val voice = s.provider.voice
        FoldRow(stringResource(R.string.assistant_voice_voice), voice ?: stringResource(R.string.assistant_voice_default), Modifier.selectableGroup()) {
            // The speech engine starts on its own time after the assistant was turned on.
            if (s.enabled && state.voices.isEmpty()) LaunchedEffect(Unit) {
                repeat(5) {
                    delay(1_000)
                    onRefresh()
                }
            }
            RadioRow(stringResource(R.string.assistant_voice_default), voice == null) { onIntent(SettingsIntent.SetVoice(null)) }
            state.voices.forEach { v -> RadioRow(v, voice == v) { onIntent(SettingsIntent.SetVoice(v)) } }
            RowNote(
                stringResource(
                    when {
                        state.voices.isNotEmpty() -> R.string.assistant_ui_voice_network
                        s.enabled -> R.string.assistant_ui_voice_only_default
                        else -> R.string.assistant_voice_none
                    }
                )
            )
        }
        SwitchRow(
            stringResource(R.string.assistant_talk_sounds),
            stringResource(R.string.assistant_talk_sounds_detail), s.sounds,
        ) { onIntent(SettingsIntent.SetSounds(it)) }
    }
    // Known only while the assistant is on; until then it would say that the phone has no speech recognition.
    if (s.enabled) Note(recognitionText(state.recognition))
    Note(stringResource(R.string.assistant_android_short))
    Note(stringResource(R.string.assistant_listen_after_questions))
}

/** In the phone's own words, as Android's settings have it. */
private fun languageName(tag: String): String =
    Locale.forLanguageTag(tag).displayName.replaceFirstChar { it.titlecase() }.ifEmpty { tag }

@Composable
private fun LanguageRow(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val s = state.settings
    val phones = stringResource(R.string.assistant_speech_language_phone)
    FoldRow(stringResource(R.string.assistant_speech_language), s.speechLanguage?.let(::languageName) ?: phones, Modifier.selectableGroup()) {
        val offered = state.speechLanguages.orEmpty()
        RadioRow(phones, s.speechLanguage == null) { onIntent(SettingsIntent.SetSpeechLanguage(null)) }
        // One chosen before stays here, whatever the recognizer says today.
        (offered + listOfNotNull(s.speechLanguage)).distinct().sortedBy(::languageName).forEach { tag ->
            RadioRow(languageName(tag), s.speechLanguage == tag) { onIntent(SettingsIntent.SetSpeechLanguage(tag)) }
        }
        RowNote(
            stringResource(
                when {
                    !s.enabled -> R.string.assistant_speech_language_off
                    state.speechLanguages?.isEmpty() == true -> R.string.assistant_speech_language_none
                    else -> R.string.assistant_speech_language_detail
                }
            )
        )
    }
}

@Composable
private fun MemoryPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    // Asked again when there is something else to forget than what the question was about.
    var forgetting by remember(state.memory) { mutableStateOf(false) }
    Note(stringResource(R.string.assistant_memory_intro))
    Announced { if (state.forgetFailed) Note(stringResource(R.string.assistant_ui_memory_storage_problem), warning = true) }
    if (state.memory.isEmpty()) Note(stringResource(R.string.assistant_memory_empty))
    else Rows {
        state.memory.forEach { pref ->
            key(pref.key) {
                val name = memoryName(pref.key)
                ForgetRow(name, pref.value, stringResource(R.string.assistant_people_forget_name, name)) { onIntent(SettingsIntent.ForgetMemory(pref.key)) }
            }
        }
    }
    if (state.peopleNames.isNotEmpty()) {
        Section(stringResource(R.string.assistant_people_names))
        Rows {
            state.peopleNames.forEach { (called, name) ->
                key(called) {
                    ForgetRow(called, name, stringResource(R.string.assistant_people_forget_name, called)) { onIntent(SettingsIntent.ForgetName(called)) }
                }
            }
        }
        Note(stringResource(R.string.assistant_people_names_about))
    }
    // It is there also when the lists are empty: a damaged file may have been kept aside, and the ways through apps are in none of them.
    Rows {
        PlainRow(
            stringResource(R.string.assistant_memory_forget_all), Modifier.clickable(role = Role.Button) { forgetting = true },
            stringResource(R.string.assistant_ways_about),
        ) { TrashMark() }
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        if (state.forgetAllFailed) Note(stringResource(R.string.assistant_forget_all_failed), warning = true)
    }
    if (forgetting) ConfirmForget(
        stringResource(R.string.assistant_forget_all_title),
        stringResource(R.string.assistant_forget_all_body),
        onDismiss = { forgetting = false },
        onConfirm = { onIntent(SettingsIntent.ForgetAllMemory) },
    )
}

@Composable
internal fun ConfirmForget(
    title: String, body: String, onDismiss: () -> Unit, onConfirm: () -> Unit, confirm: Int = R.string.assistant_memory_forget,
) = Dialog(onDismiss) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    CompositionLocalProvider(LocalPaper provides true) {
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().clip(shape).background(c.surface).edged(shape).semantics { paneTitle = title }
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 20.dp),
        ) {
            Text(title, Modifier.semantics { heading() }, c.onSurface, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
            Spacer(Modifier.height(8.dp))
            BodyText(body, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), muted = true)
            Spacer(Modifier.height(20.dp))
            val yes: @Composable (Modifier) -> Unit = {
                BigButton(
                    stringResource(confirm),
                    {
                        onDismiss()
                        onConfirm()
                    },
                    it, deletes = true,
                )
            }
            val no: @Composable (Modifier) -> Unit = { BigButton(stringResource(R.string.assistant_forget_cancel), onDismiss, it) }
            // Beside each other, and under each other with large letters.
            if (labelLines() > 1) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                yes(Modifier.fillMaxWidth())
                no(Modifier.fillMaxWidth())
            } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                no(Modifier.weight(1f))
                yes(Modifier.weight(1f))
            }
        }
    }
}

/** `favorite_music` as a person writes it. The stored key stays as it is. */
internal fun memoryName(key: String): String = key.replace('_', ' ').replaceFirstChar { it.uppercase() }
