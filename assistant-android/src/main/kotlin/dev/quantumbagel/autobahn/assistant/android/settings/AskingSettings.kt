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
internal fun AskingChoices.label(): Int = preset?.label() ?: R.string.assistant_asking_custom

private fun AskingPreset.label(): Int = when (this) {
    AskingPreset.WHAT_MATTERS -> R.string.assistant_asking_matters
    AskingPreset.EVERYTHING -> R.string.assistant_asking_everything
    AskingPreset.NEVER -> R.string.assistant_asking_never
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
    AskingTopic.NEW_APPS -> R.string.assistant_asking_new_apps
    AskingTopic.APP_STEPS -> R.string.assistant_asking_steps
    AskingTopic.APP_DELETIONS -> R.string.assistant_asking_app_deletions
    AskingTopic.LAYOUTS -> R.string.assistant_asking_layouts
    AskingTopic.AUTOMATIONS -> R.string.assistant_asking_automations
    AskingTopic.REMEMBERING -> R.string.assistant_asking_remembering
    AskingTopic.CALENDAR -> R.string.assistant_asking_calendar
}

/** Said under the switch of a topic that covers more than its label says, and under one that is off where more follows from that. */
private fun AskingTopic.detail(asks: Boolean): Int? = when (this) {
    AskingTopic.MESSAGES -> R.string.assistant_asking_messages_detail
    AskingTopic.NEW_APPS -> R.string.assistant_asking_new_apps_off.takeUnless { asks }
    AskingTopic.APP_DELETIONS -> R.string.assistant_asking_app_deletions_detail
    else -> null
}

private fun Asking.label(): Int = when (this) {
    Asking.EVERY_TIME -> R.string.assistant_asking_steps_every
    Asking.ONCE_PER_TASK -> R.string.assistant_asking_steps_once
    Asking.NEVER -> R.string.assistant_asking_never
}

/** Where only a part of a topic does harm: what this choice asks before there. */
private fun AskingTopic.asksBefore(preset: AskingPreset): Int? = when (preset) {
    AskingPreset.NEVER -> null
    AskingPreset.WHAT_MATTERS -> when (this) {
        AskingTopic.LAYOUTS -> R.string.assistant_asking_layouts_matters
        AskingTopic.AUTOMATIONS -> R.string.assistant_asking_automations_matters
        AskingTopic.REMEMBERING -> R.string.assistant_asking_remembering_matters
        else -> null
    }

    AskingPreset.EVERYTHING -> when (this) {
        AskingTopic.LAYOUTS -> R.string.assistant_asking_layouts_all
        AskingTopic.AUTOMATIONS -> R.string.assistant_asking_automations_all
        AskingTopic.REMEMBERING -> R.string.assistant_asking_remembering_all
        else -> null
    }
}

/**
 * The presets, and every topic by itself only for who opens it: a switch that is on while it asks, or its choices where there are
 * more than two, which are the presets once more where only a part of the topic does harm. What the choices amount to has a line of its own, so nothing moves under the finger when they become the person's own mix.
 */
@Composable
internal fun AskingPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val asking = state.settings.asking
    Announced { Section(stringResource(R.string.assistant_asking_now, stringResource(asking.label()))) }
    Choices {
        AskingPreset.entries.forEach { preset ->
            RadioRow(
                stringResource(preset.label()), asking.preset == preset, stringResource(preset.detail()),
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
            when {
                topic == AskingTopic.APP_STEPS -> Disclosure(title, stringResource(now.label())) {
                    Note(stringResource(R.string.assistant_asking_steps_detail))
                    Choices {
                        Asking.entries.forEach { choice ->
                            val more = if (choice == Asking.ONCE_PER_TASK) stringResource(R.string.assistant_asking_steps_once_detail) else null
                            RadioRow(stringResource(choice.label()), now == choice, more) { onIntent(SettingsIntent.SetAsking(topic, choice)) }
                        }
                    }
                }

                topic.mixed -> {
                    val chosen = asking.presetOf(topic)
                    Disclosure(title, stringResource(chosen?.label() ?: R.string.assistant_asking_custom)) {
                        Choices {
                            AskingPreset.entries.forEach { preset ->
                                RadioRow(stringResource(preset.label()), chosen == preset, topic.asksBefore(preset)?.let { stringResource(it) }) {
                                    onIntent(SettingsIntent.SetAskingPreset(preset, topic))
                                }
                            }
                        }
                    }
                }

                else -> SwitchRow(title, topic.detail(now != Asking.NEVER)?.let { stringResource(it) }, now != Asking.NEVER) { ask ->
                    onIntent(SettingsIntent.SetAsking(topic, if (ask) Asking.EVERY_TIME else Asking.NEVER))
                }
            }
        }
    }
}
