// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.render.focusRing
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor


/**
 * Where something is drawn. On [CAR] (the car picture) every control is at least [Dash.CAR_TARGET], text is a step
 * larger and nothing asks for typing; [PHONE] is the phone or tablet in the hand.
 */
enum class DashSurface { PHONE, CAR }

val LocalDashSurface = staticCompositionLocalOf { DashSurface.PHONE }

/** On API 37 with a physical keyboard the IME can report the entire window, leaving no UI at all.
 * Ignore that impossible inset, not the independent taskbar/cutout. Real keyboards still get their full height. */
internal fun usableIme(bottom: Int, windowHeight: Int): Boolean = bottom > 0 && bottom < windowHeight

/** The API 37 hardware-keyboard IME can also intercept every tap while drawing nothing. Only dismiss
 * that full-window input target with a physical keyboard exposed and Autobahn's own local form focused. */
@Composable
internal fun RecoverHardwareKeyboard() {
    val config = LocalConfiguration.current
    if (config.keyboard != Configuration.KEYBOARD_QWERTY || config.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_NO) return
    val controller = LocalSoftwareKeyboardController.current
    val window = LocalWindowInfo.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    fun coversWindow() = window.isWindowFocused && window.containerSize.height > 0 &&
        ime.getBottom(density) >= window.containerSize.height
    if (coversWindow()) LaunchedEffect(controller) {
        if (coversWindow()) controller?.hide()
    }
}

@Composable
internal fun keyboardInsets(): WindowInsets {
    val ime = WindowInsets.ime
    val bottom = ime.getBottom(LocalDensity.current)
    return if (usableIme(bottom, LocalWindowInfo.current.containerSize.height)) ime else WindowInsets(0, 0, 0, 0)
}

/** The rail's edge and thickness on the surface being drawn, so a sheet leaves the rail visible and usable. */
internal data class RailEdge(val dock: DockPosition? = null, val thickness: Dp = 0.dp, /** How far along the edge the middle of each place is. */ val middle: Map<EdgePlace, Dp> = emptyMap())

internal val LocalRailEdge = staticCompositionLocalOf { RailEdge() }

/** The least size of a control on the surface being drawn. */
@Composable
fun targetSize(): Dp = if (LocalDashSurface.current == DashSurface.CAR) Dash.CAR_TARGET else Dash.TARGET

/**
 * A question over the windows, in the same window so that the edge keeps its place: that is never covered. Back and a press anywhere else
 * close it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SheetFrame(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalPalette.current
    val closeLabel = stringResource(R.string.action_close)
    val outside = stringResource(R.string.panel_outside)
    val room = LocalRailEdge.current.room()
    val focus = remember { FocusRequester() }
    val inside = remember { FocusRequester() }
    // It stays above the on-screen keyboard. The windows do not move.
    Box(Modifier.fillMaxSize().padding(room).consumeWindowInsets(room).semantics { testTagsAsResourceId = true }) {
        Box(
            Modifier.matchParentSize().background(Color.Black.copy(alpha = Dash.SCRIM_ALPHA))
                // A keyboard has Close and Back; focus on the dimmed area could not be seen.
                .focusProperties { canFocus = false }
                .testTag(TAG_SCRIM)
                .semantics {
                    contentDescription = outside
                    traversalIndex = 1f
                }
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = closeLabel, onClick = onDismiss),
        )
        // A tablet with a physical keyboard can reveal its taskbar without reporting any IME height.
        // Only the sheet avoids that inset: resizing the workspace would resize all the hosted displays.
        Box(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars.union(keyboardInsets())).padding(Dash.space2),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().clip(Dash.panel).background(palette.surface.toColor())
                    .testTag("sheet_task")
                    .semantics {
                        paneTitle = title
                        isTraversalGroup = true
                    }
                    // Taps on the sheet must not reach the dimmed windows.
                    .pointerInput(Unit) {}
                    .focusRequester(focus).focusGroup()
                    .padding(start = Dash.space6, end = Dash.space3, top = Dash.space3, bottom = Dash.space4),
            ) {
                // The title and Close stay put; only what is below them scrolls.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.onSurface.toColor(),
                        maxLines = labelLines(),
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    IconAction(R.drawable.ic_close, closeLabel, onClick = onDismiss)
                }
                Spacer(Modifier.size(Dash.space2))
                Column(
                    Modifier.weight(1f, fill = false).focusRequester(inside).focusGroup()
                        .verticalScroll(rememberScrollState()).padding(end = Dash.space3),
                ) { content() }
            }
        }
    }
    // Past the title's buttons, which Back does as well; to them when there is nothing else.
    FocusSurface(inside, focus)
}

/**
 * One row of a list: an icon, a title, one line of detail and whatever sits at the end. The whole row is the target.
 * A selected row shows a check at the end; rows are otherwise identical, so the eye finds the difference.
 */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    @DrawableRes icon: Int? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    ground: Color = controlTone(),
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val palette = LocalPalette.current
    val car = LocalDashSurface.current == DashSurface.CAR
    val text = (if (enabled) palette.onSurface else palette.onSurfaceMuted).toColor()
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = targetSize())
            .clip(Dash.control)
            .background(ground).then(if (ground == LocalPalette.current.surface.toColor() && LocalOnPaper.current) Modifier else Modifier.edged(Dash.control))
            .then(
                if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                else Modifier,
            )
            .semantics { this.selected = selected }
            .padding(horizontal = Dash.space4, vertical = Dash.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(Dash.space4))
        } else if (icon != null) {
            Icon(
                painterResource(icon), contentDescription = null, tint = text,
                modifier = Modifier.size(if (car) 32.dp else 24.dp),
            )
            Spacer(Modifier.width(Dash.space4))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = text,
                maxLines = labelLines(),
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Text(
                    detail,
                    style = if (car) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    color = palette.onSurfaceMuted.toColor(),
                    maxLines = 1 + labelLines(),
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(Dash.space3))
            trailing()
        }
        if (selected) {
            Spacer(Modifier.width(Dash.space3))
            Icon(
                painterResource(R.drawable.ic_check), contentDescription = null,
                tint = palette.accent.toColor(), modifier = Modifier.size(24.dp),
            )
        }
    }
}

/** The one main action of a screen or sheet, in the green of the sign. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
) = LocalPalette.current.let { ToneButton(text, onClick, modifier, enabled, icon, it.signal.toColor(), it.onSignal.toColor()) }

/** Any other action: the same shape, one tone off what it stands on ([LocalOnPaper]). */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
) = ToneButton(text, onClick, modifier, enabled, icon, controlTone(), LocalPalette.current.onSurface.toColor(), quiet = true)

/** The one thing to press on a page that is about something running: Stop. In ink, because it ends and doesn't lead on. */
@Composable
internal fun InkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, @DrawableRes icon: Int? = null) =
    LocalPalette.current.let { ToneButton(text, onClick, modifier, enabled, icon, it.onSurface.toColor(), it.surface.toColor()) }

/** What deletes and can't be taken back, in the question before it. */
@Composable
internal fun DeleteButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) =
    LocalPalette.current.let { ToneButton(text, onClick, modifier, true, null, it.danger.toColor(), it.onDanger.toColor()) }

@Composable
private fun ToneButton(
    text: String, onClick: () -> Unit, modifier: Modifier, enabled: Boolean, @DrawableRes icon: Int?, ground: Color, ink: Color, quiet: Boolean = false,
) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.givesUnder(source).heightIn(min = targetSize()).clip(Dash.control)
            .background(if (enabled) ground else p.sunk.toColor())
            .then(if (quiet || !enabled) Modifier.edged(Dash.control) else Modifier)
            .clickable(source, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Dash.space4, vertical = Dash.space2),
        Arrangement.Center, Alignment.CenterVertically,
    ) { ButtonContent(text, icon, if (enabled) ink else p.onSurfaceMuted.toColor()) }
}

@Composable
private fun ButtonContent(text: String, @DrawableRes icon: Int?, ink: Color) {
    val car = LocalDashSurface.current == DashSurface.CAR
    if (icon != null) {
        Icon(painterResource(icon), contentDescription = null, Modifier.size(if (car) 28.dp else 22.dp), ink)
        Spacer(Modifier.width(Dash.space2))
    }
    Text(
        text, color = ink, textAlign = TextAlign.Center,
        style = if (car) MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.labelLarge,
        maxLines = labelLines(),
        overflow = TextOverflow.Ellipsis,
    )
}

/** An icon-only button with a content description and a full-size target. */
@Composable
fun IconAction(
    @DrawableRes icon: Int,
    description: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val size = targetSize()
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(size)
            .clip(Dash.control)
            .focusRing(interaction, palette.onSurface.toColor(), Dash.control)
            .clickable(interaction, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                onClick(description) { onClick(); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            tint = (if (enabled) palette.onSurface else palette.onSurfaceMuted).toColor(),
            modifier = Modifier.size(if (size >= Dash.CAR_TARGET) 32.dp else 24.dp),
        )
    }
}

/** True where pages are drawn as the second column beside a list (wide settings): content starts under the title. */
val LocalPageBesideList = staticCompositionLocalOf { false }

/** In two-pane Settings the page arrow goes back inside Settings while the list button closes Settings. */
internal val LocalPageBackLabel = staticCompositionLocalOf<String?> { null }

/** The field of a page, on which its groups lie like the windows on Home. */
@Composable
internal fun PageGround(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    CompositionLocalProvider(LocalOnPaper provides false) {
        Column(modifier.fillMaxSize().background(LocalPalette.current.background.toColor()), content = content)
    }

/** A page with a back button and a title, or a drawing in its place ([drawing]), scrolling. Used by settings and setup. */
@Composable
fun Page(title: String, onBack: (() -> Unit)?, drawing: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPalette.current
    PageGround {
        PageBar(title, onBack, drawing)
        // The whole width scrolls; the content keeps a readable width in the middle of it, or starts under the
        // title where the page is a column beside a list.
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = if (LocalPageBesideList.current) Alignment.Start else Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier
                    .widthIn(max = PAGE_MAX_WIDTH_DP.dp)
                    .fillMaxWidth()
                    .padding(horizontal = Dash.space4, vertical = Dash.space2),
                verticalArrangement = Arrangement.spacedBy(Dash.space3),
                content = content,
            )
            Spacer(Modifier.size(Dash.space6))
        }
    }
}

@Composable
private fun PageBar(title: String, onBack: (() -> Unit)?, drawing: (@Composable () -> Unit)? = null) {
    val palette = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Dash.space2, vertical = Dash.space1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconAction(R.drawable.ic_back, LocalPageBackLabel.current ?: stringResource(R.string.action_back), onClick = onBack)
        } else {
            Spacer(Modifier.width(Dash.space4))
        }
        Spacer(Modifier.width(Dash.space1))
        // It stands for the title, which a screen reader still says.
        if (drawing != null) Box(
            Modifier.heightIn(min = Dash.TARGET).semantics {
                heading()
                contentDescription = title
            },
            Alignment.CenterStart,
        ) { drawing() } else Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            color = palette.onSurface.toColor(),
            maxLines = labelLines(),
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.heightIn(min = Dash.TARGET).padding(vertical = Dash.space3).semantics { heading() },
        )
    }
}

/** The widest a settings page's content gets, in dp, however wide the window is. */
const val PAGE_MAX_WIDTH_DP: Int = 640

/** A page whose content scrolls by itself (a library page): the same title bar, no scroll container around it. */
@Composable
fun PlainPage(title: String, onBack: (() -> Unit)?, content: @Composable () -> Unit) {
    val palette = LocalPalette.current
    PageGround {
        PageBar(title, onBack)
        Box(
            Modifier.fillMaxWidth().weight(1f),
            contentAlignment = if (LocalPageBesideList.current) Alignment.TopStart else Alignment.TopCenter,
        ) {
            Box(Modifier.widthIn(max = PAGE_MAX_WIDTH_DP.dp).fillMaxWidth()) { content() }
        }
    }
}

/** The quiet label above a group of rows. Sentence case, muted, never the accent. */
@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = LocalPalette.current.onSurfaceMuted.toColor(),
        modifier = Modifier.padding(top = Dash.space4, start = Dash.space1).semantics { heading() },
    )
}

@Composable
fun Body(text: String, modifier: Modifier = Modifier, muted: Boolean = false) {
    val palette = LocalPalette.current
    Text(
        text,
        modifier = modifier,
        style = if (LocalDashSurface.current == DashSurface.CAR) MaterialTheme.typography.titleLarge
        else MaterialTheme.typography.bodyLarge,
        color = (if (muted) palette.onSurfaceMuted else palette.onSurface).toColor(),
    )
}

/** One status row: what, its state in a word, and one sentence. The state is plain text, not a badge. */
@Composable
fun StatusRow(title: String, state: String, detail: String, ready: Boolean) {
    val palette = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Dash.group)
            .background(palette.surface.toColor()).edged(Dash.group)
            .padding(Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space1),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.onSurface.toColor(),
                modifier = Modifier.weight(1f)
            )
            Text(
                state,
                style = MaterialTheme.typography.labelLarge,
                color = (if (ready) palette.onSurfaceMuted else palette.warning).toColor(),
            )
        }
        if (detail.isNotBlank()) {
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceMuted.toColor())
        }
    }
}
