// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import java.util.Locale

/** Which keys are up. */
internal enum class KeyPage { LETTERS, NUMBERS, ACCENTS }

/**
 * The keys and what they do to the text, without drawing. Latin letters in the order the language is used to; other
 * scripts are for the voice or the phone.
 */
internal object CarKeys {
    private val QWERTY = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val QWERTZ = listOf("qwertzuiop", "asdfghjkl", "yxcvbnm")
    private val AZERTY = listOf("azertyuiop", "qsdfghjklm", "wxcvbn")
    private val NUMBERS = listOf("1234567890", "-/.,'&()#", "+:@\"!?")
    private val ACCENTS = listOf("\u00e0\u00e1\u00e2\u00e3\u00e4\u00e5\u00e6\u00e7\u010d\u00f1", "\u00e8\u00e9\u00ea\u00eb\u00ed\u00ee\u00ef\u0142\u0161\u017e", "\u00f3\u00f4\u00f5\u00f6\u00f8\u00fa\u00fc\u00df")

    fun rows(page: KeyPage, language: String): List<String> = when (page) {
        KeyPage.LETTERS -> when (language) {
            "de", "cs", "sk", "hu", "sl", "hr" -> QWERTZ
            "fr" -> AZERTY
            else -> QWERTY
        }

        KeyPage.NUMBERS -> NUMBERS
        KeyPage.ACCENTS -> ACCENTS
    }

    /** A name or an address starts every word with a capital, unless Shift says otherwise. */
    fun capital(text: String, shift: Boolean): Boolean = (text.isEmpty() || text.last() == ' ') != shift

    fun type(text: String, key: Char, capital: Boolean, max: Int, locale: Locale): String {
        val typed = if (capital) key.toString().uppercase(locale) else key.toString()
        return if (text.length + typed.length > max) text else text + typed
    }

    /** One space between words, none before the first. */
    fun space(text: String, max: Int): String = if (text.isEmpty() || text.last() == ' ' || text.length >= max) text else "$text "

    fun delete(text: String): String = when {
        text.length >= 2 && text.last().isLowSurrogate() -> text.dropLast(2)
        else -> text.dropLast(1)
    }

    fun deleteWord(text: String): String = text.trimEnd().let { it.substring(0, it.lastIndexOf(' ') + 1) }
}

/**
 * What is being typed on the car display, with the place where the next letter goes. [hint] is what belongs here, also for a
 * screen reader once there is text. [onClear] adds the button that empties the field, with its room from the start.
 */
@Composable
internal fun CarField(text: String, hint: String, modifier: Modifier = Modifier, onClear: (() -> Unit)? = null) {
    val palette = LocalPalette.current
    val spoken = if (text.isEmpty()) hint else "$hint: $text"
    Row(
        modifier.fillMaxWidth().heightIn(min = if (onClear == null) 56.dp else Dash.CAR_TARGET)
            .clip(Dash.control).background(palette.surfaceRaised.toColor()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (text.isEmpty()) hint else "$text|",
            // The caret is for the eye only.
            Modifier.weight(1f).clearAndSetSemantics {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            }.padding(horizontal = Dash.space4),
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Normal,
            color = (if (text.isEmpty()) palette.onSurfaceMuted else palette.onSurface).toColor(), maxLines = 1,
            // The end is where the person is typing.
            overflow = TextOverflow.StartEllipsis,
        )
        if (onClear != null && text.isNotEmpty()) {
            IconAction(R.drawable.ic_close, stringResource(R.string.places_clear), onClick = onClear)
        }
    }
}

/**
 * Autobahn's own keyboard for the car display, where Android's cannot appear. Every key fills its cell, so neighbours leave
 * no dead space: ten across are 70 dp on an 800 dp display with a side rail, and at least [LOWEST] high.
 */
@Composable
internal fun CarKeyboard(
    text: String, max: Int, done: String, enabled: Boolean, onText: (String) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier,
) {
    val locale = LocalLocale.current.platformLocale
    var page by remember { mutableStateOf(KeyPage.LETTERS) }
    var shift by remember { mutableStateOf(false) }
    val capital = page != KeyPage.NUMBERS && CarKeys.capital(text, shift)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val height = (maxHeight / 4).coerceIn(LOWEST, 88.dp)
        Column(Modifier.fillMaxWidth()) {
            CarKeys.rows(page, locale.language).forEachIndexed { index, keys ->
                Row(Modifier.fillMaxWidth().height(height)) {
                    if (index == 2 && page != KeyPage.NUMBERS) {
                        // Lit for what the next letter is, not for the press: a word starts with a capital by itself.
                        Key(
                            null, stringResource(R.string.keyboard_shift), 1.4f, R.drawable.ic_key_shift, strong = capital,
                            state = stringResource(if (capital) R.string.keyboard_capitals else R.string.keyboard_small),
                        ) { shift = !shift }
                    }
                    for (key in keys) {
                        val shown = if (capital) key.toString().uppercase(locale) else key.toString()
                        Key(shown, shown) {
                            onText(CarKeys.type(text, key, capital, max, locale))
                            shift = false
                        }
                    }
                    if (index == 2) Key(
                        null, stringResource(R.string.keyboard_delete), 1.4f, R.drawable.ic_key_delete,
                        held = stringResource(R.string.keyboard_delete_word) to { onText(CarKeys.deleteWord(text)) },
                    ) { onText(CarKeys.delete(text)) }
                }
            }
            Row(Modifier.fillMaxWidth().height(height)) {
                val other = if (page == KeyPage.NUMBERS) KeyPage.LETTERS else KeyPage.NUMBERS
                Key(if (other == KeyPage.NUMBERS) "123" else "abc", pageName(other), 1.5f) { page = other }
                val third = if (page == KeyPage.ACCENTS) KeyPage.LETTERS else KeyPage.ACCENTS
                Key(if (third == KeyPage.ACCENTS) "\u00e0\u00e9" else "abc", pageName(third), 1.5f) { page = third }
                Key(stringResource(R.string.keyboard_space), stringResource(R.string.keyboard_space), 4f) {
                    onText(CarKeys.space(text, max))
                }
                Key(done, done, 3f, strong = true, enabled = enabled, onPress = onDone)
            }
        }
    }
}

@Composable
private fun pageName(page: KeyPage) = stringResource(
    when (page) {
        KeyPage.LETTERS -> R.string.keyboard_letters
        KeyPage.NUMBERS -> R.string.keyboard_numbers
        KeyPage.ACCENTS -> R.string.keyboard_accents
    },
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RowScope.Key(
    label: String?, spoken: String, weight: Float = 1f, @DrawableRes icon: Int? = null, strong: Boolean = false,
    enabled: Boolean = true, state: String? = null,
    held: Pair<String, () -> Unit>? = null, onPress: () -> Unit,
) {
    val palette = LocalPalette.current
    Box(
        Modifier.weight(weight).fillMaxHeight()
            .combinedClickable(
                enabled = enabled, role = Role.Button, onLongClickLabel = held?.first, onLongClick = held?.second,
                onClick = onPress,
            )
            .semantics {
                contentDescription = spoken
                if (state != null) stateDescription = state
            }
            .padding(3.dp).clip(Dash.control)
            .background((if (strong && enabled) palette.accent else palette.surfaceRaised).toColor()),
        contentAlignment = Alignment.Center,
    ) {
        val ink = (if (!enabled) palette.onSurfaceMuted else if (strong) palette.onAccent else palette.onSurface).toColor()
        if (label != null) {
            val style = MaterialTheme.typography.titleLarge.copy(lineHeight = TextUnit.Unspecified)
            Text(
                label, Modifier.clearAndSetSemantics { }, style = style, maxLines = 1, color = ink,
                // At a large text size as large as the key has room for: half a word on a key is none.
                autoSize = TextAutoSize.StepBased(12.sp, style.fontSize),
            )
        } else if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(28.dp))
        }
    }
}

/** On a display too low for more; the sheet around it scrolls nothing. */
private val LOWEST: Dp = 56.dp
