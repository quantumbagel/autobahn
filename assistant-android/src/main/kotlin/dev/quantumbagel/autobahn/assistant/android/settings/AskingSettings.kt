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

/** The step a topic is about. */
private fun AskingTopic.label(): Int = when (this) {
    AskingTopic.MESSAGES -> R.string.assistant_asking_messages
    AskingTopic.CALLS -> R.string.assistant_asking_calls
    AskingTopic.ROUTES -> R.string.assistant_asking_routes
    AskingTopic.PLAYBACK -> R.string.assistant_asking_playback
    AskingTopic.SEARCHES -> R.string.assistant_asking_searches
    AskingTopic.NEW_APPS -> R.string.assistant_asking_new_apps
    AskingTopic.APP_STEPS -> R.string.assistant_asking_steps
    AskingTopic.APP_DELETIONS -> R.string.assistant_asking_app_deletions
    AskingTopic.APP_ACCOUNTS -> R.string.assistant_asking_app_accounts
    AskingTopic.SAVED_LAYOUTS -> R.string.assistant_asking_saved_layouts
    AskingTopic.LAYOUT_RESET -> R.string.assistant_asking_layout_reset
    AskingTopic.NEW_AUTOMATIONS -> R.string.assistant_asking_new_automations
    AskingTopic.AUTOMATION_DELETIONS -> R.string.assistant_asking_automation_deletions
    AskingTopic.CALENDAR -> R.string.assistant_asking_calendar
    AskingTopic.CAR_DISPLAY -> R.string.assistant_asking_car_display
    AskingTopic.REMEMBERING -> R.string.assistant_asking_remembering
    AskingTopic.FORGETTING -> R.string.assistant_asking_forgetting
    AskingTopic.NEW_PLACES -> R.string.assistant_asking_new_places
    AskingTopic.SAVED_PLACES -> R.string.assistant_asking_places
}

/** Said under a switch that is off, where more follows from it than its label says. */
private fun AskingTopic.unasked(): Int? = when (this) {
    AskingTopic.SEARCHES -> R.string.assistant_asking_searches_off
    AskingTopic.NEW_APPS -> R.string.assistant_asking_new_apps_off
    AskingTopic.CAR_DISPLAY -> R.string.assistant_asking_car_display_off
    else -> null
}

private fun Asking.label(): Int = when (this) {
    Asking.EVERY_TIME -> R.string.assistant_asking_steps_every
    Asking.ONCE_PER_TASK -> R.string.assistant_asking_steps_once
    Asking.NEVER -> R.string.assistant_asking_never
}

/**
 * The presets, and every topic by itself only for who opens it: a switch in one line that is on while it asks, or its choices where there are
 * more than two. What the choices amount to has a line of its own, so nothing moves under the finger when they become the person's own mix.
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
    val topics = AskingTopic.entries
    Disclosure(
        stringResource(R.string.assistant_asking_single),
        stringResource(R.string.assistant_asking_count, topics.count { asking.of(it) != Asking.NEVER }, topics.size),
    ) {
        Note(stringResource(R.string.assistant_asking_off))
        Section(stringResource(R.string.assistant_asking_before))
        topics.forEach { topic ->
            val title = stringResource(topic.label())
            val now = asking.of(topic)
            if (topic.choices.size > 2) Disclosure(title, stringResource(now.label())) {
                Note(stringResource(R.string.assistant_asking_steps_detail))
                Choices {
                    topic.choices.forEach { choice ->
                        val more = if (choice == Asking.ONCE_PER_TASK) stringResource(R.string.assistant_asking_steps_once_detail) else null
                        RadioRow(stringResource(choice.label()), now == choice, more) { onIntent(SettingsIntent.SetAsking(topic, choice)) }
                    }
                }
            } else SwitchRow(title, topic.unasked()?.takeIf { now == Asking.NEVER }?.let { stringResource(it) }, now != Asking.NEVER) { ask ->
                onIntent(SettingsIntent.SetAsking(topic, if (ask) Asking.EVERY_TIME else Asking.NEVER))
            }
        }
    }
}
