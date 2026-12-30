// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage as AssistantPage
import dev.quantumbagel.autobahn.assistant.android.settings.needsWaiting
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.IdentityVault
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.onboarding.SetupProgress
import dev.quantumbagel.autobahn.onboarding.SetupTags
import dev.quantumbagel.autobahn.onboarding.StepPosition
import dev.quantumbagel.autobahn.prefs.Navigator
import dev.quantumbagel.autobahn.prefs.Route
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The column of the first question; the other steps use the page width. */
private val WHERE_WIDTH = 560.dp

/** From this width the car step puts its link beside the main button, so the step fits a 480 dp tall display. */
private val SIDE_BY_SIDE_FROM = 600.dp

/**
 * First-launch setup, one step per [step]: Where, the car (for a car display), then Home.
 * App windows is required before this flow. A certificate, the assistant and the rest of Setup can wait.
 * [go] shows the next route.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SetupScreen(
    step: Route.Setup,
    container: AppContainer,
    ui: HomeUiState,
    navigator: Navigator,
    go: (Route) -> Unit,
) {
    val position = SetupProgress.of(step)
    val back: () -> Unit = { navigator.back(step)?.let(go) }
    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        when (step) {
            Route.Choose -> WhereStep(navigator.knownChoice()) { go(navigator.choose(it)) }

            Route.CarSetup -> CarStep(
                container, position, back,
                onMore = { go(navigator.open(SettingsPage.CAR_SCREEN, step)) },
                onAssistant = {
                    container.assistant.runtime.onSettingsIntent(SettingsIntent.Open(AssistantPage.READY))
                    go(navigator.open(SettingsPage.ASSISTANT, step))
                },
                onContinue = { go(navigator.next(step)) },
            )
        }
    }
}

/**
 * One setup step: Back and "2 of 3" along the top, the title and [content] in a centred column that scrolls when it
 * cannot fit (large text), and [bottom] (the main action) always in view below it.
 */
@Composable
internal fun SetupFrame(
    title: String,
    position: StepPosition?,
    onBack: (() -> Unit)?,
    columnWidth: Dp = Dash.pageWidth,
    centred: Boolean = false,
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalPalette.current
    Column(Modifier.fillMaxSize().background(palette.surface.toColor()).safeDrawingPadding()) {
        if (onBack != null || position != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Dash.space2, vertical = Dash.space1),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    IconAction(
                        R.drawable.ic_back, stringResource(R.string.action_back),
                        Modifier.testTag(SetupTags.BACK), onClick = onBack,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (position != null) {
                    val spoken = stringResource(R.string.setup_step_description, position.index, position.total)
                    Text(
                        stringResource(R.string.setup_step, position.index, position.total),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.onSurfaceMuted.toColor(),
                        modifier = Modifier
                            .padding(horizontal = Dash.space4)
                            .semantics { contentDescription = spoken },
                    )
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewport = maxHeight
            // A short, wide screen (a car-shaped display, a phone on its side) has no height to spare: the actions go
            // beside the content instead of under it, so the content keeps the whole height and nothing hides.
            val beside = bottom != null && sideActions()
            val body: @Composable (Modifier) -> Unit = { modifier ->
                Column(
                    modifier
                        .verticalScroll(rememberScrollState())
                        .then(if (centred) Modifier.heightIn(min = viewport) else Modifier),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = if (centred) Arrangement.Center else Arrangement.Top,
                ) {
                    Column(
                        Modifier
                            .widthIn(max = columnWidth)
                            .fillMaxWidth()
                            .padding(horizontal = Dash.space6, vertical = Dash.space2),
                        verticalArrangement = Arrangement.spacedBy(Dash.space3),
                    ) {
                        Text(
                            title,
                            style = MaterialTheme.typography.headlineSmall,
                            color = palette.onSurface.toColor(),
                            modifier = Modifier.padding(bottom = Dash.space1).semantics { heading() },
                        )
                        content()
                    }
                }
            }
            if (beside) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center) {
                    body(Modifier.weight(1f, fill = false).widthIn(max = columnWidth))
                    Column(
                        Modifier
                            .width(SIDE_ACTIONS_WIDTH)
                            .heightIn(min = viewport)
                            .verticalScroll(rememberScrollState())
                            .padding(end = Dash.space6, top = Dash.space2, bottom = Dash.space3),
                        verticalArrangement = Arrangement.spacedBy(Dash.space2, Alignment.Bottom),
                        content = bottom,
                    )
                }
            } else {
                body(Modifier.fillMaxWidth())
            }
        }
        if (bottom != null) {
            run {
                // Drawn beside the content above on a short, wide screen; here it would be a second copy.
                if (!sideActions()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Column(
                            Modifier
                                .widthIn(max = minOf(columnWidth, Dash.pageWidth))
                                .fillMaxWidth()
                                .padding(horizontal = Dash.space6, vertical = Dash.space3),
                            verticalArrangement = Arrangement.spacedBy(Dash.space2),
                            content = bottom,
                        )
                    }
                }
            }
        }
    }
}

private val SIDE_ACTIONS_BELOW = 560.dp
private val SIDE_ACTIONS_FROM = 840.dp
private val SIDE_ACTIONS_WIDTH = 340.dp

/** Whether this window is short and wide, so the actions sit beside the content, not under it. */
@Composable
private fun sideActions(): Boolean {
    val c = androidx.compose.ui.platform.LocalConfiguration.current
    return c.screenHeightDp.dp < SIDE_ACTIONS_BELOW && c.screenWidthDp.dp >= SIDE_ACTIONS_FROM
}


/** Step 1: where Autobahn will be used. Two large choices and one line, nothing else. */
@Composable
private fun WhereStep(chosen: StartChoice?, onChoose: (StartChoice) -> Unit) {
    SetupFrame(
        title = stringResource(R.string.first_title),
        position = null,
        onBack = null,
        columnWidth = WHERE_WIDTH,
        centred = true,
    ) {
        ListRow(
            title = stringResource(R.string.first_device),
            icon = R.drawable.ic_phone,
            selected = chosen == StartChoice.THIS_DEVICE,
            onClick = { onChoose(StartChoice.THIS_DEVICE) },
            modifier = Modifier.heightIn(min = Dash.CAR_TARGET).testTag(SetupTags.WHERE_DEVICE),
        )
        ListRow(
            title = stringResource(R.string.first_car),
            detail = stringResource(R.string.first_car_detail),
            icon = R.drawable.ic_car,
            selected = chosen == StartChoice.CAR_SCREEN,
            onClick = { onChoose(StartChoice.CAR_SCREEN) },
            modifier = Modifier.heightIn(min = Dash.CAR_TARGET).testTag(SetupTags.WHERE_CAR),
        )
        Body(stringResource(R.string.first_changeable), muted = true)
    }
}

/**
 * Step 2, for a car display: the certificate first and plainly, its import, and on. Never blocks: without a certificate
 * importing one is the main action and "Skip for now" stands below (the car choice stays, so a later import just works).
 */
@Composable
private fun CarStep(
    container: AppContainer,
    position: StepPosition?,
    onBack: () -> Unit,
    onMore: () -> Unit,
    onAssistant: () -> Unit,
    onContinue: () -> Unit,
) {
    // Starts nothing: an assistant that isn't on needs nothing for the car yet, and offers this once it is set up.
    val assistantOn by container.assistant.enabled.collectAsState()
    val vault by produceState<IdentityVault?>(null) { value = withContext(Dispatchers.IO) { container.identityVault } }
    val ready = vault?.let { v -> v.status.collectAsState().value is IdentityStatus.Ready } == true
    SetupFrame(
        title = stringResource(R.string.car_setup_title),
        position = position,
        onBack = onBack,
        bottom = {
            val onward: @Composable (Modifier) -> Unit = { modifier ->
                val tagged = modifier.testTag(SetupTags.PRIMARY)
                if (ready) PrimaryButton(stringResource(R.string.car_setup_continue), onContinue, tagged)
                else SecondaryButton(stringResource(R.string.car_setup_skip), onContinue, tagged)
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= SIDE_BY_SIDE_FROM) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MoreCarSettings(onMore)
                        Spacer(Modifier.weight(1f))
                        onward(Modifier.widthIn(min = 240.dp))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                        onward(Modifier.fillMaxWidth())
                        MoreCarSettings(onMore)
                    }
                }
            }
            Body(stringResource(R.string.car_setup_untested), muted = true)
        },
    ) {
        if (!ready) Body(stringResource(R.string.car_setup_intro))
        CertificateSetup(container, compact = true)
        if (!ready) {
            var about by rememberSaveable { mutableStateOf(false) }
            FoldRow(stringResource(R.string.car_setup_about), about, { about = it }, icon = R.drawable.ic_info)
            if (about) Folded {
                Body(stringResource(R.string.car_setup_about_certificate))
                Body(stringResource(R.string.car_certificate_lead))
            }
        }
        if (ready) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.ic_cable), contentDescription = null,
                    tint = LocalPalette.current.onSurface.toColor(), modifier = Modifier.size(24.dp),
                )
                Body(stringResource(R.string.car_setup_ready), Modifier.padding(start = Dash.space3))
            }
        }
        FirstCarWhileLocked(container)
        if (assistantOn) AssistantForCar(container, onAssistant)
    }
}

/** What the assistant still needs from Android, while there is something: in the car the phone is away. */
@Composable
private fun AssistantForCar(container: AppContainer, onOpen: () -> Unit) {
    val state by container.assistant.runtime.settings.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { container.assistant.runtime.onSettingsIntent(SettingsIntent.Refresh) }
    if (state.needsWaiting > 0) ListRow(
        title = stringResource(dev.quantumbagel.autobahn.assistant.android.R.string.assistant_ready_offer),
        detail = stringResource(R.string.car_setup_assistant_detail),
        icon = R.drawable.ic_mic,
        onClick = onOpen,
    )
}

/** The whole Car settings page; nothing on the step needs it. */
@Composable
private fun MoreCarSettings(onClick: () -> Unit) =
    SetupLink(stringResource(R.string.car_setup_more), SetupTags.MORE_CAR_SETTINGS, onClick)

/** A quiet link from a setup step to a settings page that can wait. Back returns to the step. */
@Composable
internal fun SetupLink(text: String, tag: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = Dash.TARGET).testTag(tag)) { Text(text) }
}
