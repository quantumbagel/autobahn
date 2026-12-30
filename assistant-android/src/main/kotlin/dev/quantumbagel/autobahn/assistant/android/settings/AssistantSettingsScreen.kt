// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.ports.AppCapabilities
import dev.quantumbagel.autobahn.assistant.android.ports.AppWindowsHint
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowsing
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointPolicy
import dev.quantumbagel.autobahn.assistant.android.provider.EndpointProblem
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.Unreachable
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.android.ui.BigButton
import dev.quantumbagel.autobahn.assistant.android.ui.BodyText
import dev.quantumbagel.autobahn.assistant.android.ui.CONTROL_CORNER
import dev.quantumbagel.autobahn.assistant.android.ui.IconButtonLabelled
import dev.quantumbagel.autobahn.assistant.android.ui.PHONE_TARGET
import dev.quantumbagel.autobahn.assistant.android.ui.Title
import dev.quantumbagel.autobahn.assistant.android.ui.labelLines
import dev.quantumbagel.autobahn.assistant.android.ui.recognitionText
import dev.quantumbagel.autobahn.assistant.gate.Asking
import dev.quantumbagel.autobahn.assistant.gate.AskingTopic
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.provider.Verbosity
import dev.quantumbagel.autobahn.core.screen.HostingMode
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * The assistant's settings: state in, [SettingsIntent]s out. [onBack] leaves the main page (null: the main page has
 * no back arrow, for a host that shows it as a column beside its own list); sub-pages go back to the main page. With
 * [besideList] the content starts under the title instead of sitting in the middle.
 * The main page lists what a person wants, in this order: the switch, Ready for the car, Voice, Provider, Search, Memory, When to ask, Private data, App
 * permissions, Media access, Assisted control, Privacy. Each page says what is sent where once, at the control it
 * concerns; the Privacy page has the long form.
 */
@Composable
fun AssistantSettingsScreen(
    state: AssistantSettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    besideList: Boolean = false,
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
            SettingsPage.READY -> R.string.assistant_ready_title
            SettingsPage.PROVIDER -> R.string.assistant_task_title
            SettingsPage.VOICE -> R.string.assistant_settings_voice
            SettingsPage.ASKING -> R.string.assistant_asking_title
            SettingsPage.SHARING -> R.string.assistant_sharing_title
            SettingsPage.APPS -> R.string.assistant_settings_apps
            SettingsPage.SEARCH -> R.string.assistant_settings_search
            SettingsPage.MEDIA -> R.string.assistant_settings_media
            SettingsPage.ASSISTED_CONTROL -> R.string.assistant_settings_assisted
            SettingsPage.MEMORY -> R.string.assistant_settings_memory
            SettingsPage.PRIVACY -> R.string.assistant_settings_privacy
        },
    )
    SettingsPageFrame(title, if (state.page == SettingsPage.MAIN) onBack else toMain, besideList, modifier) {
        when (state.page) {
            SettingsPage.MAIN -> MainPage(state, onIntent)
            SettingsPage.READY -> ReadyForCarPage(state, onIntent)
            SettingsPage.PROVIDER -> {
                AssistantSetup(state) { onIntent(ModelPageAction(state.modelRevision, it)) }
                SessionUsageSection(state.usage, onIntent)
            }

            SettingsPage.VOICE -> VoicePage(state, onRefresh = { onIntent(SettingsIntent.Refresh) }) {
                onIntent(ModelPageAction(state.modelRevision, it))
            }

            SettingsPage.ASKING -> AskingPage(state, onIntent)
            SettingsPage.SHARING -> SharingPage(state, onIntent)
            SettingsPage.APPS -> AppsPage(state, onIntent)
            SettingsPage.SEARCH -> SearchPage(state, onIntent)
            SettingsPage.MEDIA -> MediaPage(state, onIntent)
            SettingsPage.ASSISTED_CONTROL -> AssistedPage(state, onIntent)
            SettingsPage.MEMORY -> MemoryPage(state, onIntent)
            SettingsPage.PRIVACY -> PrivacyPage()
        }
    }
}

/** The order of the main page's rows: what a person looks for first comes first. */
val SETTINGS_ORDER: List<SettingsPage> = listOf(
    SettingsPage.READY, SettingsPage.VOICE, SettingsPage.PROVIDER, SettingsPage.SEARCH, SettingsPage.MEMORY, SettingsPage.ASKING, SettingsPage.SHARING,
    SettingsPage.APPS, SettingsPage.MEDIA, SettingsPage.ASSISTED_CONTROL, SettingsPage.PRIVACY,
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
    // The same ground and row tone as the host's own pages: surface, with rows one step raised.
    Column(modifier.fillMaxSize().background(c.surface)) {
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
                Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

private val RowShape = RoundedCornerShape(CONTROL_CORNER)

/** A settings row: full width, at least the phone target, in the surface tone. */
internal fun Modifier.settingsRow(tone: Color): Modifier = this
    .fillMaxWidth()
    .heightIn(min = PHONE_TARGET)
    .clip(RowShape)
    .background(tone)

@Composable
internal fun SwitchRow(
    title: String,
    detail: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.settingsRow(MaterialTheme.colorScheme.surfaceContainerHigh)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Title(title)
            detail?.let { BodyText(it, muted = true) }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun NavRow(
    title: String,
    detail: String,
    page: SettingsPage,
    onIntent: (SettingsIntent) -> Unit,
    warning: Boolean = false,
) {
    Row(
        Modifier.settingsRow(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(role = Role.Button) { onIntent(SettingsIntent.Open(page)) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Title(title)
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Icon(
            painterResource(R.drawable.assistant_ic_chevron),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun RadioRow(label: String, selected: Boolean, detail: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = PHONE_TARGET).clip(RowShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = if (detail == null) 0.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            detail?.let { BodyText(it, muted = true) }
        }
    }
}

/** [RadioRow]s of which one is chosen. */
@Composable
internal fun Choices(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().selectableGroup(), content = content)

/** A row that opens what belongs to it right below; [summary] is what it stands at now. The host keeps [open]. */
@Composable
internal fun Disclosure(
    title: String,
    summary: String?,
    open: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shown = stringResource(if (open) R.string.assistant_workflow_opened else R.string.assistant_workflow_closed)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.settingsRow(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = shown }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Title(title)
                summary?.let { BodyText(it, muted = true) }
            }
            Spacer(Modifier.width(12.dp))
            Icon(
                painterResource(R.drawable.assistant_ic_chevron),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.rotate(if (open) 90f else 0f),
            )
        }
        if (open) content()
    }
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
internal fun Note(text: String, warning: Boolean = false) =
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

/** A text field with its own Save. [secret] fields are masked and kept only in plain `remember`, never saved state. */
@Composable
private fun FieldWithSave(
    label: String,
    initial: String,
    onSave: (String) -> Unit,
    error: String? = null,
    secret: Boolean = false,
    saveLabel: String = stringResource(R.string.assistant_save),
    keyboard: KeyboardType = KeyboardType.Uri,
    note: @Composable (draft: String) -> Unit = {},
) {
    var text by remember(initial) { mutableStateOf(initial) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(label) },
            singleLine = true,
            isError = error != null,
            supportingText = error?.let { e -> { Text(e) } },
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (secret) KeyboardType.Password else keyboard,
                autoCorrectEnabled = false
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        note(text)
        BigButton(
            saveLabel, null,
            {
                onSave(text)
                if (secret) text = ""
            },
            Modifier.align(Alignment.End), enabled = if (secret) text.isNotBlank() else text != initial,
        )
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
            stringResource(R.string.assistant_key_remove), null,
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
private fun MainPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val s = state.settings
    // A test that runs or failed keeps the form here, with what it said, also when the assistant was on before.
    val unfinished = state.testing || state.testResult.let { it != null && it != ConnectionTestResult.Ok }
    val settingUp = !state.taskConfigured || unfinished
    // Whatever is wrong with its setup, an assistant that is on can be turned off.
    if (s.enabled || !settingUp) SwitchRow(
        stringResource(R.string.assistant_settings_switch),
        stringResource(
            if (!s.enabled && state.lastTestFailure != null) R.string.assistant_ui_turn_on_untested
            else R.string.assistant_models_switch_detail
        ),
        s.enabled,
    ) { onIntent(SettingsIntent.SetEnabled(it)) }
    Announced {
        if (s.enabled && state.testResult == ConnectionTestResult.Ok) Note(stringResource(R.string.assistant_setup_done))
    }
    if (s.enabled && state.testResult == ConnectionTestResult.Ok && state.needsWaiting > 0) BigButton(
        stringResource(R.string.assistant_ready_offer), null, { onIntent(SettingsIntent.Open(SettingsPage.READY)) },
        Modifier.fillMaxWidth(), primary = true,
    )
    if (settingUp) {
        AssistantSetup(state) { onIntent(ModelPageAction(state.modelRevision, it)) }
        Section(stringResource(R.string.assistant_setup_rest))
    } else {
        RetiredModelNotice(state) { onIntent(ModelPageAction(state.modelRevision, it)) }
    }
    SETTINGS_ORDER.forEach { page ->
        if (page == SettingsPage.PROVIDER && settingUp) return@forEach
        val row = pageRow(page, state) ?: return@forEach
        NavRow(row.title, row.detail, page, onIntent, row.warning)
    }
}

private class PageRow(val title: String, val detail: String, val warning: Boolean = false)

/** What a page is about, and how it stands now. */
@Composable
private fun pageRow(page: SettingsPage, state: AssistantSettingsUiState): PageRow? {
    val s = state.settings
    return when (page) {
        SettingsPage.MAIN -> null
        SettingsPage.READY -> PageRow(stringResource(R.string.assistant_ready_title), needsSummary(state))
        SettingsPage.VOICE -> voiceRow(state)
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
                        stringResource(TaskPreset.forEndpoint(s.provider.endpoint).label()), s.provider.model,
                    )
                },
                warning = !state.taskConfigured || failure != null,
            )
        }

        SettingsPage.SEARCH -> PageRow(
            stringResource(R.string.assistant_settings_search),
            stringResource(
                R.string.assistant_ui_search_summary, searchState(state, SearchKind.WEB), searchState(state, SearchKind.PLACES),
            ),
            warning = SearchKind.entries.any { s.searchMode(it) != SearchMode.OFF && !state.searchConfigured(it) },
        )

        SettingsPage.MEMORY -> PageRow(
            stringResource(R.string.assistant_settings_memory),
            if (state.memory.isEmpty()) stringResource(R.string.assistant_settings_memory_detail)
            else pluralStringResource(R.plurals.assistant_ui_memory_summary, state.memory.size, state.memory.size),
        )

        SettingsPage.ASKING -> PageRow(stringResource(R.string.assistant_asking_title), stringResource(s.asking.label()))

        SettingsPage.SHARING -> PageRow(stringResource(R.string.assistant_sharing_title), sharingSummary(state))

        SettingsPage.APPS ->
            PageRow(stringResource(R.string.assistant_settings_apps), stringResource(R.string.assistant_settings_apps_detail))

        SettingsPage.MEDIA ->
            accessRow(stringResource(R.string.assistant_settings_media), s.mediaAccessOptIn, state.mediaAccess)

        SettingsPage.ASSISTED_CONTROL ->
            accessRow(stringResource(R.string.assistant_settings_assisted), s.assistedControlOptIn, state.assistedControl)

        SettingsPage.PRIVACY ->
            PageRow(stringResource(R.string.assistant_settings_privacy), stringResource(R.string.assistant_settings_privacy_detail))
    }
}

@Composable
private fun voiceRow(state: AssistantSettingsUiState): PageRow {
    val s = state.settings
    val ready = when (s.voiceMode) {
        VoiceMode.ANDROID -> true
        VoiceMode.GEMINI_LIVE -> state.liveConfigured && state.taskConfigured
    }
    val detail = when (s.voiceMode) {
        VoiceMode.ANDROID -> stringResource(R.string.assistant_android_mode)
        VoiceMode.GEMINI_LIVE -> stringResource(
            when {
                !state.liveConfigured -> R.string.assistant_live_missing
                !state.taskConfigured -> R.string.assistant_live_needs_task
                else -> R.string.assistant_ui_live_summary
            }
        )
    }
    return PageRow(stringResource(R.string.assistant_settings_voice), detail, warning = !ready)
}

@Composable
private fun accessRow(title: String, wanted: Boolean, access: SpecialAccessState): PageRow {
    val waiting = wanted && !access.grantedInAndroid
    return PageRow(
        title,
        stringResource(
            when {
                !wanted -> R.string.assistant_state_off
                waiting -> R.string.assistant_ui_access_waiting
                else -> R.string.assistant_state_on
            }
        ),
        warning = waiting,
    )
}

/** The name of a kind's chosen service, "Off", or that it still needs something. */
@Composable
private fun searchState(state: AssistantSettingsUiState, kind: SearchKind): String {
    val mode = state.settings.searchMode(kind)
    return stringResource(
        if (mode != SearchMode.OFF && !state.searchConfigured(kind)) R.string.assistant_ui_search_needs_setup
        else searchLabel(kind, mode)
    )
}

internal fun searchLabel(kind: SearchKind, mode: SearchMode): Int = when (mode) {
    SearchMode.OFF -> R.string.assistant_search_off
    SearchMode.CUSTOM -> R.string.assistant_ui_search_own
    SearchMode.DIRECT -> if (kind == SearchKind.WEB) R.string.assistant_ui_search_tavily else R.string.assistant_ui_search_google
    SearchMode.SERVICE -> R.string.assistant_ui_search_service
}

internal fun TaskPreset.label(): Int = when (this) {
    TaskPreset.CLAUDE -> R.string.assistant_task_claude
    TaskPreset.OPENAI -> R.string.assistant_task_openai
    TaskPreset.GEMINI -> R.string.assistant_task_gemini
    TaskPreset.OPENROUTER -> R.string.assistant_task_openrouter
    TaskPreset.CUSTOM -> R.string.assistant_task_custom
}

/** The sentence for a connection test's answer. Pure, so the mapping is tested on the JVM. */
fun testResultText(r: ConnectionTestResult): Int = when (r) {
    ConnectionTestResult.Ok -> R.string.assistant_test_ok
    is ConnectionTestResult.Unauthorized -> R.string.assistant_test_unauthorized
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
    is ConnectionTestResult.ToolsRefused -> r.status
    is ConnectionTestResult.UnexpectedStatus -> r.status
    else -> null
}

private fun VoiceMode.label(): Int = when (this) {
    VoiceMode.ANDROID -> R.string.assistant_android_mode
    VoiceMode.GEMINI_LIVE -> R.string.assistant_live_mode
}

/** Who gets what, the cost and the fallback, before a mode is chosen. */
private fun VoiceMode.whoHears(): Int = when (this) {
    VoiceMode.ANDROID -> R.string.assistant_android_short
    VoiceMode.GEMINI_LIVE -> R.string.assistant_live_short
}

/**
 * The choice only shows a mode's own settings. A mode is put to use by its own control below what it sends and costs, so
 * looking at a voice service neither lets it hear anything nor ends the one in use.
 */
@Composable
private fun VoicePage(state: AssistantSettingsUiState, onRefresh: () -> Unit, onIntent: (SettingsIntent) -> Unit) {
    val s = state.settings
    val used = s.voiceMode
    var shown by remember { mutableStateOf(used) }
    Section(stringResource(R.string.assistant_ui_voice_how))
    Choices {
        VoiceMode.entries.forEach { mode ->
            RadioRow(stringResource(mode.label()), shown == mode, stringResource(mode.whoHears())) { shown = mode }
        }
    }
    Announced {
        if (shown != used) Note(stringResource(R.string.assistant_ui_voice_not_used, stringResource(used.label())), warning = true)
    }
    if (!state.taskConfigured) NavRow(
        stringResource(R.string.assistant_task_title), stringResource(R.string.assistant_task_missing),
        SettingsPage.PROVIDER, onIntent, warning = true,
    )
    when (shown) {
        VoiceMode.ANDROID -> AndroidVoice(state, used, onRefresh, onIntent)
        VoiceMode.GEMINI_LIVE -> LiveSettings(state, used, onIntent)
    }
    Section(stringResource(R.string.assistant_ui_replies))
    val lengths = listOf(
        Verbosity.BRIEF to R.string.assistant_verbosity_brief,
        Verbosity.NORMAL to R.string.assistant_verbosity_normal,
        Verbosity.DETAILED to R.string.assistant_verbosity_detailed,
    )
    val length = s.provider.verbosity
    Disclosure(stringResource(R.string.assistant_voice_length), stringResource(lengths.first { it.first == length }.second)) {
        Choices {
            lengths.forEach { (v, label) ->
                RadioRow(stringResource(label), length == v) { onIntent(SettingsIntent.SetVerbosity(v)) }
            }
        }
    }
    SwitchRow(
        stringResource(R.string.assistant_talk_sounds),
        stringResource(R.string.assistant_talk_sounds_detail), s.sounds,
    ) { onIntent(SettingsIntent.SetSounds(it)) }
}

/** In the phone's own words, as Android's settings have it. */
private fun languageName(tag: String): String =
    Locale.forLanguageTag(tag).displayName.replaceFirstChar { it.titlecase() }.ifEmpty { tag }

@Composable
private fun AndroidVoice(
    state: AssistantSettingsUiState,
    used: VoiceMode,
    onRefresh: () -> Unit,
    onIntent: (SettingsIntent) -> Unit,
) {
    val s = state.settings
    Disclosure(stringResource(R.string.assistant_ui_data_and_costs)) {
        Note(stringResource(R.string.assistant_android_explained))
        Note(stringResource(R.string.assistant_model_cost))
    }
    if (used != VoiceMode.ANDROID) BigButton(
        stringResource(R.string.assistant_ui_use_android), null,
        { onIntent(SettingsIntent.UseVoice(VoiceMode.ANDROID)) }, Modifier.fillMaxWidth(), primary = true,
    )
    // Known only while the assistant is on; until then it would say that the phone has no speech recognition.
    if (s.enabled) Note(recognitionText(state.recognition))
    SwitchRow(
        stringResource(R.string.assistant_listen_after_questions),
        stringResource(R.string.assistant_listen_after_questions_detail), s.listenAfterQuestions,
    ) { onIntent(SettingsIntent.SetListenAfterQuestions(it)) }
    val phones = stringResource(R.string.assistant_speech_language_phone)
    Disclosure(stringResource(R.string.assistant_speech_language), s.speechLanguage?.let(::languageName) ?: phones) {
        val offered = state.speechLanguages.orEmpty()
        Choices {
            RadioRow(phones, s.speechLanguage == null) { onIntent(SettingsIntent.SetSpeechLanguage(null)) }
            // One chosen before stays here, whatever the recognizer says today.
            (offered + listOfNotNull(s.speechLanguage)).distinct().sortedBy(::languageName).forEach { tag ->
                RadioRow(languageName(tag), s.speechLanguage == tag) { onIntent(SettingsIntent.SetSpeechLanguage(tag)) }
            }
        }
        Note(
            stringResource(
                when {
                    !s.enabled -> R.string.assistant_speech_language_off
                    state.speechLanguages?.isEmpty() == true -> R.string.assistant_speech_language_none
                    else -> R.string.assistant_speech_language_detail
                }
            )
        )
    }
    val voice = s.provider.voice
    Disclosure(stringResource(R.string.assistant_voice_voice), voice ?: stringResource(R.string.assistant_voice_default)) {
        // The speech engine starts on its own time after the assistant was turned on.
        if (s.enabled && state.voices.isEmpty()) LaunchedEffect(Unit) {
            repeat(5) {
                delay(1_000)
                onRefresh()
            }
        }
        Choices {
            RadioRow(stringResource(R.string.assistant_voice_default), voice == null) { onIntent(SettingsIntent.SetVoice(null)) }
            state.voices.forEach { v -> RadioRow(v, voice == v) { onIntent(SettingsIntent.SetVoice(v)) } }
        }
        Note(
            stringResource(
                when {
                    state.voices.isNotEmpty() -> R.string.assistant_ui_voice_network
                    s.enabled -> R.string.assistant_ui_voice_only_default
                    else -> R.string.assistant_voice_none
                }
            )
        )
    }
}

@Composable
private fun LiveSettings(state: AssistantSettingsUiState, used: VoiceMode, onIntent: (SettingsIntent) -> Unit) {
    val s = state.settings
    val inUse = used == VoiceMode.GEMINI_LIVE
    Note(stringResource(R.string.assistant_ui_live_sends))
    Disclosure(stringResource(R.string.assistant_ui_data_and_costs)) {
        listOf(
            R.string.assistant_live_disclosure, R.string.assistant_ui_live_resume, R.string.assistant_live_turns,
            R.string.assistant_live_setup,
        ).forEach { Note(stringResource(it)) }
    }
    when {
        !state.liveConfigured -> if (inUse) Note(stringResource(R.string.assistant_live_missing), warning = true)
        !state.taskConfigured -> Note(stringResource(R.string.assistant_live_needs_task), warning = true)
        else -> Note(stringResource(R.string.assistant_live_configured))
    }
    CredentialBlock(CredentialField.GEMINI_LIVE_KEY, stringResource(R.string.assistant_live_key), state, onIntent)
    Disclosure(
        stringResource(R.string.assistant_ui_model_and_voice),
        stringResource(R.string.assistant_ui_provider_summary, s.liveModel, s.liveVoice),
    ) {
        var model by remember(s.liveModel) { mutableStateOf(s.liveModel) }
        val valid = validLiveModel(model)
        OutlinedTextField(
            value = model, onValueChange = { model = it }, singleLine = true,
            label = { Text(stringResource(R.string.assistant_live_model)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            isError = !valid, modifier = Modifier.fillMaxWidth(),
        )
        if (!valid) Note(stringResource(R.string.assistant_live_invalid), warning = true)
        BigButton(
            stringResource(R.string.assistant_save), null, { onIntent(SettingsIntent.SetLiveModel(model)) },
            Modifier.align(Alignment.End), enabled = valid && model.trim() != s.liveModel,
        )
        Section(stringResource(R.string.assistant_live_voice))
        Choices {
            liveVoices.forEach { name ->
                RadioRow(name, s.liveVoice == name) { onIntent(SettingsIntent.SetLiveVoice(name)) }
            }
        }
    }
    SwitchRow(
        stringResource(R.string.assistant_live_research),
        stringResource(R.string.assistant_live_research_detail), s.liveResearchAnswers,
    ) { onIntent(SettingsIntent.SetLiveResearchAnswers(it)) }
    Section(stringResource(R.string.assistant_live_follow_ups))
    Choices {
        RadioRow(stringResource(R.string.assistant_live_manual), !s.liveFollowUps) {
            onIntent(SettingsIntent.SetLiveFollowUps(false))
        }
        RadioRow(stringResource(R.string.assistant_live_automatic), s.liveFollowUps) {
            onIntent(SettingsIntent.SetLiveFollowUps(true))
        }
    }
    if (!inUse) {
        BigButton(
            stringResource(R.string.assistant_ui_use_live), null,
            { onIntent(SettingsIntent.UseVoice(VoiceMode.GEMINI_LIVE)) }, Modifier.fillMaxWidth(), primary = true,
            enabled = state.liveConfigured,
        )
        if (!state.liveConfigured) Note(stringResource(R.string.assistant_ui_use_live_first))
    }
}

@Composable
private fun AppsPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    // The same for every app, so it is said once.
    Note(stringResource(R.string.assistant_apps_intro))
    if (state.settings.asking.of(AskingTopic.NEW_APPS) == Asking.NEVER) Note(stringResource(R.string.assistant_asking_apps_note))
    Note(stringResource(R.string.assistant_apps_control_detail))
    Note(stringResource(R.string.assistant_apps_share_detail))
    if (state.apps.any { it.control is ControlAvailability.Unavailable }) {
        Note(stringResource(R.string.assistant_apps_control_unavailable))
    }
    state.apps.firstNotNullOfOrNull { it.appWindows }?.let { Note(stringResource(appWindowsText(it))) }
    if (state.apps.isEmpty()) return Note(stringResource(R.string.assistant_apps_none))
    var query by remember { mutableStateOf("") }
    OutlinedTextField(
        value = query, onValueChange = { query = it }, singleLine = true,
        label = { Text(stringResource(R.string.assistant_ui_apps_find)) }, modifier = Modifier.fillMaxWidth(),
    )
    // Allowed apps come first, but none moves away under the finger that allows or stops it.
    val packages = state.apps.map { it.packageName }
    val order = remember(packages) {
        state.apps.sortedByDescending { it.controlGranted || it.shareGranted }.map { it.packageName }
    }
    val wanted = query.trim()
    val shown = order.mapNotNull { name -> state.apps.firstOrNull { it.packageName == name } }
        .filter { it.label.contains(wanted, ignoreCase = true) || it.packageName.contains(wanted, ignoreCase = true) }
    if (shown.isEmpty()) Note(stringResource(R.string.assistant_ui_apps_no_match))
    shown.forEach { app -> key(app.packageName) { AppBlock(app, onIntent) } }
}

/** How an app can appear in a window, in words. Pure, so it is tested on the JVM. */
fun hostingText(app: AppCapabilities): Int = when {
    HostingMode.EMBEDDED in app.hostingModes -> R.string.assistant_apps_hosting_embedded
    HostingMode.SYSTEM_SPLIT in app.hostingModes -> R.string.assistant_apps_hosting_local
    HostingMode.SHORTCUT in app.hostingModes -> R.string.assistant_apps_hosting_projected
    else -> R.string.assistant_apps_hosting_none
}

fun appWindowsText(hint: AppWindowsHint): Int = when (hint) {
    AppWindowsHint.OFF -> R.string.assistant_apps_app_windows_off
    AppWindowsHint.UNSUPPORTED -> R.string.assistant_apps_app_windows_unsupported
}

@Composable
private fun AppBlock(app: AppCapabilities, onIntent: (SettingsIntent) -> Unit) = Disclosure(
    app.label,
    stringResource(
        when {
            app.controlGranted && app.shareGranted -> R.string.assistant_ui_apps_both
            app.controlGranted -> R.string.assistant_ui_apps_control
            app.shareGranted -> R.string.assistant_ui_apps_share
            else -> R.string.assistant_state_off
        }
    ),
) {
    // What this app offers, in one line.
    val facts = listOf(
        stringResource(hostingText(app)),
        stringResource(
            when (app.mediaBrowsing) {
                MediaBrowsing.ACCEPTED -> R.string.assistant_apps_media_accepted
                MediaBrowsing.REFUSED -> R.string.assistant_apps_media_refused
                MediaBrowsing.NOT_TRIED -> R.string.assistant_apps_media_not_tried
                MediaBrowsing.NO_SERVICE -> R.string.assistant_apps_media_none
            },
        ),
    )
    Note(facts.joinToString(". ", postfix = "."))
    SwitchRow(stringResource(R.string.assistant_apps_control), null, app.controlGranted) {
        onIntent(SettingsIntent.SetGrant(app.packageName, Grant.CONTROL, it))
    }
    SwitchRow(stringResource(R.string.assistant_apps_share), null, app.shareGranted) {
        onIntent(SettingsIntent.SetGrant(app.packageName, Grant.SHARE_SCREEN, it))
    }
}

@Composable
private fun SearchPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    WebSearchSetup(state, onIntent) { SearchBlock(SearchKind.WEB, state, onIntent) }
    SearchBlock(SearchKind.PLACES, state, onIntent)
    Section(stringResource(R.string.assistant_ui_search_about))
    Note(stringResource(R.string.assistant_search_sent))
    Note(stringResource(R.string.assistant_search_pages))
    Note(stringResource(R.string.assistant_ui_search_no_fallback))
    Note(stringResource(R.string.assistant_search_unverified))
}

/** Every way to search for [kind]. For the web it is what [WebSearchSetup] has under other ways, and that has the test. */
@Composable
private fun SearchBlock(kind: SearchKind, state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val web = kind == SearchKind.WEB
    val mode = state.settings.searchMode(kind)
    val field = if (web) EndpointField.SEARCH else EndpointField.PLACES
    val address = if (web) state.settings.searchEndpoint else state.settings.placesEndpoint
    val custom = if (web) CredentialField.SEARCH_TOKEN else CredentialField.PLACES_TOKEN
    val direct = if (web) CredentialField.TAVILY_KEY else CredentialField.GOOGLE_PLACES_KEY
    if (!web) Section(stringResource(R.string.assistant_results_places))
    Choices {
        SearchMode.entries.filter { it != SearchMode.SERVICE || web && (it == mode || state.canSearchWithProvider) }.forEach { choice ->
            val detail = when {
                choice == SearchMode.SERVICE -> stringResource(R.string.assistant_ui_search_service_detail)
                choice == SearchMode.CUSTOM -> stringResource(R.string.assistant_ui_search_own_detail)
                choice == SearchMode.DIRECT && !web -> stringResource(R.string.assistant_ui_search_google_detail)
                else -> null
            }
            RadioRow(stringResource(searchLabel(kind, choice)), mode == choice, detail) {
                onIntent(SettingsIntent.SetSearchMode(kind, choice))
            }
        }
    }
    val configured = state.searchConfigured(kind)
    if (mode != SearchMode.OFF && !configured) Note(
        stringResource(
            when (mode) {
                SearchMode.CUSTOM -> R.string.assistant_ui_search_missing_address
                SearchMode.SERVICE -> R.string.assistant_ui_search_missing_service
                else -> R.string.assistant_ui_search_missing_key
            }
        ),
        warning = true,
    )
    // Never carry an unsaved secret draft across provider changes.
    key(kind, mode) {
        when (mode) {
            SearchMode.OFF, SearchMode.SERVICE -> Unit
            SearchMode.CUSTOM -> {
                val token = state.credentials[custom] ?: VaultState.Empty
                FieldWithSave(
                    stringResource(if (web) R.string.assistant_search_web else R.string.assistant_search_places),
                    address,
                    { onIntent(SettingsIntent.SetEndpoint(field, it)) },
                    endpointError(state.endpointProblems[field]),
                ) { draft ->
                    if (draft.trim() != address.trim() && token != VaultState.Empty) Note(
                        stringResource(
                            if (token is VaultState.RemovalUnverified) R.string.assistant_ui_search_token_stuck
                            else R.string.assistant_ui_search_token_moves
                        ),
                        warning = true,
                    )
                }
                QueryCredentialWarning(address)
                // A token belongs to an address, so the address comes first. One that is already here can be removed.
                val takesToken = EndpointPolicy.isAllowed(address)
                val tokenLabel = stringResource(R.string.assistant_search_token)
                if (takesToken || token != VaultState.Empty) {
                    CredentialBlock(custom, tokenLabel, state, onIntent, takesToken, tokenLabel)
                }
            }

            SearchMode.DIRECT -> CredentialBlock(direct, stringResource(searchLabel(kind, mode)), state, onIntent)
        }
    }
    // A key of a service that is not chosen can be removed without choosing, and so turning on, that service.
    listOf(SearchMode.CUSTOM to custom, SearchMode.DIRECT to direct).forEach { (service, credential) ->
        if (service != mode && (state.credentials[credential] ?: VaultState.Empty) != VaultState.Empty) CredentialBlock(
            credential, stringResource(R.string.assistant_ui_search_kept_key, stringResource(searchLabel(kind, service))),
            state, onIntent, allowEntry = false,
        )
    }
    if (!web && mode != SearchMode.OFF) SearchTest(kind, state, onIntent)
}

/** Tries the chosen service for [kind] with one real search, and says how that went. */
@Composable
internal fun SearchTest(kind: SearchKind, state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    Note(stringResource(R.string.assistant_search_probe, kind.sample))
    BigButton(
        stringResource(if (state.checking == kind) R.string.assistant_testing else R.string.assistant_test_connection),
        null, { onIntent(SettingsIntent.TestSearch(kind)) }, Modifier.fillMaxWidth(),
        enabled = state.settings.enabled && state.searchConfigured(kind) && state.checking == null,
    )
    SearchTestResult(kind, state)
}

@Composable
internal fun SearchTestResult(kind: SearchKind, state: AssistantSettingsUiState) {
    Announced {
        state.searchCheck?.takeIf { it.kind == kind }?.let { r ->
            if (r.failure != null) Note(sentence(r.failure), warning = true)
            else Note(
                stringResource(
                    if (r.count == 0) R.string.assistant_search_empty else R.string.assistant_search_ok,
                    r.elapsedMs
                )
            )
        }
    }
}

/** A search service's reason is a clause, such as "the connection was refused". Here it stands alone. */
private fun sentence(reason: String): String {
    val text = reason.trim().replaceFirstChar { it.uppercase() }
    return if (text.isEmpty() || text.last() in ".!?") text else "$text."
}

@Composable
private fun AndroidState(s: SpecialAccessState) =
    Note(
        stringResource(if (s.grantedInAndroid) R.string.assistant_android_granted else R.string.assistant_android_not_granted),
        warning = s.optedIn && !s.grantedInAndroid
    )

@Composable
private fun MediaPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    Note(stringResource(R.string.assistant_media_body))
    Note(stringResource(R.string.assistant_ui_media_window))
    SwitchRow(stringResource(R.string.assistant_media_switch), null, state.settings.mediaAccessOptIn) {
        onIntent(SettingsIntent.SetMediaAccess(it))
    }
    if (state.settings.mediaAccessOptIn) {
        AndroidState(state.mediaAccess)
        BigButton(
            stringResource(R.string.assistant_media_open),
            null,
            { onIntent(SettingsIntent.OpenNotificationAccess) },
            Modifier.fillMaxWidth()
        )
    }
    Note(stringResource(R.string.assistant_media_without))
}

@Composable
private fun AssistedPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    Note(stringResource(R.string.assistant_assisted_body))
    // What accessibility-based control can do, where it is turned on.
    Column(Modifier.padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(
            R.string.assistant_assisted_sensitive,
            R.string.assistant_assisted_sharing,
        ).forEach { BodyText(stringResource(it)) }
    }
    Disclosure(stringResource(R.string.assistant_ui_assisted_more)) {
        Note(stringResource(R.string.assistant_assisted_where))
        Note(stringResource(R.string.assistant_assisted_policy))
    }
    if (state.restrictedSettingsLikely) Note(stringResource(R.string.assistant_assisted_restricted), warning = true)
    SwitchRow(stringResource(R.string.assistant_assisted_switch), null, state.settings.assistedControlOptIn) {
        onIntent(SettingsIntent.SetAssistedControl(it))
    }
    if (state.settings.assistedControlOptIn) {
        AndroidState(state.assistedControl)
        BigButton(
            stringResource(R.string.assistant_assisted_open),
            null,
            { onIntent(SettingsIntent.OpenAccessibilitySettings) },
            Modifier.fillMaxWidth()
        )
        if (state.restrictedSettingsLikely) {
            BigButton(
                stringResource(R.string.assistant_assisted_app_info),
                null,
                { onIntent(SettingsIntent.OpenAppInfo) },
                Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun MemoryPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    // Asked again when there is something else to forget than what the question was about.
    var forgetting by remember(state.memory, state.workflows, state.workflowsUnreadable) { mutableStateOf(false) }
    Note(stringResource(R.string.assistant_memory_intro))
    Note(stringResource(R.string.assistant_ui_memory_sent))
    Announced {
        when (state.memoryProblem) {
            MemoryProblem.VALUE -> Note(stringResource(R.string.assistant_ui_memory_value_problem), warning = true)
            MemoryProblem.STORAGE -> Note(stringResource(R.string.assistant_ui_memory_storage_problem), warning = true)
            null -> Unit
        }
    }
    if (state.memory.isEmpty()) Note(stringResource(R.string.assistant_memory_empty))
    else Note(stringResource(R.string.assistant_ui_memory_restart))
    state.memory.forEach { pref ->
        // A draft stays with its own entry when another one goes away.
        key(pref.key) {
            Disclosure(memoryName(pref.key), pref.value) {
                FieldWithSave(
                    stringResource(R.string.assistant_memory_value),
                    pref.value,
                    { onIntent(SettingsIntent.EditMemory(pref.key, it)) },
                    keyboard = KeyboardType.Text,
                )
                BigButton(
                    stringResource(R.string.assistant_memory_forget),
                    null,
                    { onIntent(SettingsIntent.ForgetMemory(pref.key)) },
                    Modifier.align(Alignment.End),
                )
            }
        }
    }
    if (state.peopleNames.isNotEmpty()) {
        Section(stringResource(R.string.assistant_people_names))
        Note(stringResource(R.string.assistant_people_names_about))
        state.peopleNames.forEach { (called, name) ->
            key(called) {
                Disclosure(called, name) {
                    BigButton(
                        stringResource(R.string.assistant_people_forget_name, called), null, { onIntent(SettingsIntent.ForgetName(called)) },
                        Modifier.align(Alignment.End),
                    )
                }
            }
        }
    }
    WorkflowsSection(state, onIntent)
    // A damaged memory file may have been kept aside even when the visible lists are empty.
    Spacer(Modifier.height(8.dp))
    BigButton(
        stringResource(R.string.assistant_memory_forget_all),
        null,
        { forgetting = true },
        Modifier.fillMaxWidth()
    )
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

/** `favorite_music` as a person writes it. The stored key stays as it is. */
internal fun memoryName(key: String): String = key.replace('_', ' ').replaceFirstChar { it.uppercase() }

@Composable
private fun PrivacyPage() {
    PrivacyGroup(
        R.string.assistant_ui_privacy_provider, R.string.assistant_privacy_off, R.string.assistant_task_context,
        R.string.assistant_privacy_places, R.string.assistant_privacy_control, R.string.assistant_model_cost,
    )
    PrivacyGroup(
        R.string.assistant_ui_privacy_hears, R.string.assistant_android_explained, R.string.assistant_live_disclosure,
        R.string.assistant_ui_live_resume, R.string.assistant_workflows_voice,
    )
    PrivacyGroup(
        R.string.assistant_ui_privacy_services, R.string.assistant_privacy_search, R.string.assistant_privacy_media,
    )
    PrivacyGroup(
        R.string.assistant_ui_privacy_phone, R.string.assistant_workflows_local, R.string.assistant_privacy_never,
    )
}

@Composable
private fun PrivacyGroup(title: Int, vararg facts: Int) {
    Section(stringResource(title))
    facts.forEach {
        Text(
            stringResource(it),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}
