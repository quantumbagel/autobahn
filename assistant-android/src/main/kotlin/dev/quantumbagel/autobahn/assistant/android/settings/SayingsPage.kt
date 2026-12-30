// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.ui.BodyText
import dev.quantumbagel.autobahn.assistant.android.ui.CONTROL_CORNER
import dev.quantumbagel.autobahn.assistant.android.ui.PHONE_TARGET
import dev.quantumbagel.autobahn.assistant.tool.TopicSayings

/**
 * Everything the assistant can do, by topic, in sentences people say: what the tools say about themselves. A press puts a sentence into Talk's text field
 * ([onTry]), because the names in it are made up. What isn't set up yet is dimmed, and a press goes to where it is.
 */
@Composable
internal fun SayingsPage(state: AssistantSettingsUiState, onIntent: (SettingsIntent) -> Unit, onTry: ((String) -> Unit)?) {
    Note(stringResource(if (onTry == null) R.string.assistant_sayings_intro else R.string.assistant_sayings_intro_try))
    state.sayings.forEach { topic ->
        Section(topic.topic.title)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(CONTROL_CORNER)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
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

@Composable
private fun SayingRow(said: TopicSayings.Saying, onPress: (() -> Unit)?) = Column(
    Modifier.fillMaxWidth().heightIn(min = PHONE_TARGET)
        .then(if (onPress == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onPress))
        .padding(horizontal = 16.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.Center,
) {
    Text(
        said.words, style = MaterialTheme.typography.bodyLarge,
        color = if (said.missing == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    said.missing?.let { BodyText(if (it.where == null) it.reason else stringResource(R.string.assistant_sayings_set_up), muted = true) }
}
