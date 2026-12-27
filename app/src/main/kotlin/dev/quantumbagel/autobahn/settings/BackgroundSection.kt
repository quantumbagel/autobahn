// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.Backdrop
import dev.quantumbagel.autobahn.theme.BuiltInWallpaper
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.WallpaperStore
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * After [picked] took the place of [replaced], drops the photos neither the theme nor its Undo needs. Not in a
 * [safeStart]: its document knows nothing of the person's photo, so by it that photo would look unused.
 */
internal fun dropUnusedPhotos(store: WallpaperStore, picked: String, replaced: String?, safeStart: Boolean) {
    if (!safeStart) store.prune(setOfNotNull(picked, replaced))
}

/**
 * Settings, Appearance, Background: none, one of the built-in backgrounds drawn in code, or a photo the person picks
 * with the system photo picker (copied into the app's private storage, downscaled and size-capped; the document and
 * a backup carry only its name). Every choice is a theme edit through the edit pipeline.
 */
@Composable
internal fun BackgroundSection(container: AppContainer, theme: ThemeRef, onIntent: (HomeIntent) -> Unit) {
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<String?>(null) }
    val palette = LocalPalette.current
    val appearance = palette.appearance
    val name = theme.wallpaper
    val backdrop by produceState<Backdrop?>(null, name, appearance) {
        value = withContext(Dispatchers.IO) {
            Backdrop.of(name, appearance) { container.wallpapers.exists(it) }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            problem = try {
                val picked = container.images.importWallpaper(uri)
                // The theme as it is now (the picker may have taken a while), with the new picture.
                val now = container.controller.state.value.document?.theme ?: theme
                onIntent(EditIntent.SetTheme(now.copy(wallpaper = picked)))
                withContext(Dispatchers.IO) {
                    dropUnusedPhotos(container.wallpapers, picked, now.wallpaper, container.safeStart)
                }
                null
            } catch (e: IOException) {
                e.message ?: ""
            }
        }
    }

    SectionTitle(stringResource(R.string.display_background))
    SettingsGroup(Modifier.selectableGroup()) {
        ChoiceRow(stringResource(R.string.background_none), selected = name == null) {
            onIntent(EditIntent.SetTheme(theme.copy(wallpaper = null)))
        }
        BuiltInWallpaper.entries.forEach { w ->
            ChoiceRow(stringResource(builtInLabel(w)), selected = name == w.id) {
                onIntent(EditIntent.SetTheme(theme.copy(wallpaper = w.id)))
            }
        }
        // "Your photo" is the picker: chosen when a photo is the background, and tapping it picks one (again).
        ChoiceRow(
            stringResource(R.string.background_picture),
            selected = name != null && BuiltInWallpaper.of(name) == null,
            detail = stringResource(R.string.background_pick),
            role = Role.Button,
            end = {
                Icon(
                    painterResource(R.drawable.ic_image), contentDescription = null,
                    tint = palette.onSurfaceMuted.toColor(), modifier = Modifier.size(24.dp),
                )
            },
        ) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    }
    when (backdrop) {
        is Backdrop.Missing -> Body(stringResource(R.string.background_missing))
        else -> if (name != null && appearance == Appearance.HIGH_CONTRAST) {
            Body(stringResource(R.string.background_high_contrast), muted = true)
        }
    }
    problem?.let {
        Body(stringResource(R.string.background_failed))
        if (it.isNotBlank()) DetailsStep(it)
    }
}

private fun builtInLabel(w: BuiltInWallpaper): Int = when (w) {
    BuiltInWallpaper.DUSK -> R.string.background_dusk
    BuiltInWallpaper.GRID -> R.string.background_grid
    BuiltInWallpaper.CONTOURS -> R.string.background_contours
}
