// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.appVersion
import dev.quantumbagel.autobahn.ui.edged

/**
 * What leaves the phone, to whom and when. Every sentence is checked against the code; whoever changes what goes out changes it here and in
 * `docs/PRIVACY_AND_SECURITY.md`, which has the rest: what is stored, what each permission is for and how all of it is kept.
 */
@Composable
internal fun PrivacyPage(onApps: () -> Unit) {
    Body(stringResource(R.string.privacy_intro), Modifier.padding(horizontal = Dash.space1))
    Fact(stringResource(R.string.privacy_car_title), stringResource(R.string.privacy_car))
    Fact(stringResource(R.string.privacy_speech_title), stringResource(R.string.privacy_speech))
    Fact(stringResource(R.string.privacy_ai_title), stringResource(R.string.privacy_ai))
    SettingsGroup {
        SettingRow(stringResource(R.string.privacy_app_access), detail = stringResource(R.string.privacy_app_access_detail), onClick = onApps)
    }
    Fact(stringResource(R.string.privacy_search_title), stringResource(R.string.privacy_search))
    Fact(stringResource(R.string.privacy_weather_title), stringResource(R.string.privacy_weather))
    Fact(stringResource(R.string.privacy_apps_title), stringResource(R.string.privacy_apps))
    Fact(stringResource(R.string.privacy_new_phone_title), stringResource(R.string.privacy_new_phone))
    Fact(stringResource(R.string.privacy_shared_title), stringResource(R.string.privacy_shared))
    Note(stringResource(R.string.privacy_stays))

    val browser = LocalUriHandler.current
    val document = stringResource(R.string.about_source) + "/blob/main/docs/PRIVACY_AND_SECURITY.md"
    var failed by remember { mutableStateOf(false) }
    SettingsGroup {
        SettingRow(
            stringResource(R.string.privacy_document),
            detail = if (failed) stringResource(R.string.privacy_no_browser, document) else stringResource(R.string.privacy_document_detail),
            warning = failed,
            // The handler throws where no app opens web pages.
        ) { failed = runCatching { browser.openUri(document) }.isFailure }
    }
}

/** What leaves the phone, the report, and what the law and the licenses ask for: the version, where the source is, and who the data is from. */
@Composable
internal fun AboutPage(developer: Boolean, onOpen: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val version = remember { appVersion(context) }
    val palette = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(Dash.group).background(palette.surface.toColor()).edged(Dash.group).padding(Dash.space4),
        Arrangement.spacedBy(Dash.space4), Alignment.CenterVertically,
    ) {
        // The launcher's own drawing, cut as it is on Home.
        Box(Modifier.size(60.dp).clip(Dash.control).background(Color(0xFF15181A)), Alignment.Center) {
            Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, Modifier.requiredSize(94.dp))
        }
        Column {
            Text(stringResource(R.string.app_name), color = palette.onSurface.toColor(), style = MaterialTheme.typography.titleLarge)
            Text("${stringResource(R.string.about_version)} $version", color = palette.onSurfaceMuted.toColor(), style = MaterialTheme.typography.bodyMedium)
        }
    }
    SettingsGroup {
        SettingRow(stringResource(R.string.privacy_title)) { onOpen(SettingsPage.PRIVACY) }
        SettingRow(stringResource(R.string.report_title)) { onOpen(SettingsPage.REPORT) }
        SettingRow(stringResource(R.string.settings_licenses)) { onOpen(SettingsPage.LICENSES) }
        if (developer) SettingRow(stringResource(R.string.settings_developer)) { onOpen(SettingsPage.DEVELOPER) }
    }
    SettingsGroup {
        GroupRow(stringResource(R.string.about_license_title), detail = stringResource(R.string.about_license_body))
        GroupRow(stringResource(R.string.about_source_title), detail = stringResource(R.string.about_source))
        FoldRow(stringResource(R.string.about_data_title)) {
            RowNote(stringResource(R.string.about_weather))
        }
    }
}
