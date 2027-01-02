// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.identity.IdentityDocuments
import dev.quantumbagel.autobahn.car.identity.IdentityMaterial
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.IdentityVault
import dev.quantumbagel.autobahn.car.identity.ImportOutcome
import dev.quantumbagel.autobahn.link.secure.IdentityProblem
import dev.quantumbagel.autobahn.onboarding.CertificateNote
import dev.quantumbagel.autobahn.onboarding.CertificateWords
import dev.quantumbagel.autobahn.onboarding.SetupTags
import dev.quantumbagel.autobahn.settings.Note
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which way of importing the person picked. */
private enum class ImportWay { PKCS12, PEM }

/**
 * The certificate a car connection needs: one row with its state and until when it is valid, and under it the ways to get
 * or replace one and a quiet Remove. A certificate that is ready keeps all of that folded. A warning about it does not fold
 * away, and without a usable one all of it is open. Emits its rows into the caller's column.
 *
 * [choosing] is true while the person picks one to import. A page that offers that elsewhere sets it, and this comes into sight.
 * [accepted] is true only while the connected car is using the stored certificate.
 */
@Composable
fun CertificateSetup(container: AppContainer, choosing: MutableState<Boolean> = remember { mutableStateOf(false) }, accepted: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vault by produceState<IdentityVault?>(null) { value = withContext(Dispatchers.IO) { container.identityVault } }
    val v = vault
    if (v == null) {
        Note(stringResource(R.string.car_identity_loading))
        return
    }
    val status by v.status.collectAsState()
    var note by remember { mutableStateOf<CertificateNote?>(null) }
    var busy by remember { mutableStateOf(false) }
    var importing by choosing
    var way by remember { mutableStateOf<ImportWay?>(null) }
    // Null until the person opens or closes it: then the state decides.
    var opened by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var pkcs12 by remember { mutableStateOf<Uri?>(null) }
    // The PKCS#12 passphrase. `remember`, never `rememberSaveable`: it is not put in saved instance
    // state. It never becomes a `String` in this code: it is copied out of the field's buffer into a `CharArray` for
    // `:car` (which wipes it), and the field and its undo history are cleared at once, and again when the page goes.
    // The practical limit, stated plainly: Compose's text field keeps the characters in its own buffers and hands them to
    // the keyboard through the platform's input connection, which makes `String`s in this process (and the keyboard's);
    // clearing drops those references but cannot zero them, so they stay on the heap until collected.
    val passphrase = remember { TextFieldState() }
    DisposableEffect(passphrase) { onDispose { passphrase.wipe() } }
    var certs by remember { mutableStateOf<Uri?>(null) }
    var key by remember { mutableStateOf<Uri?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmCreate by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(R.string.certificate_importing) }
    val resolver = context.contentResolver
    val pickPkcs12 = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pkcs12 = it ?: pkcs12 }
    val pickCerts = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { certs = it ?: certs }
    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { key = it ?: key }

    /** Forgets the chosen files and the typed password. */
    fun clearChoices() {
        pkcs12 = null
        certs = null
        key = null
        passphrase.wipe()
    }

    /** Imports what [read] gives; [wipe] runs after the attempt, whatever its outcome. */
    fun run(wipe: () -> Unit = {}, read: () -> IdentityMaterial) {
        busy = true
        working = R.string.certificate_importing
        note = null
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    v.import(read())
                } catch (_: java.io.IOException) {
                    null
                } finally {
                    wipe()
                }
            }
            val result = outcome?.let(CertificateWords::imported) ?: CertificateWords.unreadableFile
            note = result
            busy = false
            // After a mistyped password only that is typed again; the file stays chosen.
            if (keepsFile(outcome)) passphrase.wipe() else clearChoices()
            if (result.ok) {
                importing = false
                way = null
                opened = null
            }
        }
    }

    fun cancelImport() {
        importing = false
        way = null
        clearChoices()
    }

    fun create() {
        busy = true
        working = R.string.certificate_own_creating
        note = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { CertificateWords.created(v.create()) }
            note = result
            busy = false
            if (result.ok) opened = null
        }
    }

    val replacing = status !is IdentityStatus.None
    val ready = status is IdentityStatus.Ready
    val open = importing || opened ?: (busy || !ready)
    val place = remember { BringIntoViewRequester() }
    LaunchedEffect(importing) { if (importing) place.bringIntoView() }
    Paper(Modifier.bringIntoViewRequester(place)) {
        CertificateRow(status, open, accepted) {
            opened = it
            // What was typed or chosen does not wait out of sight.
            if (!it && !busy) cancelImport()
        }
        note?.let { CertificateNoteLine(it) }
        if (open) Folded {
            if (importing && !busy) BackHandler { cancelImport() }
            if (!ready) Body(stringResource(R.string.car_certificate_lead))
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = Dash.TARGET)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Note(stringResource(working), Modifier.padding(start = Dash.space3))
                }
            } else if (!importing) {
                val label = stringResource(if (ready) R.string.certificate_import_another else R.string.certificate_import)
                val start = {
                    importing = true
                    note = null
                }
                val tagged = Modifier.fillMaxWidth().testTag(SetupTags.CERTIFICATE_IMPORT)
                // A certificate that works needs no main action here.
                if (!ready) PrimaryButton(label, start, tagged, icon = R.drawable.ic_key)
                else SecondaryButton(label, start, tagged, icon = R.drawable.ic_key)
                SecondaryButton(
                    stringResource(R.string.certificate_own_create), { confirmCreate = true },
                    Modifier.fillMaxWidth().testTag(SetupTags.CERTIFICATE_CREATE),
                )
                Note(stringResource(R.string.certificate_own_limits))
            } else {
                ImportChoices(
                    way = way,
                    pkcs12Chosen = pkcs12 != null,
                    certsChosen = certs != null,
                    keyChosen = key != null,
                    replacing = replacing,
                    passphrase = passphrase,
                    onPkcs12 = {
                        way = ImportWay.PKCS12
                        certs = null
                        key = null
                        pickPkcs12.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*"))
                    },
                    onPem = {
                        way = ImportWay.PEM
                        pkcs12 = null
                        passphrase.wipe()
                    },
                    onPickCerts = { pickCerts.launch(arrayOf("application/x-pem-file", "text/plain", "*/*")) },
                    onPickKey = { pickKey.launch(arrayOf("application/x-pem-file", "text/plain", "*/*")) },
                    onImport = {
                        when (way) {
                            ImportWay.PKCS12 -> {
                                val uri = pkcs12
                                if (uri != null) {
                                    val pass = passphrase.toCharArray()
                                    passphrase.wipe()
                                    run(wipe = { pass.fill('\u0000') }) { IdentityDocuments.pkcs12(resolver, uri, pass) }
                                }
                            }

                            ImportWay.PEM -> {
                                val c = certs
                                val k = key
                                if (c != null && k != null) run { IdentityDocuments.pem(resolver, c, k) }
                            }

                            null -> Unit
                        }
                    },
                    onCancel = ::cancelImport,
                )
            }
            Note(stringResource(R.string.certificate_kept))

            if (replacing && !busy) {
                SecondaryButton(stringResource(R.string.car_identity_remove), { confirmRemove = true }, Modifier.fillMaxWidth())
            }
        }
    }
    if (confirmCreate) {
        Question(
            stringResource(R.string.certificate_own_title),
            confirm = stringResource(if (replacing) R.string.certificate_own_replace else R.string.certificate_own_confirm),
            dismiss = stringResource(R.string.action_cancel),
            onConfirm = {
                confirmCreate = false
                create()
            },
            onDismiss = { confirmCreate = false },
        ) {
            QuestionText(stringResource(R.string.certificate_own_warning))
            CertificateWords.replacedByOwn(status)?.let {
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = LocalPalette.current.warning.toColor())
            }
        }
    }
    if (confirmRemove) {
        Question(
            stringResource(R.string.car_identity_remove_title), stringResource(R.string.car_identity_remove_body),
            confirm = stringResource(R.string.car_identity_remove_confirm), dismiss = stringResource(R.string.action_cancel),
            onConfirm = {
                confirmRemove = false
                scope.launch {
                    val r = withContext(Dispatchers.IO) { v.remove() }
                    note = CertificateWords.removed(r)
                }
            },
            onDismiss = { confirmRemove = false }, deletes = true,
        )
    }
}

/** Whether the chosen file is worth keeping after [outcome]: only its password was wrong. */
internal fun keepsFile(outcome: ImportOutcome?): Boolean =
    (outcome as? ImportOutcome.Rejected)?.problem == IdentityProblem.WrongPassphrase

/** The two ways to import, named for people, and what each needs next. */
@Composable
private fun ImportChoices(
    way: ImportWay?,
    pkcs12Chosen: Boolean,
    certsChosen: Boolean,
    keyChosen: Boolean,
    replacing: Boolean,
    passphrase: TextFieldState,
    onPkcs12: () -> Unit,
    onPem: () -> Unit,
    onPickCerts: () -> Unit,
    onPickKey: () -> Unit,
    onImport: () -> Unit,
    onCancel: () -> Unit,
) {
    val action = stringResource(if (replacing) R.string.car_identity_replace else R.string.car_identity_import)
    ListRow(
        title = stringResource(R.string.certificate_way_p12),
        detail = stringResource(if (way == ImportWay.PKCS12 && pkcs12Chosen) R.string.certificate_file_chosen else R.string.certificate_way_p12_detail),
        icon = R.drawable.ic_key,
        selected = way == ImportWay.PKCS12 && pkcs12Chosen,
        onClick = onPkcs12,
        modifier = Modifier.testTag(SetupTags.CERTIFICATE_P12),
    )
    if (way == ImportWay.PKCS12 && pkcs12Chosen) {
        OutlinedSecureTextField(
            state = passphrase,
            label = { Text(stringResource(R.string.car_identity_passphrase)) },
            textObfuscationMode = TextObfuscationMode.Hidden,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        PrimaryButton(action, onImport, Modifier.fillMaxWidth())
    }
    ListRow(
        title = stringResource(R.string.certificate_way_pem),
        detail = stringResource(R.string.certificate_way_pem_detail),
        icon = R.drawable.ic_key,
        selected = way == ImportWay.PEM,
        onClick = onPem,
        modifier = Modifier.testTag(SetupTags.CERTIFICATE_PEM),
    )
    if (way == ImportWay.PEM) {
        FileRow(R.string.certificate_file_certificate, certsChosen, onPickCerts)
        FileRow(R.string.certificate_file_key, keyChosen, onPickKey)
        if (certsChosen && keyChosen) PrimaryButton(action, onImport, Modifier.fillMaxWidth())
    }
    if (replacing) Note(stringResource(R.string.certificate_replace_note))
    SecondaryButton(stringResource(R.string.action_cancel), onCancel, Modifier.fillMaxWidth())
}

/** One of the two files a PEM import needs. */
@Composable
private fun FileRow(@StringRes title: Int, chosen: Boolean, onPick: () -> Unit) {
    ListRow(
        title = stringResource(title),
        detail = stringResource(if (chosen) R.string.certificate_file_change else R.string.certificate_file_choose),
        selected = chosen,
        onClick = onPick,
    )
}

/** The certificate, until when it is valid and its state in a word, which opens the rest. A warning stands below it whether open or not. */
@Composable
private fun CertificateRow(status: IdentityStatus, open: Boolean, accepted: Boolean, onOpen: (Boolean) -> Unit) {
    val line = CertificateWords.line(status)
    val palette = LocalPalette.current
    val calm = status is IdentityStatus.Ready && !status.expiringSoon
    val until = CertificateWords.validUntil(status)?.let { stringResource(R.string.certificate_valid_until, it) }
    val title = when {
        !calm -> R.string.car_identity_title
        accepted -> R.string.car_certificate_accepted
        else -> line.state
    }
    FoldRow(stringResource(title), open, onOpen, detail = until, icon = R.drawable.ic_key, state = if (calm) null else {
        { Text(stringResource(line.state), style = MaterialTheme.typography.titleSmall, color = palette.warning.toColor()) }
    })
    if ((status as? IdentityStatus.Ready)?.metadata?.madeHere == true) {
        Body(stringResource(R.string.certificate_own_ready), Modifier.padding(horizontal = Dash.space4, vertical = Dash.space2))
    }
    if (calm) return
    val plural = line.detailPlural
    val warning = if (plural != null && line.count > 0) pluralStringResource(plural, line.count, line.count)
    else line.detail?.let { stringResource(it) }
    warning?.let { Body(it, Modifier.padding(horizontal = Dash.space4, vertical = Dash.space2)) }
}

@Composable
private fun CertificateNoteLine(note: CertificateNote) {
    val palette = LocalPalette.current
    Text(
        stringResource(note.text),
        style = MaterialTheme.typography.bodyLarge,
        color = (if (note.ok) palette.onSurface else palette.warning).toColor(),
        modifier = Modifier.padding(horizontal = Dash.space4, vertical = Dash.space2).semantics { liveRegion = LiveRegionMode.Polite },
    )
}
