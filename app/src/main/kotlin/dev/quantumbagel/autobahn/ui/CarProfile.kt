// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.prefs.CarProfileStore
import dev.quantumbagel.autobahn.prefs.SavedCarProfile
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class CarProfile(val key: String?, val saved: SavedCarProfile? = null) {
    val ready = saved != null
    val name = saved?.name
    val photo = saved?.photo?.bitmap?.asImageBitmap()
}

@Composable
internal fun rememberCarProfile(context: Context, carKey: String?): CarProfile {
    // Don't show the previous car, even for a frame while reading this one.
    var profile by remember(carKey) { mutableStateOf(CarProfile(carKey)) }
    LaunchedEffect(carKey) {
        if (!carKey.isNullOrBlank()) CarProfileStore.changes.collect {
            val saved = withContext(Dispatchers.IO) { CarProfileStore.read(context, carKey) }
            profile = CarProfile(carKey, saved)
        }
    }
    return profile
}

@Composable
internal fun CarProfileEditor(
    profile: CarProfile,
    autoName: String,
    onDismiss: () -> Unit,
    dashboard: @Composable () -> Unit = {},
) {
    val carKey = profile.key ?: return
    val original = profile.saved ?: return
    key(carKey) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var name by rememberSaveable { mutableStateOf(original.name ?: autoName) }
        var photo by remember { mutableStateOf(original.photo) }
        var error by remember { mutableStateOf<Int?>(null) }
        var loading by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
            if (uri != null) {
                loading = true
                error = null
                scope.launch {
                    val selected = withContext(Dispatchers.IO) { CarProfileStore.importPhoto(context.contentResolver, uri) }
                    if (selected == null) error = R.string.car_profile_photo_error else photo = selected
                    loading = false
                }
            }
        }
        fun choose() {
            try {
                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
            } catch (_: ActivityNotFoundException) {
                error = R.string.car_profile_photo_error
            } catch (_: SecurityException) {
                error = R.string.car_profile_photo_error
            }
        }
        fun save() {
            if (saving || loading || name.isBlank()) return
            saving = true
            val draft = SavedCarProfile(name.trim().takeUnless { it == autoName.trim() }, photo)
            scope.launch {
                if (withContext(Dispatchers.IO) { CarProfileStore.save(context, carKey, draft) }) {
                    onDismiss()
                } else {
                    error = R.string.car_profile_save_error
                    saving = false
                }
            }
        }

        Dialog(onDismissRequest = { if (!saving) onDismiss() }) {
            val title = stringResource(R.string.car_profile_edit)
            val palette = LocalPalette.current
            CompositionLocalProvider(LocalOnPaper provides true) {
                Column(
                    Modifier.widthIn(max = 440.dp).fillMaxWidth().clip(Dash.panel).background(palette.surface.toColor())
                        .edged(Dash.panel).semantics { paneTitle = title }.verticalScroll(rememberScrollState()).padding(Dash.space4),
                    verticalArrangement = Arrangement.spacedBy(Dash.space3),
                ) {
                    Text(title, Modifier.semantics { heading() }, palette.onSurface.toColor(), style = MaterialTheme.typography.titleLarge)
                    val preview = photo
                    if (preview == null) dashboard() else Image(
                        remember(preview) { preview.bitmap.asImageBitmap() }, contentDescription = null,
                        modifier = Modifier.fillMaxWidth().aspectRatio(2f).clip(Dash.group), contentScale = ContentScale.Crop,
                    )
                    SecondaryButton(
                        stringResource(if (preview == null) R.string.car_profile_add else R.string.car_profile_change),
                        { choose() }, Modifier.fillMaxWidth(), enabled = !loading && !saving,
                    )
                    if (preview != null) SecondaryButton(
                        stringResource(R.string.car_profile_remove), { photo = null; error = null },
                        Modifier.fillMaxWidth(), enabled = !loading && !saving,
                    )
                    Field(
                        name, { if (it.length <= 32 || it.length < name.length) name = it }, stringResource(R.string.car_profile_name),
                        note = stringResource(R.string.car_profile_note), enabled = !saving,
                    )
                    error?.let {
                        Body(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                        SecondaryButton(stringResource(R.string.action_cancel), onDismiss, Modifier.weight(1f), enabled = !saving)
                        PrimaryButton(
                            stringResource(R.string.car_profile_save), { save() }, Modifier.weight(1f),
                            enabled = !loading && !saving && name.isNotBlank(),
                        )
                    }
                }
            }
        }
    }
}
