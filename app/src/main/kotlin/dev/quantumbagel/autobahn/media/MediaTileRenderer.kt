// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.drive.VehicleFrame
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.tiles.MusicPlayer
import dev.quantumbagel.autobahn.tiles.TileContext
import dev.quantumbagel.autobahn.tiles.TileRenderer
import dev.quantumbagel.autobahn.ui.DashSurface
import dev.quantumbagel.autobahn.ui.LocalDashSurface
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/**
 * The media tile: what is playing with its controls ([MusicPlayer]), or, without notification access or with nothing
 * playing, one explanation across the whole tile and no controls.
 */
class MediaTileRenderer(
    private val media: StateFlow<MediaSnapshot?>,
    private val frames: StateFlow<VehicleFrame>,
    private val restrictions: StateFlow<Boolean>,
) : TileRenderer {
    override val title: Int get() = R.string.tile_media

    @Composable
    override fun Content(context: TileContext) {
        val snapshot by media.collectAsState()
        val frame by frames.collectAsStateWithLifecycle()
        val enabled by restrictions.collectAsStateWithLifecycle()
        val state = remember(snapshot, frame.view.decision, enabled) {
            MediaTileModel.from(snapshot, frame.view.decision, enabled)
        }
        when (state) {
            MediaTileState.Loading -> Unread(context)
            is MediaTileState.NeedsAccess -> if (state.blocked == null) {
                Access(state.androidSwitch, context)
            } else {
                Status(
                    context,
                    stringResource(R.string.media_access_blocked_title),
                    stringResource(R.string.media_access_blocked)
                )
            }

            MediaTileState.NothingPlaying -> Status(context, stringResource(R.string.media_nothing), null)

            is MediaTileState.Resumable -> Resume(state.player, context)

            is MediaTileState.Playing -> {
                val next = remember(snapshot) { snapshot?.let(MediaTileModel::nextSource) }
                MusicPlayer(state, next, context)
            }
        }
    }

    /**
     * Nothing was read yet, or reading fails, which is tried again every second. The first is over before anybody
     * wonders, so only a wait gets words.
     */
    @Composable
    private fun Unread(context: TileContext) {
        var late by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(UNREAD_MS)
            late = true
        }
        if (late) Status(context, stringResource(R.string.media_unread), stringResource(R.string.media_unread_detail))
    }

    /** The last player, not running. There is one thing to do, so the window itself takes the press, as below. */
    @Composable
    private fun Resume(player: LastPlayer, context: TileContext) = when (player.stage) {
        ResumeStage.READY -> Status(
            context, stringResource(R.string.music_resume, player.appLabel),
            stringResource(R.string.music_resume_detail), R.drawable.ic_play, detailNeeded = false,
        )

        ResumeStage.ASKING -> Status(context, stringResource(R.string.music_starting, player.appLabel), null)
        ResumeStage.FAILED -> Status(
            context, stringResource(R.string.music_failed, player.appLabel), stringResource(R.string.music_failed_detail),
        )
    }

    // The parent owns the whole hit target, including its accessibility click and long press. This key is visual only.
    @Composable
    private fun Access(androidSwitch: Boolean, context: TileContext) {
        val p = LocalPalette.current
        val scale = LocalDensity.current.fontScale
        val compact = context.widthDp < 336f * scale || context.heightDp < 152f * scale
        // Leave room for both disclosure lines even at the minimum pane height.
        val keyHeight = (context.heightDp - 44f * scale - 16f).dp.coerceIn(0.dp, Dash.CAR_TARGET)
        // Android's settings open on the phone, where nobody at the car display would look for them.
        val onCar = LocalDashSurface.current == DashSurface.CAR
        val action = when {
            onCar -> if (androidSwitch) R.string.media_finish_on_phone else R.string.media_setup_on_phone
            !compact -> R.string.media_access_title
            androidSwitch -> R.string.media_panel_finish
            else -> R.string.media_panel_setup
        }
        val instruction = when {
            compact -> R.string.media_panel_access_short
            androidSwitch -> R.string.media_panel_switch
            else -> R.string.media_panel_allow
        }
        val privacy = if (compact) R.string.media_panel_privacy_short else R.string.media_panel_privacy
        val spoken = stringResource(if (androidSwitch) R.string.media_access_android else R.string.media_access_optin)
        Column(
            Modifier.fillMaxSize().padding(Dash.space1),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                Modifier.background(p.surfaceRaised.toColor(), Dash.control)
                    .heightIn(min = keyHeight)
                    .padding(horizontal = if (compact) Dash.space2 else Dash.space4, vertical = Dash.space1),
                horizontalArrangement = Arrangement.spacedBy(Dash.space2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!compact) Icon(painterResource(R.drawable.ic_music), null, tint = p.onSurfaceMuted.toColor())
                Text(
                    stringResource(action), style = MaterialTheme.typography.titleLarge, color = p.onSurface.toColor(),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Icon(painterResource(R.drawable.ic_chevron_right), null, tint = p.onSurface.toColor())
            }
            Spacer(Modifier.height(if (compact) Dash.space1 else Dash.space2))
            // Keep the full, step-specific explanation for spoken feedback even when the visible copy is abbreviated.
            val explanation = Modifier.clearAndSetSemantics { text = AnnotatedString(spoken) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dash.space1, Alignment.CenterHorizontally)) {
                Text(
                    stringResource(instruction),
                    if (androidSwitch) explanation else Modifier,
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.onSurfaceMuted.toColor(),
                    textAlign = TextAlign.Center,
                )
                Text(
                    stringResource(privacy),
                    if (androidSwitch) Modifier else explanation,
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.onSurfaceMuted.toColor(),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }

    /** [detailNeeded] false: a short window leaves the detail out, for the title says what to do. */
    @Composable
    private fun Status(
        context: TileContext, title: String, detail: String?, @DrawableRes icon: Int = R.drawable.ic_music,
        detailNeeded: Boolean = true,
    ) {
        val p = LocalPalette.current
        val scale = LocalDensity.current.fontScale
        Column(
            Modifier.fillMaxSize().padding(Dash.space1),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dash.space1, Alignment.CenterVertically),
        ) {
            // In a short window the icon stands beside the words instead of above them.
            val tall = context.heightDp >= 176f * scale
            if (tall) Icon(painterResource(icon), null, Modifier.size(32.dp), tint = p.onSurfaceMuted.toColor())
            Row(
                horizontalArrangement = Arrangement.spacedBy(Dash.space2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!tall) Icon(painterResource(icon), null, Modifier.size(28.dp), tint = p.onSurfaceMuted.toColor())
                Text(
                    title,
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleLarge,
                    color = p.onSurface.toColor(),
                    textAlign = TextAlign.Center
                )
            }
            if (detail != null && (tall || detailNeeded)) Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = p.onSurfaceMuted.toColor(),
                textAlign = TextAlign.Center
            )
        }
    }

    private companion object {
        /** Long enough for a first read, short enough not to leave a window empty. */
        const val UNREAD_MS = 3_000L
    }
}
