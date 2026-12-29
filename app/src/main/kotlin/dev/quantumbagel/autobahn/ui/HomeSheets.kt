// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.changedFrom
import dev.quantumbagel.autobahn.core.screen.StarterCapabilities
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.core.screen.formatDp
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.guest.Guest
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.home.ArrangeTarget
import dev.quantumbagel.autobahn.home.Arranging
import dev.quantumbagel.autobahn.home.DriveStatus
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.home.hasLayoutNamed
import dev.quantumbagel.autobahn.panes.AppPicker
import dev.quantumbagel.autobahn.places.CarDestination
import dev.quantumbagel.autobahn.render.DashboardImages
import dev.quantumbagel.autobahn.render.RenderModelMapper
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LARGE_TEXT_FROM
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.tiles.TileRenderers
import dev.quantumbagel.autobahn.windows.ModeState


/** What the sheets need from their host besides Home's state: pictures, geometry and what this device can do. */
class SheetEnvironment(
    val registry: TileRegistry,
    val tiles: TileRenderers,
    val images: DashboardImages = DashboardImages.NONE,
    val solver: LayoutSolver = LayoutSolver(),
    /** The display the sheet's host draws the dashboard on, for the small layout drawings. */
    val profile: DisplayProfile,
    /** What starter layouts make sense here; null while it is not known yet (none are offered then). */
    val starters: StarterCapabilities? = null,
    /** True in builds with developer tools: the test counter is offered, marked as such. */
    val developer: Boolean = false,
    /** Hands the saved layout of that name to Android's share sheet. Null on the car display. */
    val share: ((String) -> Unit)? = null,
    /** The Places tile's service, for destination entry. */
    val places: dev.quantumbagel.autobahn.places.PlacesService? = null,
    /** Saying something into a field, on the car display. */
    val dictation: (() -> dev.quantumbagel.autobahn.banners.Dictation)? = null,
)


/** The icon that stands for a tile, in pickers and layout drawings. */
@DrawableRes
fun tileIcon(tileId: String): Int = when (tileId) {
    BuiltInTiles.CLOCK -> R.drawable.ic_clock
    BuiltInTiles.MEDIA -> R.drawable.ic_music
    BuiltInTiles.PLACES -> R.drawable.ic_navigation
    BuiltInTiles.VEHICLE -> R.drawable.ic_speed
    BuiltInTiles.TRIP -> R.drawable.ic_trip
    BuiltInTiles.COUNTER -> R.drawable.ic_counter
    // A tile from an extension: the shell knows nothing about it, so it gets the plain mark.
    else -> R.drawable.ic_window
}

/**
 * Whichever sheet [HomeUiState.sheet] names. [onCar] is the car display: no Settings entry there, and text is typed on
 * [CarKeyboard], because Android's keyboard cannot appear on it.
 */
@Composable
fun HomeSheet(
    ui: HomeUiState,
    env: SheetEnvironment,
    onIntent: (HomeIntent) -> Unit,
    onOpenSettings: () -> Unit,
    onCar: Boolean = false,
    /** App windows mode, for the picker's Apps list; [onOpenAppWindows] shows its page (the phone only). */
    appWindows: ModeState = ModeState.Off,
    onOpenAppWindows: () -> Unit = {},
) {
    val close = { onIntent(ShellIntent.CloseSheet) }
    val back = { onIntent(ShellIntent.Back) }
    val up = back.takeIf { ui.sheetParents.isNotEmpty() }
    // Remember the scroll position of the page underneath a child, but not past Close or Home. Until its picture is
    // gone, a closed page can still be opened again as it is on screen.
    val sheet = ui.sheetFor(onCar)
    if (sheet == null && LocalSheetExit.current?.sheet == null) return
    val pages = rememberSaveableStateHolder()
    if (sheet == null) return
    when (sheet) {
        Sheet.HomeMenu, is Sheet.PlaceApp -> AppPlacementHost(
            ui, env, sheet as? Sheet.PlaceApp, appsPlacement(onCar), appWindows is ModeState.On, onIntent,
        ) { placement, drag ->
            pages.SaveableStateProvider("apps") {
                HomePanel(ui, env, onIntent, close, onCar, appWindows, onOpenSettings, placement, drag)
            }
        }
        Sheet.RecentApps -> pages.SaveableStateProvider("recent") {
            LocalWorkspace.current?.takeIf { it.tasksEnabled }?.TaskSwitcher(env.images, close, up)
        }
        is Sheet.WindowOptions -> AppOptions(sheet.app, ui, env, appWindows, onIntent, close, up)
        Sheet.EditTools -> SheetFrame(stringResource(R.string.edit_tools), close) {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                ListRow(stringResource(R.string.edit_add_window), icon = R.drawable.ic_add, onClick = {
                    onIntent(EditIntent.AddWindow)
                })
                ListRow(stringResource(R.string.edit_pin), icon = R.drawable.ic_pin, onClick = {
                    onIntent(ShellIntent.OpenSheet(Sheet.PinPicker))
                })
                ListRow(stringResource(R.string.edit_layouts), icon = R.drawable.ic_layout, onClick = {
                    onIntent(ShellIntent.OpenSheet(Sheet.Screens))
                })
                if (!onCar) ListRow(stringResource(R.string.edit_for), icon = R.drawable.ic_car, onClick = {
                    onIntent(ShellIntent.OpenSheet(Sheet.EditingFor))
                })
                if (ui.minimized != null) RestoreWindow(ui, env, onIntent)
            }
        }

        Sheet.AssistantOff -> SheetFrame(stringResource(R.string.talk_off_sheet_title), close, onBack = up) {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
                Body(stringResource(if (onCar) R.string.menu_settings_on_phone else R.string.talk_off_sheet_body))
                Body(stringResource(R.string.talk_off_sheet_mic), muted = true)
                PrimaryButton(stringResource(R.string.action_ok), close, Modifier.fillMaxWidth())
            }
        }

        is Sheet.ContentPicker -> pages.SaveableStateProvider("picker:${sheet.pane}") {
            ContentPicker(ui, sheet.pane, env, onIntent, close, up, appWindows is ModeState.On)
        }

        is Sheet.PickerApps -> pages.SaveableStateProvider("picker-apps:${sheet.pane}") {
            PickerApps(
                ui, sheet.pane, env, onIntent, close, up, appWindows is ModeState.On,
                onOpenAppWindows = if (onCar) null else ({ close(); onOpenAppWindows() }),
            )
        }

        is Sheet.TileSettings -> {
            val current = ui.document?.layout?.content(sheet.pane)
            val existing = current as? PaneContent.Tile
            val tile = when {
                current == null -> null
                sheet.tileId == null || sheet.tileId == existing?.tileId -> existing
                else -> PaneContent.Tile(sheet.tileId)
            }
            if (tile == null) LaunchedEffect(sheet) { close() }
            else TileSettings(sheet.pane, tile, env, onIntent, close, onBack = up)
        }

        // Overview scrolls by itself: it sizes the pictures to the height there is.
        Sheet.Screens -> SheetFrame(
            stringResource(R.string.launcher_overview), close, onBack = up,
            scrollContent = false, placement = SheetPlacement.OVERVIEW,
        ) {
            pages.SaveableStateProvider("overview") {
                Overview(
                    ui, env, onIntent,
                    textEntry = ScreensTyping.allowed(ui.drive),
                    typingBlocked = ScreensTyping.blockedBecause(ui.drive),
                    // The layout is behind this sheet: get out of its way, also when the switch is refused with a notice.
                    onSwitched = close,
                )
            }
        }

        is Sheet.RenameLayout -> CarNameSheet(
            stringResource(R.string.screens_rename_title, sheet.from), sheet.from,
            stringResource(R.string.screens_rename_confirm), close, up,
        ) { to ->
            onIntent(EditIntent.RenameScreen(sheet.from, to))
            back()
        }

        Sheet.SaveAs -> if (onCar) {
            val name = automaticName(ui, env)
            CarNameSheet(
                stringResource(R.string.save_as_title), name, stringResource(R.string.action_save), close, up, ui.namedScreens,
            ) {
                onIntent(EditIntent.SaveAs(it))
            }
        } else {
            SaveAsSheet(automaticName(ui, env), ui.namedScreens, onIntent, close, up)
        }

        Sheet.Destination -> env.places?.let { places ->
            val dictation = env.dictation?.takeIf { onCar }?.let { remember { it() } }
            if (dictation != null) SheetFrame(
                stringResource(R.string.places_entry_title), close, scrollContent = false, placement = SheetPlacement.OVERVIEW,
            ) {
                CarDestination(places, dictation, onDone = close)
            } else SheetFrame(stringResource(R.string.places_entry_title), close) {
                dev.quantumbagel.autobahn.places.DestinationSheetContent(places, onDone = close)
            }
        }

        Sheet.PinPicker -> pages.SaveableStateProvider("pins") { PinPicker(ui, env, onIntent, close, up) }


        is Sheet.OpenOnPhone -> SheetFrame(stringResource(R.string.open_on_phone_title, sheet.label), close, onBack = up) {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
                Body(stringResource(R.string.open_on_phone_detail), muted = true)
                PrimaryButton(
                    stringResource(R.string.open_on_phone_confirm),
                    { onIntent(ShellIntent.LaunchOnPhone(sheet.packageName, sheet.label)) },
                    Modifier.fillMaxWidth(),
                    icon = R.drawable.ic_phone,
                )
                SecondaryButton(stringResource(R.string.action_cancel), back, Modifier.fillMaxWidth())
            }
        }

        Sheet.EditingFor -> SheetFrame(stringResource(R.string.editing_for_title), close, onBack = up) {
            EditingFor(ui.arranging, onIntent)
        }
    }
}

/** Use the launcher's current labels, not a saved shortcut that may have gone stale. */
internal fun launcherOrder(apps: List<LaunchableApp>, pins: List<String>): List<LaunchableApp> {
    val remaining = apps.associateByTo(linkedMapOf()) { it.packageName }
    return pins.mapNotNull(remaining::remove) + remaining.values
}

/** Search is optional typing, even on a build where the other Home controls remain available while driving. */
internal fun canSearchApps(count: Int, onCar: Boolean, drive: DriveStatus): Boolean =
    count >= 16 && !onCar && !drive.restricted && ScreensTyping.allowed(drive)

/** Resolve collisions against the whole library so filtering or pinning never changes an app's identity. */
internal fun duplicateAppHints(apps: List<LaunchableApp>): Map<String, String> = buildMap {
    apps.groupBy { it.label.trim().lowercase() }.values.filter { it.size > 1 }.forEach { group ->
        val endings = group.groupingBy { it.packageName.substringAfterLast('.') }.eachCount()
        for (app in group) {
            val last = app.packageName.substringAfterLast('.')
            put(app.packageName, if (endings[last] == 1) last else app.packageName)
        }
    }
}

internal fun matchingApps(apps: List<LaunchableApp>, input: String): List<LaunchableApp> {
    val query = input.trim()
    if (query.isEmpty()) return apps
    return apps.filter { it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true) }
}

/** A saved window or a recent task is not evidence that the app has actually appeared on this display. */
internal fun HomeUiState.runningPackages(guest: Guest?): Set<String> = buildSet {
    if (!appWindowsOn || drive.homeRestricted) return@buildSet
    for ((pane, slot) in appPanes) {
        if (slot.state != PaneState.INTERACTIVE || runsElsewhere(pane, sheetOnCar)) continue
        val app = document?.layout?.content(pane) as? PaneContent.App ?: continue
        if (app.mode == HostingMode.EMBEDDED && app.packageName == slot.content.packageName) add(app.packageName)
    }
    if (guest != null && appsOnCar == sheetOnCar &&
        (guest.stage == Stage.LIVE || guest.stage == Stage.HIDDEN || guest.stage == Stage.COVERED)
    ) add(guest.packageName)
}

/** Use the actual window, not the device class: a tablet in split screen can be phone-sized. */
internal fun launcherPlacement(width: Dp, height: Dp, onCar: Boolean): SheetPlacement =
    if (!onCar && minOf(width, height) >= 600.dp) SheetPlacement.TABLET_APPS else SheetPlacement.APPS

@Composable
private fun appsPlacement(onCar: Boolean): SheetPlacement {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { launcherPlacement(size.width.toDp(), size.height.toDp(), onCar) }
}

private val tabletCell = 124.dp

/** Leave at least four app columns beside the actions, or move them above the grid. */
internal fun launcherSideWidth(width: Dp, height: Dp, text: Float): Dp? {
    val scale = text.coerceAtLeast(1f)
    val side = 216.dp * scale
    val fourApps = tabletCell * 4 * scale + Dash.space3 * 3
    return side.takeIf { width >= side + Dash.space6 + fourApps && height >= 288.dp * scale }
}

/** Keep the library actions in reach while scrolling, unless that would crowd out the apps. */
@Composable
private fun HomePanel(
    ui: HomeUiState,
    env: SheetEnvironment,
    onIntent: (HomeIntent) -> Unit,
    close: () -> Unit,
    onCar: Boolean,
    appWindows: ModeState,
    onOpenSettings: () -> Unit,
    placement: SheetPlacement,
    drag: LauncherDrag?,
) {
    val tablet = placement == SheetPlacement.TABLET_APPS
    val frame = LocalWorkspace.current
    val talkEnabled = frame?.talkEnabled == true
    // The next app tapped shows its options. The way there without a hold, in the same place for every app.
    var choosing by remember { mutableStateOf(false) }
    val talk = { onIntent(SurfaceIntent.RailTapped(RailItem.Talk)) }
    val overview = { onIntent(ShellIntent.OpenSheet(Sheet.Screens)) }
    val settings = { close(); onOpenSettings() }
    SheetFrame(
        stringResource(R.string.menu_apps), close, scrollContent = false, placement = placement, returns = true,
    ) {
        val pins = ui.document?.rail?.shortcuts.orEmpty()
        val apps = if (ui.drive.homeRestricted) null else remember(ui.pinCandidates, pins) {
            ui.pinCandidates?.let { launcherOrder(it, pins.map { pin -> pin.packageName }) }
        }
        // While driving is restricted this sheet opens no windows, so it offers none back either. Overview does.
        val restore: (@Composable () -> Unit)? =
            if (ui.minimized == null || ui.drive.homeRestricted) null else ({ RestoreWindow(ui, env, onIntent) })
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val text = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val side = if (tablet) launcherSideWidth(maxWidth, maxHeight, text) else null
            val stack = !onCar && maxWidth < 400.dp * text
            val narrow = !onCar && maxWidth < 248.dp * text
            val offersOptions = frame != null && !apps.isNullOrEmpty()
            // A phone's row of actions has no room for a fourth, so there it stands above the apps.
            val optionsAbove = offersOptions && side == null && !narrow && !onCar && maxWidth < 520.dp * text
            val optionsIcon = if (choosing) R.drawable.ic_close else R.drawable.ic_more
            val optionsTitle = if (choosing) R.string.action_cancel else R.string.app_options
            val toggleOptions = { choosing = !choosing }
            val message = when {
                ui.drive.homeRestricted -> ui.drive.summary.takeIf { it.isNotBlank() }
                apps == null -> stringResource(R.string.menu_apps_loading)
                apps.isEmpty() -> stringResource(R.string.menu_apps_none)
                choosing -> stringResource(R.string.app_options_choose)
                drag != null -> stringResource(R.string.launcher_drag_hint)
                appWindows is ModeState.On -> null
                onCar -> stringResource(R.string.menu_apps_windows_off_car)
                else -> stringResource(R.string.menu_apps_windows_off)
            }
            val open = { app: LaunchableApp ->
                val intent = ShellIntent.OpenApp(app.packageName, app.label)
                when {
                    choosing && frame != null -> {
                        choosing = false
                        frame.workspace.showOptions(app, frame.dispatch)
                    }
                    // The car runs the apps: the way this one opens by itself isn't there, choosing its window is.
                    !onCar && ui.appsOnCar && frame != null -> frame.dispatch(intent)
                    else -> onIntent(intent)
                }
            }
            val settingsLabel = stringResource(R.string.menu_settings)
            val actions: @Composable () -> Unit = {
                if (side != null || narrow) {
                    Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                        ListRow(
                            stringResource(R.string.launcher_overview),
                            detail = if (side != null) stringResource(R.string.launcher_layouts_windows) else null,
                            icon = R.drawable.ic_layout, onClick = overview,
                        )
                        if (talkEnabled) ListRow(stringResource(R.string.rail_talk), icon = R.drawable.ic_talk, onClick = talk)
                        ListRow(
                            stringResource(R.string.settings_title), icon = R.drawable.ic_settings, onClick = settings,
                            modifier = Modifier.semantics { contentDescription = settingsLabel },
                        )
                        if (offersOptions) ListRow(stringResource(optionsTitle), icon = optionsIcon, onClick = toggleOptions)
                    }
                } else ActionRow {
                    if (talkEnabled) LauncherAction(
                        R.drawable.ic_talk, R.string.rail_talk, Modifier.weight(1f), stack = stack, action = talk,
                    )
                    LauncherAction(
                        R.drawable.ic_layout, R.string.launcher_overview, Modifier.weight(LONGER_LABEL),
                        stack = stack, action = overview,
                    )
                    if (!onCar) LauncherAction(
                        R.drawable.ic_settings, R.string.settings_title, Modifier.weight(LONGER_LABEL),
                        description = settingsLabel, stack = stack, action = settings,
                    )
                    if (offersOptions && !optionsAbove) LauncherAction(
                        optionsIcon, optionsTitle, Modifier.weight(LONGER_LABEL), stack = stack, action = toggleOptions,
                    )
                }
            }
            val searchRoom = if (canSearchApps(apps.orEmpty().size, onCar, ui.drive)) 72.dp else 0.dp
            val fixed = !narrow && maxHeight >= targetSize() * 2 + 64.dp * text + searchRoom
            // Keep the grid and its text field at one composition site as the IME changes the available height.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space6)) {
                if (side != null) Box(Modifier.width(side)) { actions() }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                    if (side == null && fixed) actions()
                    AppGrid(
                        ui, apps.orEmpty(), env.images, message, listOfNotNull(actions.takeIf { side == null && !fixed }, restore),
                        tablet, drag = drag.takeUnless { choosing }, choosing = choosing,
                        aside = if (!optionsAbove) null else ({
                            SecondaryButton(stringResource(optionsTitle), toggleOptions, icon = optionsIcon)
                        }),
                        onOpen = open,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(Dash.space2),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Give Overview and Settings more room than Talk on a narrow phone. */
private const val LONGER_LABEL = 1.4f

/** From this text size on, an action's name goes under its icon instead of beside it. */
internal const val STACK_LABELS_ABOVE = LARGE_TEXT_FROM

/** An icon with its name. [description] is for a name shortened to fit, and says it in full. */
@Composable
internal fun LauncherAction(
    @DrawableRes icon: Int, @StringRes title: Int, modifier: Modifier, description: String? = null,
    inset: Dp = Dash.space2, stack: Boolean = false, action: () -> Unit,
) {
    val ink = LocalPalette.current.onSurface.toColor()
    val button = modifier.fillMaxHeight().heightIn(min = targetSize()).clip(Dash.control)
        .background(LocalPalette.current.surfaceRaised.toColor()).clickable(role = Role.Button, onClick = action)
        .then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })
        .padding(horizontal = inset, vertical = Dash.space2)
    val label: @Composable () -> Unit = {
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = ink)
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = ink, textAlign = TextAlign.Center)
    }
    if (stack || LocalDensity.current.fontScale > STACK_LABELS_ABOVE) {
        Column(
            button, horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dash.space1, Alignment.CenterVertically),
        ) { label() }
    } else {
        Row(
            button, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dash.space2, Alignment.CenterHorizontally),
        ) { label() }
    }
}

private enum class AppGridMode { LAUNCH, PICK, NEEDS_WINDOWS }

@Composable
private fun AppSearch(query: String, onQuery: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    fun done() {
        if (focused) focus.clearFocus()
        keyboard?.hide()
    }
    // Rail navigation and a change to driving policy can remove this field without an IME action.
    DisposableEffect(keyboard) {
        onDispose { if (focused) keyboard?.hide() }
    }
    OutlinedTextField(
        value = query, onValueChange = { onQuery(it.take(128)) }, singleLine = true,
        label = { Text(stringResource(R.string.launcher_search)) },
        trailingIcon = if (query.isEmpty()) null else ({
            IconAction(R.drawable.ic_close, stringResource(R.string.launcher_clear_search)) {
                onQuery("")
                done()
            }
        }),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done, showKeyboardOnFocus = false),
        keyboardActions = KeyboardActions(onDone = { done() }),
        modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().onFocusChanged {
            if (focused && !it.isFocused) keyboard?.hide()
            focused = it.isFocused
        },
    )
}

/**
 * [top] scrolls with the library. Search results have their own scroll position, never the library's. [aside] stands beside
 * [message]. While [choosing], a tap shows an app's options and the message stays with the search results. [library] is what
 * equal names are told apart in, and [notes] say what a tap does where that is not opening the app.
 */
@Composable
private fun AppGrid(
    ui: HomeUiState, apps: List<LaunchableApp>, images: DashboardImages, message: String?, top: List<@Composable () -> Unit>,
    tablet: Boolean, drag: LauncherDrag? = null, mode: AppGridMode = AppGridMode.LAUNCH, currentPackage: String? = null,
    choosing: Boolean = false, aside: (@Composable () -> Unit)? = null, library: List<LaunchableApp> = apps,
    notes: Map<String, String> = emptyMap(), onOpen: (LaunchableApp) -> Unit,
) {
    val car = LocalDashSurface.current == DashSurface.CAR || ui.sheetOnCar
    val workspace = LocalWorkspace.current
    val guest = workspace?.workspace?.guests?.state?.collectAsState()?.value
    val running = remember(ui, guest) { ui.runningPackages(guest) }
    val runningLabel = stringResource(R.string.launcher_running)
    val picking = mode != AppGridMode.LAUNCH
    val frame = workspace.takeUnless { picking }
    val options = if (frame != null) stringResource(R.string.app_options) else null
    val hints = remember(library) { duplicateAppHints(library) }
    val all = rememberLazyGridState()
    val searchable = canSearchApps(apps.size, car, ui.drive)
    var query by rememberSaveable(searchable) { mutableStateOf("") }
    val results = if (searchable) rememberLazyGridState() else null
    if (results != null) AppSearch(query) {
        query = it
        if (it.isNotBlank()) results.requestScrollToItem(0)
    }
    val filtering = searchable && query.isNotBlank()
    val visible = if (filtering) remember(apps, query) { matchingApps(apps, query) } else apps
    val state = if (filtering && results != null) results else all
    val imeShown = keyboardInsets().getBottom(LocalDensity.current) > 0
    val source = drag?.takeUnless { state.isScrollInProgress || imeShown }
    val text = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val gap = if (tablet) Dash.space3 else Dash.space1
    val cell = when {
        tablet -> tabletCell
        car -> 100.dp
        else -> 88.dp
    }
    val iconSize = when {
        tablet -> 72.dp
        car -> 56.dp
        else -> 48.dp
    }
    val palette = LocalPalette.current
    LazyVerticalGrid(
        columns = if (mode == AppGridMode.NEEDS_WINDOWS) GridCells.Fixed(1) else GridCells.Adaptive(cell * text),
        state = state, modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        if (!filtering) top.forEach { row -> item(span = { GridItemSpan(maxLineSpan) }) { row() } }
        if (filtering && visible.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Body(
                stringResource(R.string.launcher_no_results), muted = true,
                modifier = Modifier.padding(Dash.space3).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if ((!filtering || choosing) && (message != null || aside != null)) item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                Text(
                    message.orEmpty(),
                    Modifier.weight(1f).padding(horizontal = Dash.space1, vertical = Dash.space1)
                        .then(if (choosing) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
                    style = if (car || tablet) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    color = palette.onSurfaceMuted.toColor(),
                )
                aside?.invoke()
            }
        }
        items(visible, key = { it.packageName }) { app ->
            val chosen = app.packageName == currentPackage
            val hint = hints[app.packageName]
            if (mode == AppGridMode.NEEDS_WINDOWS) {
                val info = stringResource(R.string.picker_app_needs)
                AppRow(app, images, if (hint == null) info else "$hint · $info", chosen) { onOpen(app) }
                return@items
            }
            val open = app.packageName in running
            val note = notes[app.packageName]
            val selection = if (chosen) Modifier.background(palette.surfaceRaised.toColor())
                .border(2.dp, palette.accent.toColor(), Dash.control) else Modifier
            Column(
                Modifier.heightIn(min = targetSize() + Dash.space4).clip(Dash.control).then(selection)
                    .launcherDrag(app, source)
                    .combinedClickable(
                        role = Role.Button,
                        onLongClickLabel = options,
                        onLongClick = frame?.let { { it.workspace.showOptions(app, it.dispatch) } },
                        onClickLabel = options.takeIf { choosing },
                        onClick = { onOpen(app) },
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription = if (hint == null) app.label else "${app.label}, ${app.packageName}"
                        if (picking) selected = chosen
                        if (open || note != null) {
                            stateDescription = listOfNotNull(runningLabel.takeIf { open }, note).joinToString(", ")
                        }
                    }
                    .padding(if (tablet) Dash.space2 else Dash.space1),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (tablet) Dash.space2 else Dash.space1),
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    // Opened again on its way out, Apps must not flash initials over the icons still on screen.
                    val ready = if (picking) null else images.readyIcon(app.packageName)
                    AppIcon(app.packageName, app.label, images, iconSize, ready)
                    // A fixed mark keeps the grid still when an app becomes interactive under the launcher.
                    if (open) Box(
                        Modifier.align(Alignment.BottomCenter).offset(y = Dash.space1).size(24.dp, 4.dp)
                            .clip(Dash.control).background(palette.accent.toColor()),
                    )
                    if (chosen) Icon(
                        painterResource(R.drawable.ic_check), null,
                        Modifier.align(Alignment.TopEnd).clip(Dash.control).background(palette.accent.toColor()).size(24.dp),
                        tint = palette.onAccent.toColor(),
                    )
                }
                Text(
                    app.label,
                    style = when {
                        tablet -> MaterialTheme.typography.titleMedium
                        car -> MaterialTheme.typography.titleSmall
                        else -> MaterialTheme.typography.labelMedium
                    },
                    color = palette.onSurface.toColor(),
                    minLines = if (tablet && hint == null && note == null) 2 else 1, textAlign = TextAlign.Center,
                )
                for (line in listOfNotNull(hint, note)) Text(
                    line, Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.labelMedium,
                    color = palette.onSurfaceMuted.toColor(), textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Chevron() {
    Icon(
        painterResource(R.drawable.ic_chevron_right), contentDescription = null,
        tint = LocalPalette.current.onSurfaceMuted.toColor(), modifier = Modifier.size(20.dp),
    )
}

/** The pins, each with the way to take it off, then the apps that can still be pinned. */
@Composable
private fun PinPicker(
    ui: HomeUiState, env: SheetEnvironment, onIntent: (HomeIntent) -> Unit, close: () -> Unit, up: (() -> Unit)?,
) {
    val doc = ui.document
    val shortcuts = doc?.rail?.shortcuts.orEmpty()
    val rail = remember(doc, env) { doc?.let { env.solver.solve(it, env.profile).rail } }
    val room = remember(doc, env) { doc?.let { pinRoom(it, env.solver, env.profile) } ?: PinRoom.FREE }
    val library = ui.pinCandidates.orEmpty()
    val hints = remember(library) { duplicateAppHints(library) }
    val apps = remember(ui.pinCandidates, shortcuts) {
        val pinned = shortcuts.map { it.packageName }.toSet()
        ui.pinCandidates?.filter { it.packageName !in pinned }
    }
    SheetFrame(stringResource(R.string.pin_title), close, onBack = up, scrollContent = false) {
        val most = rail?.pinLimit ?: ScreenLimits.MAX_SHORTCUTS
        val message = when {
            room == PinRoom.FULL -> stringResource(R.string.app_pin_full)
            apps == null -> stringResource(R.string.pin_loading)
            apps.isEmpty() -> stringResource(R.string.pin_none)
            room == PinRoom.HIDDEN -> stringResource(R.string.app_pin_hidden)
            else -> pluralStringResource(R.plurals.pin_detail, most, most)
        }
        val pins: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                // A short rail may not fit every saved pin, including apps no longer installed.
                shortcuts.forEach { shortcut ->
                    val item = RailItem.App(shortcut)
                    val label = RenderModelMapper.railLabel(item)
                    val hidden = rail != null && rail.items.none { it.item.id == item.id }
                    ListRow(
                        title = stringResource(R.string.rail_unpin, label),
                        detail = listOfNotNull(
                            hints[shortcut.packageName], if (hidden) stringResource(R.string.app_pin_not_shown) else null,
                        ).joinToString(" · ").ifEmpty { null },
                        leading = { AppIcon(shortcut.packageName, label, env.images) },
                        onClick = { onIntent(EditIntent.Unpin(item.id)) },
                    )
                }
            }
        }
        AppGrid(
            ui, if (room == PinRoom.FULL) emptyList() else apps.orEmpty(), env.images, message,
            if (shortcuts.isEmpty()) emptyList() else listOf(pins), tablet = false, mode = AppGridMode.PICK, library = library,
        ) { app -> onIntent(EditIntent.Pin(app.packageName, app.label)) }
    }
}

/** One app: its own icon (or its initial until the icon is read, in the same place), its name, what a tap does. */
@Composable
private fun AppRow(
    app: LaunchableApp,
    images: DashboardImages,
    detail: String? = null,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val car = LocalDashSurface.current == DashSurface.CAR
    // Unlike a settings row, an installed app's label can be arbitrarily long and is the only way to tell it apart.
    Row(
        Modifier.fillMaxWidth().heightIn(min = targetSize()).clip(Dash.control).background(palette.surfaceRaised.toColor())
            .clickable(role = Role.Button, onClick = onClick).semantics { this.selected = selected }
            .padding(horizontal = Dash.space4, vertical = Dash.space2),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        AppIcon(app.packageName, app.label, images)
        Column(Modifier.weight(1f)) {
            Text(
                app.label, color = palette.onSurface.toColor(),
                style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            )
            if (detail != null) Body(detail, muted = true)
        }
        if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(24.dp), tint = palette.accent.toColor())
    }
}

/** [ready] is the icon to show from the first frame, if it is known. */
@Composable
internal fun AppIcon(
    packageName: String, label: String, images: DashboardImages, iconSize: Dp? = null, ready: ImageBitmap? = null,
) {
    val palette = LocalPalette.current
    val icon by produceState(ready, packageName) { value = images.appIcon(packageName) }
    val car = LocalDashSurface.current == DashSurface.CAR
    val size = iconSize ?: if (car) 44.dp else 36.dp
    val loaded = icon
    if (loaded != null) {
        Image(loaded, contentDescription = null, modifier = Modifier.size(size))
    } else {
        Box(
            Modifier.size(size).clip(Dash.control).background(palette.surface.toColor()),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label.take(1).uppercase(), style = MaterialTheme.typography.titleMedium,
                color = palette.onSurfaceMuted.toColor(),
            )
        }
    }
}

@Composable
private fun PickerApps(
    ui: HomeUiState,
    pane: PaneId,
    env: SheetEnvironment,
    onIntent: (HomeIntent) -> Unit,
    close: () -> Unit,
    up: (() -> Unit)?,
    appsOn: Boolean,
    onOpenAppWindows: (() -> Unit)?,
) {
    val current = (ui.document?.layout?.content(pane) as? PaneContent.App)?.packageName
    val grid = appsOn && !ui.drive.homeRestricted
    val placement = if (grid) appsPlacement(LocalDashSurface.current == DashSurface.CAR) else SheetPlacement.TASK
    SheetFrame(stringResource(R.string.picker_apps), close, onBack = up, scrollContent = false, placement = placement) {
        if (ui.drive.homeRestricted) {
            Body(ui.drive.summary, muted = true)
            return@SheetFrame
        }
        val apps = remember(ui.pinCandidates, appsOn) {
            ui.pinCandidates?.let { AppPicker.rows(it, appsOn).map { row -> row.app } }
        }
        val message = when {
            apps == null -> stringResource(R.string.pin_loading)
            apps.isEmpty() -> stringResource(R.string.pin_none)
            grid -> stringResource(R.string.picker_app_runs)
            else -> null
        }
        val setup: @Composable () -> Unit = {
            if (onOpenAppWindows != null) {
                ListRow(
                    stringResource(R.string.settings_app_windows),
                    detail = stringResource(R.string.picker_apps_detail_off),
                    icon = R.drawable.ic_window,
                    onClick = onOpenAppWindows,
                    trailing = { Chevron() },
                )
            } else Body(stringResource(R.string.picker_apps_on_phone), muted = true)
        }
        val notes = ui.document?.let { pickElsewhere(it, pane) }.orEmpty().mapValues { (_, there) ->
            stringResource(
                when (there.second) {
                    PickElsewhere.SWAP -> R.string.app_pick_swap
                    PickElsewhere.RESTORE -> R.string.app_restore_window
                    PickElsewhere.FULL -> R.string.pane_fullscreen
                },
            )
        }
        AppGrid(
            // Without App windows the car display has nothing to do for an app, so it lists none.
            ui, if (grid || onOpenAppWindows != null) apps.orEmpty() else emptyList(), env.images, message,
            if (grid) emptyList() else listOf(setup),
            tablet = placement == SheetPlacement.TABLET_APPS, currentPackage = current,
            mode = if (grid) AppGridMode.PICK else AppGridMode.NEEDS_WINDOWS, notes = notes,
        ) { app ->
            if (grid) pickIntents(ui.document, pane, app).forEach(onIntent) else onOpenAppWindows?.invoke()
        }
    }
}

/**
 * What a window can show: apps first when they can run here, then our tiles, each with its icon, then leaving it
 * empty. Every choice goes through the edit pipeline. The test counter is offered only in developer builds, and says
 * what it is for.
 */
@Composable
private fun ContentPicker(
    ui: HomeUiState,
    pane: PaneId,
    env: SheetEnvironment,
    onIntent: (HomeIntent) -> Unit,
    close: () -> Unit,
    up: (() -> Unit)?,
    appsOn: Boolean,
) {
    val current = ui.document?.layout?.content(pane)
    SheetFrame(stringResource(R.string.picker_title), close, onBack = up) {
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
            val apps: @Composable () -> Unit = {
                ListRow(
                    title = stringResource(R.string.picker_apps),
                    detail = if (!appsOn) stringResource(R.string.picker_apps_detail_off)
                    else (current as? PaneContent.App)?.launchable(ui.launchables)?.label,
                    icon = R.drawable.ic_apps,
                    selected = current is PaneContent.App,
                    onClick = { onIntent(ShellIntent.OpenSheet(Sheet.PickerApps(pane))) },
                    trailing = { Chevron() },
                )
            }
            if (appsOn) apps()
            val ready = env.registry.all.filter { env.tiles.isReady(it.id) }
            ready.filter { it.id != BuiltInTiles.COUNTER }.forEach { def ->
                val asks = env.tiles[def.id].configurable
                ListRow(
                    title = stringResource(env.tiles[def.id].title),
                    icon = tileIcon(def.id),
                    selected = (current as? PaneContent.Tile)?.tileId == def.id,
                    onClick = {
                        if (asks) onIntent(ShellIntent.OpenSheet(Sheet.TileSettings(pane, def.id)))
                        else onIntent(EditIntent.ChooseContent(pane, PaneContent.Tile(def.id)))
                    },
                    trailing = if (asks) ({ Chevron() }) else null,
                )
            }
            if (!appsOn) apps()
            ListRow(
                title = stringResource(R.string.pane_empty),
                icon = R.drawable.ic_window,
                selected = current == PaneContent.Empty,
                onClick = { onIntent(EditIntent.ChooseContent(pane, PaneContent.Empty)) },
            )
            if (env.developer && ready.any { it.id == BuiltInTiles.COUNTER }) {
                ListRow(
                    title = stringResource(R.string.tile_counter),
                    detail = stringResource(R.string.picker_developer),
                    icon = tileIcon(BuiltInTiles.COUNTER),
                    selected = (current as? PaneContent.Tile)?.tileId == BuiltInTiles.COUNTER,
                    onClick = { onIntent(EditIntent.ChooseContent(pane, PaneContent.Tile(BuiltInTiles.COUNTER))) },
                )
            }
            val later = env.registry.all.filter { env.tiles.isRegistered(it.id) && !env.tiles.isReady(it.id) }
            if (later.isNotEmpty()) {
                val names = later.map { stringResource(env.tiles[it.id].title) }.joinToString(", ")
                Body(stringResource(R.string.picker_later, names), muted = true)
            }
        }
    }
}

/**
 * What [tile] shows: every choice it has, the present one marked. A tap puts the tile in [pane] with that choice, through
 * the edit pipeline like any other content, so Undo takes it back.
 */
@Composable
private fun TileSettings(
    pane: PaneId, tile: PaneContent.Tile, env: SheetEnvironment, onIntent: (HomeIntent) -> Unit, close: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val renderer = env.tiles[tile.tileId]
    val config = env.registry[tile.tileId]?.defaultConfig.orEmpty() + tile.config
    SheetFrame(stringResource(renderer.title), close, onBack = onBack) {
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
            renderer.settings().forEach { setting ->
                Body(setting.title, muted = true, modifier = Modifier.padding(horizontal = Dash.space1))
                setting.options.forEach { option ->
                    ListRow(
                        title = option.label, detail = option.detail, selected = config[setting.key] == option.value,
                        onClick = {
                            val chosen = tile.copy(config = config + (setting.key to option.value))
                            onIntent(EditIntent.ChooseContent(pane, chosen))
                        },
                    )
                }
            }
        }
    }
}

/**
 * The layout as a small map of tappable windows, in the proportions it has on screen: each says what it shows now, by its
 * name in [names], and to a screen reader what choosing it does. Used to choose the window [app] opens in.
 */
@Composable
internal fun LayoutMap(
    doc: ScreenDocument, env: SheetEnvironment, app: LaunchableApp, names: Map<PaneId, String>, onPick: (PaneId) -> Unit,
) {
    val palette = LocalPalette.current
    val solved = remember(doc, env.profile) { env.solver.solve(doc.copy(fullscreen = null), env.profile) }
    val area = solved.contentDp
    if (area.width <= 0.0 || area.height <= 0.0) return
    val ratio = (area.width / area.height).toFloat().coerceIn(0.6f, 2.6f)
    BoxWithConstraints(
        Modifier.fillMaxWidth().aspectRatio(ratio).heightIn(min = Dash.CAR_TARGET).clip(Dash.control)
            .background(palette.background.toColor()),
    ) {
        val w = maxWidth
        val h = maxHeight
        val gap = Dash.space1
        solved.panes.forEach { slot ->
            val b = slot.boundsDp
            val title = names[slot.id] ?: paneLabel(slot.content, env)
            val description = stringResource(
                if (slot.content == PaneContent.Empty) R.string.place_in_window else R.string.place_replace_with, app.label, title,
            )
            Column(
                Modifier
                    .offset(
                        x = w * ((b.x - area.x) / area.width).toFloat() + gap,
                        y = h * ((b.y - area.y) / area.height).toFloat() + gap,
                    )
                    .size(
                        (w * (b.width / area.width).toFloat() - gap * 2).coerceAtLeast(0.dp),
                        (h * (b.height / area.height).toFloat() - gap * 2).coerceAtLeast(0.dp),
                    )
                    .clip(Dash.control)
                    .background(palette.surfaceRaised.toColor())
                    .clickable(role = Role.Button) { onPick(slot.id) }
                    .semantics(mergeDescendants = true) { contentDescription = description }
                    .padding(Dash.space1),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    painterResource(paneIcon(slot.content)), contentDescription = null,
                    tint = palette.onSurface.toColor(), modifier = Modifier.size(28.dp),
                )
                Text(
                    title, style = MaterialTheme.typography.titleSmall, color = palette.onSurface.toColor(),
                    maxLines = labelLines(), overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = Dash.space1),
                )
            }
        }
    }
}

@Composable
internal fun paneLabel(content: PaneContent, env: SheetEnvironment): String = when (content) {
    is PaneContent.Tile -> stringResource(env.tiles[content.tileId].title)
    is PaneContent.App -> content.label ?: content.packageName
    is PaneContent.Widget -> content.label ?: content.provider.packageName
    PaneContent.Empty -> stringResource(R.string.pane_empty)
}

@DrawableRes
internal fun paneIcon(content: PaneContent): Int = when (content) {
    is PaneContent.Tile -> tileIcon(content.tileId)
    PaneContent.Empty -> R.drawable.ic_add
    else -> R.drawable.ic_window
}

/**
 * Whether Home's Layouts sheet offers typing (rename, save under a name): on both displays, the car's with
 * [CarKeyboard], as long as the driving policy allows it (it always does). Pure.
 */
object ScreensTyping {
    fun allowed(drive: DriveStatus): Boolean = !drive.homeRestricted

    /** The driving policy's sentence when typing is held back, else null. */
    fun blockedBecause(drive: DriveStatus): String? = drive.summary.takeIf { drive.homeRestricted }
}

/** [changed]: the current one is not what is saved under its name any more. */
internal data class OverviewLayout(
    val name: String?, val layout: ScreenLayout, val current: Boolean, val changed: Boolean = false,
)

/** The active preview reflects live edits, not the last saved copy. */
internal fun overviewLayouts(document: ScreenDocument?, saved: List<NamedScreen>): List<OverviewLayout> = buildList {
    val active = document?.activeScreen?.let { name -> saved.firstOrNull { ScreenNames.same(it.name, name) } }
    if (document != null) {
        add(OverviewLayout(active?.name, document.layout, current = true, changed = document.changedFrom(saved) != null))
    }
    for (screen in saved) {
        if (screen != active) add(OverviewLayout(screen.name, screen.layout, current = false))
    }
}

/**
 * Layouts: the saved ones to switch between (each with rename and delete behind one more tap; delete is asked first,
 * it cannot be undone), saving the current one under a name, and, with [env], the starter layouts as small drawings
 * to start again from. This is the settings page; [Overview] arranges the same parts with the open windows. Without
 * [textEntry] ([typingBlocked] says why) renaming and saving
 * are not offered.
 */
@Composable
fun ScreensContent(
    ui: HomeUiState,
    onIntent: (HomeIntent) -> Unit,
    textEntry: Boolean = true,
    typingBlocked: String? = null,
    env: SheetEnvironment? = null,
) = LayoutLibrary(ui, onIntent, textEntry, env, typingBlocked = typingBlocked) { layouts, ratio, cards ->
    val rail = ui.document?.rail ?: RailConfig()
    Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
        // Saving comes first, in the same place however many layouts there are: never below the fold.
        if (textEntry) {
            SecondaryButton(
                stringResource(R.string.screens_save_as), { onIntent(ShellIntent.OpenSheet(Sheet.SaveAs)) },
                Modifier.fillMaxWidth(), icon = R.drawable.ic_add,
            )
        } else {
            Body(
                typingBlocked ?: stringResource(R.string.car_type_on_phone), muted = true,
                modifier = Modifier.padding(horizontal = Dash.space1),
            )
        }
        ui.changedLayout?.let { ChangedLayout(it, onIntent) }
        if (layouts.isEmpty()) Body(stringResource(R.string.screens_none), muted = true)
        val least = minCardWidth()
        BoxWithConstraints(Modifier.fillMaxWidth()) { cards(pagePlan(maxWidth.value, ratio, least, layouts.size)) }
        Starters(env, rail, onIntent)
    }
}

/**
 * The person's layouts as cards, with renaming and deleting. [body] places them: it gets the layouts, the proportions of
 * their pictures, and the cards to draw once with a plan for their size.
 */
@Composable
internal fun LayoutLibrary(
    ui: HomeUiState,
    onIntent: (HomeIntent) -> Unit,
    textEntry: Boolean,
    env: SheetEnvironment?,
    onSwitched: () -> Unit = {},
    typingBlocked: String? = null,
    body: @Composable (
        layouts: List<OverviewLayout>, ratio: Float, cards: @Composable (OverviewPlan) -> Unit,
    ) -> Unit,
) {
    val layouts = remember(ui.document, ui.savedScreens) { overviewLayouts(ui.document, ui.savedScreens) }
    val rail = ui.document?.rail ?: RailConfig()
    val pictures = remember(layouts, rail, env?.solver, env?.profile) {
        layouts.map { row -> env?.let { row.layout.picture(rail, it.solver, it.profile) } }
    }
    var renaming by remember { mutableStateOf<String?>(null) }
    val car = LocalDashSurface.current == DashSurface.CAR
    var deleting by remember { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(textEntry) { if (!textEntry) renaming = null }
    body(layouts, pictures.firstNotNullOfOrNull { it?.ratio } ?: PLAIN_RATIO) { plan ->
        LayoutCards(
            layouts.zip(pictures), plan, ui.launchables, env, managed = expanded,
            // The current one is on screen already: a tap goes to it and never loads its saved copy over changes.
            onSwitch = { row ->
                if (!row.current) row.name?.let { onIntent(EditIntent.SwitchTo(it)) }
                onSwitched()
            },
            onManage = { name -> expanded = if (expanded == name) null else name },
        ) { name ->
            // Under several cards the actions say whose they are.
            if (plan.columns > 1) Body(name, muted = true, modifier = Modifier.padding(horizontal = Dash.space1))
            if (!textEntry) {
                Body(
                    typingBlocked ?: stringResource(R.string.layout_rename_on_phone), muted = true,
                    modifier = Modifier.padding(horizontal = Dash.space1),
                )
            }
            val rename: @Composable (Modifier) -> Unit = { m ->
                if (textEntry) {
                    SecondaryButton(
                        stringResource(R.string.screens_rename_confirm),
                        { if (car) onIntent(ShellIntent.OpenSheet(Sheet.RenameLayout(name))) else renaming = name },
                        m, icon = R.drawable.ic_edit,
                    )
                }
            }
            val delete: @Composable (Modifier) -> Unit = { m ->
                SecondaryButton(
                    stringResource(R.string.screens_delete_confirm), { deleting = name }, m, icon = R.drawable.ic_trash,
                )
            }
            if (plan.stacksActions(LocalDensity.current.fontScale)) {
                rename(Modifier.fillMaxWidth())
                delete(Modifier.fillMaxWidth())
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                    rename(Modifier.weight(1f))
                    delete(Modifier.weight(1f))
                }
            }
            env?.share?.let { share ->
                SecondaryButton(
                    stringResource(R.string.layout_share), { share(name) }, Modifier.fillMaxWidth(), icon = R.drawable.ic_share,
                )
            }
        }
    }
    renaming?.takeIf { textEntry }?.let { from ->
        RenameDialog(from, onDismiss = { renaming = null }) { to ->
            renaming = null
            onIntent(EditIntent.RenameScreen(from, to))
        }
    }
    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.screens_delete_title, name)) },
            text = { Text(stringResource(R.string.screens_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    onIntent(EditIntent.DeleteScreen(name, confirmed = true))
                }) { Text(stringResource(R.string.screens_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

internal fun SheetEnvironment.offeredStarters(): List<StarterLayout> {
    val options = starters?.let(StarterLayouts::offered).orEmpty()
    // Only first-run setup opens the editor for Custom. Here it would duplicate One app.
    return if (StarterLayout.ONE_APP in options) options - StarterLayout.CUSTOM else options
}

/** The layouts to start again from, in [columns]. Nothing when none is offered. */
@Composable
internal fun Starters(env: SheetEnvironment?, rail: RailConfig, onIntent: (HomeIntent) -> Unit, columns: Int = 1) {
    val offered = env?.offeredStarters().orEmpty()
    if (env == null || offered.isEmpty()) return
    SectionTitle(stringResource(R.string.screens_start_from))
    val available = remember(env) { env.registry.all.map { it.id }.filter { env.tiles.isReady(it) }.toSet() }
    offered.chunked(columns).forEach { line ->
        Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
            line.forEach { starter ->
                val layout = remember(starter, available) { StarterLayouts.layout(starter, available) }
                val picture = remember(layout, rail, env) { layout.picture(rail, env.solver, env.profile) }
                ListRow(
                    title = stringResource(starterTitle(starter)),
                    modifier = Modifier.weight(1f),
                    detail = starterDetail(starter)?.let { stringResource(it) },
                    onClick = { onIntent(EditIntent.UseLayout(layout)) },
                    leading = { LayoutThumbnail(picture, env.images) },
                )
            }
            repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@StringRes
fun starterTitle(starter: StarterLayout): Int = when (starter) {
    StarterLayout.NAVIGATION_MEDIA -> R.string.starter_navigation_media
    StarterLayout.CLOCK_MEDIA -> R.string.starter_clock_media
    StarterLayout.MEDIA_VEHICLE -> R.string.starter_media_vehicle
    StarterLayout.TWO_APPS -> R.string.starter_two_apps
    StarterLayout.ONE_APP -> R.string.starter_one_app
    StarterLayout.CUSTOM -> R.string.starter_custom
}

@StringRes
fun starterDetail(starter: StarterLayout): Int? = when (starter) {
    StarterLayout.NAVIGATION_MEDIA -> R.string.starter_navigation_media_detail
    StarterLayout.MEDIA_VEHICLE -> R.string.starter_media_vehicle_detail
    StarterLayout.CLOCK_MEDIA, StarterLayout.TWO_APPS, StarterLayout.ONE_APP, StarterLayout.CUSTOM -> null
}

@Composable
private fun RenameDialog(from: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by rememberSaveable(from) { mutableStateOf(from) }
    val valid = ScreenNames.normalize(name) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.screens_rename_title, from)) },
        text = {
            LayoutNameField(name) { name = it }
        },
        confirmButton = {
            TextButton(
                onClick = { onRename(name) },
                enabled = valid
            ) { Text(stringResource(R.string.screens_rename_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** A layout's name. Entering the field selects what is there, so that typing replaces a suggested name. */
@Composable
private fun LayoutNameField(name: String, onName: (String) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue(name)) }
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    // After the tap that entered it, which puts the cursor where it landed.
    LaunchedEffect(focused) { if (focused) field = field.copy(selection = TextRange(0, field.text.length)) }
    OutlinedTextField(
        value = field,
        onValueChange = {
            field = it.copy(text = it.text.take(ScreenLimits.MAX_NAME_LENGTH))
            onName(field.text)
        },
        label = { Text(stringResource(R.string.save_as_label)) },
        singleLine = true,
        interactionSource = interactions,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** A layout's name, typed on the car display. */
@Composable
private fun CarNameSheet(
    title: String, from: String, confirm: String, close: () -> Unit, up: (() -> Unit)?,
    taken: List<String> = emptyList(), onName: (String) -> Unit,
) {
    var name by remember(from) { mutableStateOf(from) }
    val duplicate = taken.hasLayoutNamed(name)
    SheetFrame(
        if (duplicate) stringResource(R.string.layout_name_taken) else title, close, onBack = up,
        scrollContent = false, placement = SheetPlacement.OVERVIEW,
    ) {
        CarField(name, stringResource(R.string.save_as_label), onClear = { name = "" })
        CarKeyboard(
            name, ScreenLimits.MAX_NAME_LENGTH, confirm, enabled = !duplicate && ScreenNames.normalize(name) != null,
            onText = { name = it }, onDone = { onName(name) }, modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun SaveAsSheet(
    suggested: String, taken: List<String>, onIntent: (HomeIntent) -> Unit, close: () -> Unit, up: (() -> Unit)?,
) {
    var name by rememberSaveable { mutableStateOf(suggested) }
    val duplicate = taken.hasLayoutNamed(name)
    val valid = !duplicate && ScreenNames.normalize(name) != null
    SheetFrame(stringResource(R.string.save_as_title), close, onBack = up) {
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
            LayoutNameField(name) { name = it }
            Body(
                if (duplicate) stringResource(R.string.layout_name_taken)
                else pluralStringResource(R.plurals.save_as_detail, ScreenLimits.MAX_NAME_LENGTH, ScreenLimits.MAX_NAME_LENGTH),
                muted = !duplicate,
            )
            PrimaryButton(
                stringResource(R.string.action_save), { onIntent(EditIntent.SaveAs(name)) },
                Modifier.fillMaxWidth(), enabled = valid,
            )
        }
    }
}

/**
 * While editing on the phone: which display the edits are for. This device, the connected car's own display, or one of
 * the two car shapes, so a car that is not connected can be arranged. Says whether that display has its own layout and
 * whether it fits.
 */
@Composable
private fun EditingFor(a: Arranging, onIntent: (HomeIntent) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
        a.targets.forEach { t ->
            ListRow(
                stringResource(targetLabel(t)),
                icon = if (t == ArrangeTarget.THIS_PHONE) R.drawable.ic_phone else R.drawable.ic_car,
                selected = a.target == t && !a.lost,
                onClick = { onIntent(ShellIntent.ArrangeFor(t)) },
            )
        }
        // Nothing about a display that is not there: whether it fits, or whose layout an edit would change.
        if (a.lost) {
            Body(stringResource(R.string.car_companion_off_car))
            return@Column
        }
        a.profile?.let { p ->
            Body(
                stringResource(R.string.arrange_preset, p.name, formatDp(p.widthDp), formatDp(p.heightDp)),
                muted = true
            )
        }
        val shape = a.shape ?: return@Column
        val sharesWith = a.sharesWith
        Body(
            when {
                shape == DisplayShape.WIDE -> stringResource(R.string.arrange_wide_own)
                sharesWith == null -> stringResource(R.string.arrange_own, stringResource(shapeLabel(shape)))
                else -> stringResource(R.string.arrange_shared, stringResource(shapeLabel(sharesWith)))
            },
            muted = true,
        )
        if (shape != DisplayShape.WIDE) {
            SecondaryButton(
                stringResource(if (a.own) R.string.arrange_share_again else R.string.arrange_make_own),
                { onIntent(ShellIntent.OwnArrangement(own = !a.own)) },
                Modifier.fillMaxWidth(),
            )
        }
        if (a.problems.isEmpty()) {
            Body(stringResource(R.string.arrange_fits), muted = true)
        } else {
            Body(stringResource(R.string.arrange_problems))
            a.problems.take(3).forEach { Body(it, muted = true) }
        }
    }
}

internal fun targetLabel(t: ArrangeTarget): Int = when (t) {
    ArrangeTarget.THIS_PHONE -> R.string.arrange_phone
    ArrangeTarget.CONNECTED_CAR -> R.string.profile_car_screen
    ArrangeTarget.WIDE_CAR -> R.string.arrange_wide_car
    ArrangeTarget.COMPACT_CAR -> R.string.arrange_compact_car
}

private fun shapeLabel(s: DisplayShape): Int = when (s) {
    DisplayShape.WIDE -> R.string.shape_wide
    DisplayShape.COMPACT_LANDSCAPE -> R.string.shape_compact
    DisplayShape.PORTRAIT -> R.string.shape_portrait
}

@Composable
internal fun WorkspaceFrame.TaskSwitcher(images: DashboardImages, close: () -> Unit, up: (() -> Unit)?) {
    val guests = workspace.guests
    val recent by guests.history.packages.collectAsState()
    val guest by guests.state.collectAsState()
    val home by guests.home.collectAsState()
    val tasks = desktopTasks(home, recent, guest)
    SheetFrame(stringResource(R.string.desktop_tasks), close, onBack = up, scrollContent = false) {
        LazyVerticalGrid(
            // Room for a name beside its icon and its options.
            columns = GridCells.Adaptive(280.dp),
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Dash.space2),
            verticalArrangement = Arrangement.spacedBy(Dash.space2),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Body(stringResource(if (tasks.isEmpty()) R.string.desktop_tasks_empty else R.string.desktop_tasks_hint), muted = true)
            }
            items(tasks, key = { it.app.packageName }) { task ->
                val app = task.app
                val detail = when {
                    task.minimized -> R.string.arrange_state_minimized
                    task.pane != null -> R.string.desktop_task_pane
                    task.guest == Stage.HIDDEN -> R.string.desktop_task_kept
                    task.guest == Stage.LIVE -> R.string.desktop_task_guest
                    else -> R.string.desktop_task_reopen
                }
                val options = { if (workspace.canSwitch()) workspace.showOptions(app, dispatch) }
                ListRow(
                    app.label, detail = stringResource(detail),
                    leading = { AppIcon(app.packageName, app.label, images) },
                    trailing = {
                        IconAction(R.drawable.ic_more, stringResource(R.string.app_options_for, app.label), onClick = options)
                    },
                    modifier = Modifier.clip(Dash.control).combinedClickable(
                        role = Role.Button,
                        onClick = { workspace.select(task, prefs, dispatch) },
                        onLongClickLabel = stringResource(R.string.app_options),
                        onLongClick = options,
                    ),
                )
            }
            if (recent.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                SecondaryButton(stringResource(R.string.desktop_tasks_clear), guests.history::clear, Modifier.fillMaxWidth())
            }
        }
    }
}
