// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.android.R as AssistantR
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAccess
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettings
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsUiState
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.gate.Asking
import dev.quantumbagel.autobahn.assistant.gate.AskingTopic
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.BannerDetail
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.display.AppProfile
import dev.quantumbagel.autobahn.display.AppSize
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.home.AppCategory
import dev.quantumbagel.autobahn.home.AppList
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.onboarding.openAppInfo
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.render.NamedAppFace
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.Field
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.Page
import dev.quantumbagel.autobahn.ui.PlainPage
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** Names that two apps have are found before the list is filtered: a search must not hide that they are two. */
internal data class ListedApp(val packageName: String, val label: String, val duplicate: Boolean, val category: AppCategory = AppCategory.OTHER) {
    fun matches(query: String): Boolean =
        label.contains(query, ignoreCase = true) || packageName.contains(query, ignoreCase = true)
}

internal fun listedApps(apps: List<LaunchableApp>): List<ListedApp> {
    fun LaunchableApp.name() = label.trim().takeUnless { it.isEmpty() || it == packageName }
        ?: packageName.substringAfterLast('.')
    val counts = apps.groupingBy { it.name().lowercase() }.eachCount()
    return apps.map { app ->
        val name = app.name()
        ListedApp(app.packageName, name, counts.getValue(name.lowercase()) > 1, app.category)
    }
}

/** All that was chosen for single apps, here and by asking the assistant, and which apps sent an alert that isn't shown. */
private class AppChoices(val profiles: Map<String, AppProfile>, val assistant: AssistantSettings, private val leftOut: Set<String>) {
    fun profile(pkg: String) = profiles[pkg] ?: AppProfile()

    /** Its alerts don't say what kind they are, and nobody has said yet whether to show them. */
    fun undecided(pkg: String) = pkg in leftOut && profile(pkg).let { !it.muted && !it.everyAlert }

    val chosen: Set<String> = profiles.keys + assistant.grants.keys
    val packages: Set<String> = chosen + leftOut
}

/** Null in a safe start, which leaves the assistant alone. */
@Composable
private fun assistantState(container: AppContainer): AssistantSettingsUiState? {
    val flow = remember(container) { if (container.safeStart) MutableStateFlow(null) else container.assistant.runtime.settings }
    return flow.collectAsState().value
}

@Composable
private fun appChoices(assistant: AssistantSettingsUiState?): AppChoices {
    val context = LocalContext.current
    val profiles by remember(context) { DisplayPreferences.get(context) }.profiles.collectAsState()
    val leftOut by homeBanners.unsorted.collectAsState()
    val settings = assistant?.settings ?: AssistantSettings()
    return remember(profiles, settings, leftOut) { AppChoices(profiles, settings, leftOut) }
}

/** No list yet means loading unless Android failed to answer and we can offer a retry. */
private data class AppListing(val apps: List<ListedApp>?, val retry: (() -> Unit)? = null)

@Composable
private fun appsToList(container: AppContainer, also: Set<String>): AppListing {
    val context = LocalContext.current
    val launchable by container.apps.apps.collectAsState()
    var attempt by remember { mutableIntStateOf(0) }
    // A page that is opened again has its apps at once.
    val first = remember(container) { launchable?.takeIf { known -> known.map { it.packageName }.containsAll(also) }?.let(::listedApps) }
    return produceState(AppListing(first), launchable, also, attempt) {
        if (value.retry != null) value = AppListing(null)
        value = try {
            withContext(Dispatchers.IO) {
                val known = container.apps.list()
                val others = also - known.map { it.packageName }.toSet() - context.packageName
                AppListing(listedApps((known + others.mapNotNull { named(context, it) }).sortedBy { it.label.lowercase() }))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            AppListing(null) { attempt++ }
        }
    }.value
}

@Composable
private fun RetryApps(retry: () -> Unit) = SettingsGroup {
    SettingRow(stringResource(R.string.apps_load_failed), action = stringResource(R.string.action_retry), onClick = retry)
}

/** Null when it is not on this phone any more. */
private fun named(context: Context, pkg: String): LaunchableApp? = try {
    val info = context.packageManager.getApplicationInfo(pkg, 0)
    LaunchableApp(pkg, context.packageManager.getApplicationLabel(info).toString(), AppList.categoryOf(info.category))
} catch (_: PackageManager.NameNotFoundException) {
    null
}

/**
 * The one switch for notifications, then every app with what was chosen for it. The field that finds one comes to the top as soon as
 * something is typed.
 */
@Composable
internal fun AppsPage(
    container: AppContainer, title: String, onApp: (String) -> Unit, onBack: (() -> Unit)?,
) {
    val choices = appChoices(assistantState(container))
    val (apps, retry) = appsToList(container, choices.packages)
    var search by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    val query = search.trim()
    val found = remember(apps, query) { if (query.isEmpty()) apps else apps?.filter { it.matches(query) } }
    PlainPage(title, onBack) {
        LazyColumn(
            Modifier.fillMaxWidth(), list, contentPadding = PaddingValues(horizontal = Dash.space4, vertical = Dash.space2),
        ) {
            if (query.isEmpty()) {
                item("notifications") { Box(Modifier.padding(bottom = Dash.space3)) { NotificationSettings(container) } }
                item("background") { BackgroundDefaults(choices.profiles) }
            }
            item("find") {
                Field(
                    search, { search = it.take(128) }, stringResource(R.string.apps_find), Modifier.fillMaxWidth().padding(bottom = Dash.space3),
                    trailing = { if (search.isNotEmpty()) IconAction(R.drawable.ic_close, stringResource(R.string.apps_find_clear)) { search = "" } },
                )
            }
            when {
                retry != null -> item { RetryApps(retry) }
                found == null -> item { Note(stringResource(R.string.apps_loading)) }
                found.isEmpty() -> item { Note(stringResource(if (query.isEmpty()) R.string.apps_none else R.string.apps_none_found)) }
                else -> {
                    // What somebody chose, and what waits for a choice, is found without reading every app.
                    val groups = found.groupBy {
                        if (it.packageName in choices.chosen) R.string.apps_yours
                        else if (choices.undecided(it.packageName)) R.string.apps_left_out else R.string.apps_others
                    }
                    for (group in listOf(R.string.apps_yours, R.string.apps_left_out, R.string.apps_others)) {
                        val those = groups[group] ?: continue
                        if (groups.size > 1) item(group) { Box(Modifier.padding(bottom = Dash.space2)) { SectionTitle(stringResource(group)) } }
                        appRows(those, choices, container, onApp)
                    }
                }
            }
        }
    }
}

private val SQUARE = CornerSize(0.dp)

private fun LazyListScope.appRows(apps: List<ListedApp>, choices: AppChoices, container: AppContainer, onApp: (String) -> Unit) =
    itemsIndexed(apps, key = { _, it -> it.packageName }) { i, app ->
        val chosen = summary(app.packageName, choices).map { stringResource(it) }.joinToString(" · ")
        // One group, made of the rows that are in sight.
        val shape = if (apps.size == 1) Dash.group else when (i) {
            0 -> Dash.group.copy(bottomStart = SQUARE, bottomEnd = SQUARE)
            apps.lastIndex -> Dash.group.copy(topStart = SQUARE, topEnd = SQUARE)
            else -> RectangleShape
        }
        val line = LocalPalette.current.surfaceRaised.toColor()
        Column(Modifier.clip(shape).background(LocalPalette.current.surface.toColor())) {
            if (i > 0) Box(Modifier.padding(start = Dash.space4 + 36.dp + Dash.space3).fillMaxWidth().height(1.dp).background(line))
            SettingRow(
                app.label, detail = listOfNotNull(chosen.ifEmpty { null }, app.packageName.takeIf { app.duplicate }).joinToString("\n").ifEmpty { null },
                leading = { NamedAppFace(app.packageName, app.label, container.images, 36.dp) },
            ) { onApp(app.packageName) }
        }
    }

/** Only what differs from the default, in the order of the app's page. */
private fun summary(pkg: String, choices: AppChoices): List<Int> = buildList {
    val profile = choices.profile(pkg)
    if (profile.pin != null) add(R.string.app_pinned)
    if (!profile.showsOngoing) add(R.string.app_ongoing_off)
    if (profile.muted) add(R.string.app_muted) else if (profile.everyAlert) add(R.string.app_every)
    profile.pauseWhenHidden?.let { add(if (it) R.string.app_pause_hidden else R.string.app_background_allowed) }
    if (profile.size != AppSize.AUTOMATIC) add(if (profile.size == AppSize.SMALLER) R.string.app_smaller else R.string.app_larger)
    val shares = choices.assistant.granted(pkg, Grant.SHARE_SCREEN)
    if (choices.assistant.granted(pkg, Grant.CONTROL)) add(if (shares) R.string.app_assistant_may else R.string.app_assistant_unshared)
    else if (shares) add(R.string.app_assistant_screen)
}

@StringRes
private fun AppCategory.label(): Int = when (this) {
    AppCategory.GAMES -> R.string.background_games
    AppCategory.AUDIO -> R.string.background_audio
    AppCategory.VIDEO -> R.string.background_video
    AppCategory.OTHER -> R.string.background_other
}

@Composable
private fun BackgroundDefaults(profiles: Map<String, AppProfile>) {
    val context = LocalContext.current
    val prefs = remember(context) { DisplayPreferences.get(context) }
    val paused by prefs.pausedCategories.collectAsState()
    val summary = when (paused.size) {
        0 -> stringResource(R.string.background_none)
        AppCategory.entries.size -> stringResource(R.string.background_all)
        else -> AppCategory.entries.filter { it in paused }.map { stringResource(it.label()) }.joinToString()
    }
    val count = profiles.values.count { it.pauseWhenHidden != null }
    val overrides = if (count == 0) null else pluralStringResource(R.plurals.background_overrides, count, count)
    SettingsGroup(Modifier.padding(bottom = Dash.space3)) {
        FoldRow(stringResource(R.string.app_pause_hidden), detail = listOfNotNull(summary, overrides).joinToString(" · ")) {
            RowNote(stringResource(R.string.background_detail))
            for (category in AppCategory.entries) {
                SwitchRow(stringResource(category.label()), category in paused,
                    detail = if (category == AppCategory.OTHER) stringResource(R.string.background_other_detail) else null,
                ) { prefs.pauseCategory(category, it) }
            }
        }
    }
}

@Composable
private fun BackgroundChoice(app: ListedApp, profile: AppProfile, prefs: DisplayPreferences) {
    val paused by prefs.pausedCategories.collectAsState()
    val default = app.category in paused
    val group = stringResource(app.category.label())
    val pause = stringResource(R.string.background_pause)
    val allow = stringResource(R.string.background_allow)
    val selected = profile.pauseWhenHidden
    fun set(choice: Boolean?) = prefs.updateProfile(app.packageName) { it.copy(pauseWhenHidden = choice) }
    FoldRow(
        stringResource(R.string.background_when_hidden), Modifier.selectableGroup(),
        value = if (profile.pauses(default)) pause else allow,
        detail = stringResource(if (selected == null) R.string.background_inherited else R.string.background_custom, group),
    ) {
        ChoiceRow(stringResource(R.string.background_default), selected == null, detail = if (default) pause else allow) { set(null) }
        ChoiceRow(pause, selected == true) { set(true) }
        ChoiceRow(allow, selected == false) { set(false) }
        RowNote(stringResource(R.string.app_pause_hidden_detail))
    }
}

/**
 * The one consent ([BannerAccess]) and how much a message shows. While it is off, all that it covers stands beside its button. While it is
 * on, its switch says what ends with it.
 */
@Composable
private fun NotificationSettings(container: AppContainer) {
    val context = LocalContext.current
    val access = remember(context) { BannerAccess(context) }
    val media = remember(context) { MediaAccess(context) }
    var music by remember(media) { mutableStateOf(media.musicOnlyGranted()) }
    var musicUnavailable by remember { mutableStateOf(false) }
    // What is drawn is always what is stored.
    var asked by remember(access) { mutableStateOf(access.enabled) }
    var granted by remember(access) { mutableStateOf(access.granted) }
    var shows by remember(access) { mutableStateOf(access.shows) }
    var unavailable by remember { mutableStateOf(false) }
    var infoUnavailable by remember { mutableStateOf(false) }
    fun look() {
        asked = access.enabled
        granted = access.granted
        shows = access.shows
        music = media.musicOnlyGranted()
        if (!music) musicUnavailable = false
        if (!asked || granted) {
            unavailable = false
            infoUnavailable = false
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { look() }
    Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
        // The separate listener can outlive the dashboard grant. Android owns its switch.
        if (music) SettingsGroup {
            SettingRow(
                stringResource(R.string.notifications_music),
                detail = stringResource(if (asked && granted) R.string.notifications_music_both else R.string.notifications_music_only),
                action = stringResource(R.string.setup_do_open),
            ) { musicUnavailable = !media.reviewMusicAccess() }
            if (musicUnavailable) RowNote(stringResource(AssistantR.string.assistant_music_access_unavailable))
        }
        if (!asked || !granted) {
            // They said yes here and came back from Android without it.
            val restricted = asked && !unavailable && assistantState(container)?.restrictedSettingsLikely == true
            SettingsGroup {
                SettingRow(
                    stringResource(R.string.notifications_show), detail = stringResource(BannerAccess.ASKS),
                    action = stringResource(if (granted) R.string.notifications_turn_on else R.string.setup_do_allow),
                ) {
                    unavailable = !access.allow()
                    look()
                }
                if (restricted) SettingRow(
                    stringResource(R.string.setup_do_restricted), detail = stringResource(R.string.setup_restricted_detail), warning = true,
                ) { infoUnavailable = !context.openAppInfo() }
                if (infoUnavailable) RowNote(stringResource(R.string.setup_info_unavailable))
                if (asked) SettingRow(stringResource(R.string.notifications_cancel), end = {}) {
                    access.turnOff()
                    look()
                }
            }
            if (asked && !restricted && !unavailable) Note(stringResource(R.string.notifications_waiting))
            if (unavailable) Body(stringResource(R.string.notifications_unavailable))
            return@Column
        }
        SettingsGroup {
            SwitchRow(
                stringResource(R.string.notifications_show), true,
                detail = stringResource(if (music) R.string.notifications_show_with_music else R.string.notifications_show_detail),
            ) {
                access.turnOff()
                look()
            }
            FoldRow(stringResource(R.string.notifications_amount), Modifier.selectableGroup(), value = stringResource(amountLabel(shows))) {
                for (amount in BannerDetail.entries) ChoiceRow(
                    stringResource(amountLabel(amount)), selected = amount == shows, detail = stringResource(
                        when (amount) {
                            BannerDetail.APP -> R.string.notifications_amount_app_detail
                            BannerDetail.SENDER -> R.string.notifications_amount_sender_detail
                            BannerDetail.TEXT -> R.string.notifications_amount_all_detail
                        },
                    ),
                ) {
                    access.shows = amount
                    look()
                }
                RowNote(stringResource(R.string.notifications_amount_locked))
            }
        }
    }
}

@StringRes
private fun amountLabel(amount: BannerDetail): Int = when (amount) {
    BannerDetail.APP -> R.string.notifications_amount_app
    BannerDetail.SENDER -> R.string.notifications_amount_sender
    BannerDetail.TEXT -> R.string.notifications_amount_all
}

/** All that Autobahn and the assistant may do with one app. */
@Composable
internal fun AppPage(container: AppContainer, title: String, packageName: String, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    val assistant = assistantState(container)
    val choices = appChoices(assistant)
    // It stays on the page when its last choice is taken back here.
    val also = remember(packageName) { setOf(packageName) }
    val (apps, retry) = appsToList(container, also)
    if (retry != null) return Page(title, onBack) { RetryApps(retry) }
    val app = apps?.firstOrNull { it.packageName == packageName }
    if (app == null) {
        // Uninstalled while its page was open.
        if (apps != null) LaunchedEffect(packageName) { onBack() }
        return Page(title, onBack) { Body(stringResource(R.string.apps_loading)) }
    }
    val context = LocalContext.current
    val prefs = remember(context) { DisplayPreferences.get(context) }
    val profile = choices.profile(packageName)
    Page(app.label, onBack) {
        // The title is the app's name; only two apps of one name need more to tell them apart.
        if (app.duplicate) Row(
            horizontalArrangement = Arrangement.spacedBy(Dash.space3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NamedAppFace(app.packageName, app.label, container.images, 36.dp)
            Body(app.packageName)
        }
        SettingsGroup {
            SwitchRow(stringResource(R.string.app_alerts), !profile.muted, detail = stringResource(R.string.app_alerts_detail)) { show ->
                prefs.mute(packageName, !show)
            }
            SwitchRow(stringResource(R.string.app_ongoing), profile.showsOngoing) { show ->
                prefs.updateProfile(packageName) { it.copy(ongoing = show.takeUnless { on -> on == !it.muted }) }
            }
            // Only where the app has sent one: for the others there is nothing to decide.
            if (profile.everyAlert || choices.undecided(packageName)) SwitchRow(
                stringResource(R.string.app_alerts_every), profile.everyAlert, enabled = !profile.muted,
                detail = stringResource(R.string.app_alerts_every_detail),
            ) { on -> prefs.updateProfile(packageName) { it.copy(everyAlert = on) } }
        }
        val access = remember(context) { BannerAccess(context) }
        var alerts by remember(access) { mutableStateOf(access.on) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { alerts = access.on }
        if (!alerts) Note(stringResource(R.string.app_alerts_all_off))

        SettingsGroup {
            SwitchRow(stringResource(R.string.app_pin), profile.pin != null) { prefs.pin(packageName, it) }
            BackgroundChoice(app, profile, prefs)
        }

        SectionTitle(stringResource(R.string.app_size))
        StepGrid(
            listOf(R.string.app_size_smaller, R.string.app_size_automatic, R.string.app_size_larger).map { stringResource(it) },
            AppSize.entries.indexOf(profile.size), 96.dp,
        ) { chosen -> prefs.updateProfile(packageName) { it.copy(size = AppSize.entries[chosen]) } }
        Note(stringResource(R.string.app_size_detail))

        if (assistant != null) AssistantInApp(assistant, packageName, container.assistant.runtime::onSettingsIntent) { onOpen(SettingsPage.SETUP) }
    }
}

/** These choices can be reviewed before turning on the assistant and after turning it off. */
@Composable
private fun AssistantInApp(state: AssistantSettingsUiState, packageName: String, onIntent: (SettingsIntent) -> Unit, onSetup: () -> Unit) {
    val settings = state.settings
    val may = settings.granted(packageName, Grant.CONTROL)
    val shares = settings.granted(packageName, Grant.SHARE_SCREEN)
    SectionTitle(stringResource(R.string.settings_assistant))
    SettingsGroup {
        SwitchRow(stringResource(R.string.app_assistant_use), may, detail = stringResource(R.string.app_assistant_use_detail)) { on ->
            onIntent(SettingsIntent.SetGrant(packageName, Grant.CONTROL, on))
        }
        SwitchRow(stringResource(R.string.app_assistant_share), shares, detail = stringResource(R.string.app_assistant_share_detail)) {
            onIntent(SettingsIntent.SetGrant(packageName, Grant.SHARE_SCREEN, it))
        }
        if (settings.enabled && may && (state.assistedControl == ServiceState.OFF || state.assistedControl == ServiceState.STUCK)) SettingRow(
            stringResource(R.string.app_assistant_waiting), detail = stringResource(R.string.app_assistant_waiting_detail), warning = true,
        ) { onSetup() }
    }
    val note = when {
        !settings.enabled -> R.string.app_assistant_off
        may -> R.string.app_assistant_how
        settings.asking.of(AskingTopic.NEW_APPS) == Asking.NEVER -> R.string.app_assistant_every
        else -> R.string.app_assistant_asks
    }
    Note(stringResource(note))
}
