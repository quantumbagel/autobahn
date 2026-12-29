// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.home.AppList
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.render.DashboardImages
import dev.quantumbagel.autobahn.render.NamedAppFace
import dev.quantumbagel.autobahn.settings.ChoiceRow
import dev.quantumbagel.autobahn.settings.ExpandMark
import dev.quantumbagel.autobahn.settings.OpensPage
import dev.quantumbagel.autobahn.settings.SettingRow
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.StepGrid
import dev.quantumbagel.autobahn.settings.SwitchRow
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.IconAction
import dev.quantumbagel.autobahn.ui.ListRow
import dev.quantumbagel.autobahn.ui.Page
import dev.quantumbagel.autobahn.ui.PlainPage
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Resolve duplicate names before filtering: a package search must not hide the distinction. */
internal data class ProfileApp(val packageName: String, val label: String, val duplicate: Boolean) {
    fun matches(query: String): Boolean =
        label.contains(query, ignoreCase = true) || packageName.contains(query, ignoreCase = true)
}

internal fun profileApps(apps: List<LaunchableApp>): List<ProfileApp> {
    fun LaunchableApp.name() = label.trim().takeUnless { it.isEmpty() || it == packageName }
        ?: packageName.substringAfterLast('.')
    val counts = apps.groupingBy { it.name().lowercase() }.eachCount()
    return apps.map { app ->
        val name = app.name()
        ProfileApp(app.packageName, name, counts.getValue(name.lowercase()) > 1)
    }
}

@Composable
internal fun AppProfileSettings(
    list: AppList,
    images: DashboardImages,
    title: String,
    editing: String?,
    onEdit: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { DisplayPreferences.get(context) }
    val profiles by prefs.profiles.collectAsState()
    val apps by list.apps.collectAsState()
    LaunchedEffect(list) { withContext(Dispatchers.IO) { list.list() } }
    val entries = remember(apps) { apps?.let(::profileApps) }
    when {
        entries == null -> Page(title, onBack) { Body(stringResource(R.string.display_loading_apps)) }
        editing == null && entries.isEmpty() -> Page(title, onBack) { Body(stringResource(R.string.display_no_apps)) }
        editing == null -> PlainPage(title, onBack) {
            ProfileList(entries, profiles, images, onEdit)
        }
        else -> {
            val app = entries.firstOrNull { it.packageName == editing }
            if (app == null) {
                // Uninstalled while editing, or no longer available after a restore.
                LaunchedEffect(editing) { onBack() }
                return
            }
            Page(app.label, onBack) {
                // The title is the app's name; only two apps of one name need more to tell them apart.
                if (app.duplicate) Row(
                    horizontalArrangement = Arrangement.spacedBy(Dash.space3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NamedAppFace(app.packageName, app.label, images, 36.dp)
                    Body(app.packageName)
                }
                ProfileEditor(profiles[editing] ?: AppProfile(), prefs, editing)
            }
        }
    }
}

@Composable
private fun ProfileList(
    apps: List<ProfileApp>,
    profiles: Map<String, AppProfile>,
    images: DashboardImages,
    onEdit: (String) -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val found = remember(apps, search) {
        val query = search.trim()
        if (query.isEmpty()) apps else apps.filter { it.matches(query) }
    }
    fun filter(text: String) {
        search = text
        listState.requestScrollToItem(0)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = Dash.space4)) {
        OutlinedTextField(
            value = search, onValueChange = { filter(it.take(128)) },
            label = { Text(stringResource(R.string.app_profile_search)) }, singleLine = true,
            trailingIcon = {
                if (search.isNotEmpty()) {
                    IconAction(R.drawable.ic_close, stringResource(R.string.app_profile_clear_search)) { filter("") }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(vertical = Dash.space3),
            verticalArrangement = Arrangement.spacedBy(Dash.space2),
        ) {
            if (found.isEmpty()) item { Body(stringResource(R.string.app_profile_no_matches), muted = true) }
            // What somebody chose is found without reading every app. Only changed apps have a saved record.
            val (changed, others) = found.partition { it.packageName in profiles }
            if (changed.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.app_profile_group_changed)) }
                appRows(changed, profiles, images, onEdit)
                if (others.isNotEmpty()) item { SectionTitle(stringResource(R.string.app_profile_group_others)) }
            }
            appRows(others, profiles, images, onEdit)
        }
    }
}

private fun LazyListScope.appRows(
    apps: List<ProfileApp>, profiles: Map<String, AppProfile>, images: DashboardImages, onEdit: (String) -> Unit,
) = items(apps, key = { it.packageName }) { app ->
    val summary = profiles[app.packageName]?.let { profileSummary(it) }
    ListRow(
        title = app.label,
        detail = listOfNotNull(summary, app.packageName.takeIf { app.duplicate }).joinToString("\n").ifEmpty { null },
        leading = { NamedAppFace(app.packageName, app.label, images, 36.dp) },
        onClick = { onEdit(app.packageName) },
        trailing = { OpensPage() },
    )
}

/** One setting that differs from the default; [number] fills the label's placeholder. */
internal data class ProfileChange(@get:StringRes val label: Int, val number: Int? = null)

/** Only what differs from the default, in the editor's order. */
internal fun profileChanges(profile: AppProfile): List<ProfileChange> = buildList {
    if (profile.mode != AppOpenMode.DASHBOARD) add(ProfileChange(modeLabel(profile.mode)))
    if (profile.keepAlive) add(ProfileChange(R.string.display_changed_keep_alive))
    when (profile.alerts) {
        AppAlerts.BANNER -> Unit
        AppAlerts.SILENT -> add(ProfileChange(R.string.app_profile_centre_only))
        AppAlerts.MUTED -> add(ProfileChange(R.string.app_profile_muted))
    }
    if (profile.orientation != AppOrientation.AUTO) add(ProfileChange(orientationLabel(profile.orientation)))
    profile.preferredFps?.let { add(ProfileChange(R.string.display_changed_rate, it)) }
    profile.densityDpi?.let { add(ProfileChange(R.string.display_changed_density, it)) }
}

/** The part of [profile] behind Window options, so its closed row can say what was changed there. */
internal fun windowOptionsOf(profile: AppProfile): AppProfile = AppProfile(
    densityDpi = profile.densityDpi, orientation = profile.orientation, preferredFps = profile.preferredFps,
)

@Composable
private fun profileSummary(profile: AppProfile): String? = profileChanges(profile).map { change ->
    if (change.number == null) stringResource(change.label) else stringResource(change.label, change.number)
}.joinToString(" · ").ifEmpty { null }

@Composable
private fun ProfileEditor(profile: AppProfile, prefs: DisplayPreferences, packageName: String) {
    SectionTitle(stringResource(R.string.display_open_mode))
    SettingsGroup(Modifier.selectableGroup()) {
        for (mode in AppOpenMode.entries) {
            val detail = when (mode) {
                AppOpenMode.DASHBOARD -> R.string.app_profile_dashboard
                AppOpenMode.EXPANDED -> R.string.app_profile_expanded
                AppOpenMode.IMMERSIVE -> R.string.app_profile_immersive
                AppOpenMode.TEMPORARY -> R.string.app_profile_temporary
            }
            ChoiceRow(stringResource(modeLabel(mode)), profile.mode == mode, detail = stringResource(detail)) {
                prefs.updateProfile(packageName) { it.copy(mode = mode) }
            }
        }
    }
    SettingsGroup {
        SwitchRow(
            stringResource(R.string.display_keep_alive), profile.keepAlive,
            detail = stringResource(R.string.display_keep_alive_detail),
        ) { keep ->
            prefs.updateProfile(packageName) { it.copy(keepAlive = keep) }
        }
    }
    SectionTitle(stringResource(R.string.display_alerts))
    SettingsGroup(Modifier.selectableGroup()) {
        for (alerts in AppAlerts.entries) {
            val detail = when (alerts) {
                AppAlerts.BANNER -> R.string.app_profile_banner_detail
                AppAlerts.SILENT -> R.string.app_profile_silent_detail
                AppAlerts.MUTED -> R.string.app_profile_muted_detail
            }
            ChoiceRow(stringResource(alertLabel(alerts)), profile.alerts == alerts, detail = stringResource(detail)) {
                prefs.updateProfile(packageName) { it.copy(alerts = alerts) }
            }
        }
    }
    Body(stringResource(R.string.app_profile_alert_limits), muted = true)
    WindowOptions(profile, prefs, packageName)
    if (profile != AppProfile()) SecondaryButton(
        stringResource(R.string.display_reset_profile),
        onClick = { prefs.resetProfile(packageName) },
    )
}

/** Shape, rate and size: for an app that does not suit its window. Closed, they are one row that names the changes. */
@Composable
private fun WindowOptions(profile: AppProfile, prefs: DisplayPreferences, packageName: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingsGroup {
        SettingRow(
            stringResource(R.string.display_window_options),
            detail = profileSummary(windowOptionsOf(profile)), end = { ExpandMark(open) },
        ) { open = !open }
    }
    if (!open) return
    Body(stringResource(R.string.display_profile_limits), muted = true)
    SectionTitle(stringResource(R.string.display_orientation))
    Choices(AppOrientation.entries, profile.orientation, { stringResource(orientationLabel(it)) }, 96.dp) { orientation ->
        prefs.updateProfile(packageName) { it.copy(orientation = orientation) }
    }
    SectionTitle(stringResource(R.string.display_rate))
    Choices(
        listOf(null, 30, 60),
        profile.preferredFps,
        { it?.toString() ?: stringResource(R.string.display_auto) }) { fps ->
        prefs.updateProfile(packageName) { it.copy(preferredFps = fps) }
    }
    Body(stringResource(R.string.display_rate_detail), muted = true)
    SectionTitle(stringResource(R.string.display_density))
    // Another number can come from a backup; it stays among the choices.
    val densities = listOf(null, 120, 160, 200, 240, 280, 320, 360, 420, 480, 560, 640)
    Choices((densities + profile.densityDpi).distinct(), profile.densityDpi, {
        it?.toString() ?: stringResource(R.string.display_auto)
    }) { dpi ->
        prefs.updateProfile(packageName) { it.copy(densityDpi = dpi) }
    }
    Body(stringResource(R.string.display_density_detail), muted = true)
}

@Composable
private fun <T> Choices(
    values: List<T>, selected: T, label: @Composable (T) -> String, minimum: Dp = 72.dp, choose: (T) -> Unit,
) = StepGrid(values.map { label(it) }, values.indexOf(selected), minimum) { choose(values[it]) }

private fun modeLabel(mode: AppOpenMode): Int = when (mode) {
    AppOpenMode.DASHBOARD -> R.string.display_dashboard
    AppOpenMode.EXPANDED -> R.string.display_expanded
    AppOpenMode.IMMERSIVE -> R.string.display_immersive
    AppOpenMode.TEMPORARY -> R.string.display_temporary
}

private fun alertLabel(alerts: AppAlerts): Int = when (alerts) {
    AppAlerts.BANNER -> R.string.display_banner
    AppAlerts.SILENT -> R.string.display_silent
    AppAlerts.MUTED -> R.string.display_muted
}

private fun orientationLabel(orientation: AppOrientation): Int = when (orientation) {
    AppOrientation.AUTO -> R.string.display_auto
    AppOrientation.PORTRAIT -> R.string.display_portrait
    AppOrientation.LANDSCAPE -> R.string.display_landscape
}
