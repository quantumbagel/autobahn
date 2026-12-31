// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.tool.TopicSayings

/**
 * Everything the assistant can do, a row per topic that opens its sentences: what the tools say about themselves. A press puts a sentence into Talk's text field
 * ([onTry]), because the names in it are made up. What isn't set up yet is dimmed, and a press goes to where it is.
 */
@Composable
internal fun SayingsPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit, onTry: ((String) -> Unit)?) {
    Note(stringResource(if (onTry == null) R.string.assistant_sayings_intro else R.string.assistant_sayings_intro_try))
    Rows {
        state.sayings.forEach { topic ->
            key(topic.topic.id) {
                FoldRow(topic.topic.title, topic.sayings.firstOrNull()?.words, whenOpen = null) {
                    topic.sayings.forEach { said ->
                        val where = said.missing?.where
                        SayingRow(
                            said,
                            when {
                                where != null -> ({ onIntent(SettingsIntent.SetUp(where)) })
                                said.missing == null && onTry != null -> ({ onTry(said.words) })
                                else -> null
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SayingRow(said: TopicSayings.Saying, onPress: (() -> Unit)?) = PlainRow(
    said.words, if (onPress == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onPress),
    said.missing?.let { if (it.where == null) it.reason else stringResource(R.string.assistant_sayings_set_up) }, muted = said.missing != null,
)
