// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.appVersion

/**
 * What leaves the phone, to whom and when. Every sentence is checked against the code; whoever changes what goes out changes it here and in
 * `docs/PRIVACY_AND_SECURITY.md`, which has the rest: what is stored, what each permission is for and how all of it is kept.
 */
@Composable
internal fun PrivacyPage() {
    Body(stringResource(R.string.privacy_intro))
    Fact(stringResource(R.string.privacy_car_title), stringResource(R.string.privacy_car))
    Fact(stringResource(R.string.privacy_speech_title), stringResource(R.string.privacy_speech))
    Fact(stringResource(R.string.privacy_ai_title), stringResource(R.string.privacy_ai))
    Fact(stringResource(R.string.privacy_search_title), stringResource(R.string.privacy_search))
    Fact(stringResource(R.string.privacy_weather_title), stringResource(R.string.privacy_weather))
    Fact(stringResource(R.string.privacy_apps_title), stringResource(R.string.privacy_apps))
    Fact(stringResource(R.string.privacy_new_phone_title), stringResource(R.string.privacy_new_phone))
    Fact(stringResource(R.string.privacy_shared_title), stringResource(R.string.privacy_shared))
    Body(stringResource(R.string.privacy_stays), muted = true)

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
    SettingsGroup {
        SettingRow(stringResource(R.string.privacy_title)) { onOpen(SettingsPage.PRIVACY) }
        SettingRow(stringResource(R.string.report_title)) { onOpen(SettingsPage.REPORT) }
        SettingRow(stringResource(R.string.settings_licenses)) { onOpen(SettingsPage.LICENSES) }
        if (developer) SettingRow(stringResource(R.string.settings_developer)) { onOpen(SettingsPage.DEVELOPER) }
    }
    Body(stringResource(R.string.about_version, version))
    Fact(stringResource(R.string.about_license_title), stringResource(R.string.about_license_body))
    Fact(stringResource(R.string.about_source_title), stringResource(R.string.about_source))
    FoldGroup(stringResource(R.string.about_data_title)) {
        GroupRow(stringResource(R.string.about_weather))
        GroupRow(stringResource(R.string.about_places))
    }
}
