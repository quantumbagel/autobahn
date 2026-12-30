// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.gate.Asking
import dev.quantumbagel.autobahn.assistant.gate.AskingChoices
import dev.quantumbagel.autobahn.assistant.gate.AskingPreset
import dev.quantumbagel.autobahn.assistant.gate.AskingTopic

/** What the choices amount to, in a few words. */
internal fun AskingChoices.label(): Int = when (preset) {
    AskingPreset.WHAT_MATTERS -> R.string.assistant_asking_matters
    AskingPreset.EVERYTHING -> R.string.assistant_asking_everything
    AskingPreset.NEVER -> R.string.assistant_asking_never
    null -> R.string.assistant_asking_custom
}

private fun AskingPreset.detail(): Int = when (this) {
    AskingPreset.WHAT_MATTERS -> R.string.assistant_asking_matters_detail
    AskingPreset.EVERYTHING -> R.string.assistant_asking_everything_detail
    AskingPreset.NEVER -> R.string.assistant_asking_never_detail
}

/** The step a topic is about, and what a person should know before they turn its question off. */
private fun AskingTopic.words(): Pair<Int, Int?> = when (this) {
    AskingTopic.MESSAGES -> R.string.assistant_asking_messages to R.string.assistant_asking_messages_detail
    AskingTopic.CALLS -> R.string.assistant_asking_calls to R.string.assistant_asking_calls_detail
    AskingTopic.ROUTES -> R.string.assistant_asking_routes to R.string.assistant_asking_routes_detail
    AskingTopic.PLAYBACK -> R.string.assistant_asking_playback to null
    AskingTopic.SEARCHES -> R.string.assistant_asking_searches to R.string.assistant_asking_searches_detail
    AskingTopic.NEW_APPS -> R.string.assistant_asking_new_apps to R.string.assistant_asking_new_apps_detail
    AskingTopic.APP_STEPS -> R.string.assistant_asking_steps to R.string.assistant_asking_steps_detail
    AskingTopic.APP_DELETIONS -> R.string.assistant_asking_app_deletions to R.string.assistant_asking_app_deletions_detail
    AskingTopic.APP_ACCOUNTS -> R.string.assistant_asking_app_accounts to R.string.assistant_asking_app_accounts_detail
    AskingTopic.SAVED_LAYOUTS -> R.string.assistant_asking_saved_layouts to R.string.assistant_asking_lost
    AskingTopic.LAYOUT_RESET -> R.string.assistant_asking_layout_reset to R.string.assistant_asking_layout_reset_detail
    AskingTopic.NEW_AUTOMATIONS -> R.string.assistant_asking_new_automations to R.string.assistant_asking_new_automations_detail
    AskingTopic.AUTOMATION_DELETIONS -> R.string.assistant_asking_automation_deletions to R.string.assistant_asking_lost
    AskingTopic.CALENDAR -> R.string.assistant_asking_calendar to R.string.assistant_asking_calendar_detail
    AskingTopic.CAR_DISPLAY -> R.string.assistant_asking_car_display to R.string.assistant_asking_car_display_detail
    AskingTopic.REMEMBERING -> R.string.assistant_asking_remembering to R.string.assistant_asking_remembering_detail
    AskingTopic.FORGETTING -> R.string.assistant_asking_forgetting to R.string.assistant_asking_forgetting_detail
    AskingTopic.NEW_PLACES -> R.string.assistant_asking_new_places to R.string.assistant_asking_new_places_detail
    AskingTopic.SAVED_PLACES -> R.string.assistant_asking_places to R.string.assistant_asking_places_detail
}

private fun Asking.label(): Int = when (this) {
    Asking.EVERY_TIME -> R.string.assistant_asking_steps_every
    Asking.ONCE_PER_TASK -> R.string.assistant_asking_steps_once
    Asking.NEVER -> R.string.assistant_asking_never
}

/**
 * The presets, then every topic by itself: a switch that is on while it asks, or its choices where there are more than two.
 * What the choices amount to has a line of its own, so nothing moves under the finger when they become the person's own mix.
 */
@Composable
internal fun AskingPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val asking = state.settings.asking
    Announced { Section(stringResource(R.string.assistant_asking_now, stringResource(asking.label()))) }
    Choices {
        AskingPreset.entries.forEach { preset ->
            RadioRow(
                stringResource(AskingChoices().with(preset).label()), asking.preset == preset, stringResource(preset.detail()),
            ) { onIntent(SettingsIntent.SetAskingPreset(preset)) }
        }
    }
    Note(stringResource(R.string.assistant_asking_always))
    Note(stringResource(R.string.assistant_asking_strangers))
    Section(stringResource(R.string.assistant_asking_before))
    AskingTopic.entries.forEach { topic ->
        val (title, detail) = topic.words()
        val now = asking.of(topic)
        if (topic.choices.size > 2) Disclosure(stringResource(title), stringResource(now.label())) {
            detail?.let { Note(stringResource(it)) }
            Choices {
                topic.choices.forEach { choice ->
                    val more = if (choice == Asking.ONCE_PER_TASK) stringResource(R.string.assistant_asking_steps_once_detail) else null
                    RadioRow(stringResource(choice.label()), now == choice, more) { onIntent(SettingsIntent.SetAsking(topic, choice)) }
                }
            }
        } else SwitchRow(stringResource(title), detail?.let { stringResource(it) }, now != Asking.NEVER) { ask ->
            onIntent(SettingsIntent.SetAsking(topic, if (ask) Asking.EVERY_TIME else Asking.NEVER))
        }
    }
}
