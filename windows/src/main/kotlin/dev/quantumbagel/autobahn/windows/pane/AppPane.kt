// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import dev.quantumbagel.autobahn.windows.PaneTarget

/** Lets the caller act on a composed [AppPane] (Back, focus, moving its task) and read its state. */
class AppPaneController {
    internal var view: AppPaneView? by mutableStateOf(null)

    val state: PaneState? get() = view?.paneState
    val isShownElsewhere: Boolean get() = view?.isShownElsewhere == true
    val displayId: Int get() = view?.displayId ?: -1

    /**
     * The app has not drawn itself here yet, or not again since its surface went, and no longer than that may take: its last picture can stand
     * for it. False once the pane has something to say. Compose sees it change, also while it draws.
     */
    val isWaking: Boolean get() = view?.isWaking == true

    /** A window changing size between sets can keep its preview until its next usable frame. */
    val canShowResizePreview: Boolean get() = view?.let { it.resizeCover.allowPreview && !it.isShownElsewhere && it.cover == null } == true

    /** The app is behind a picture of itself, from [prepareResize] until it has drawn itself at its new size. */
    val isCovered: Boolean get() = view?.resizeCover?.showing == true

    /**
     * Prepare a transient in-memory cover for the next change of size: a picture of the app as it is, at the size it has. It starts in the
     * view's corner; [placePicture] says where else it is.
     */
    suspend fun prepareResize() {
        view?.resizeCover?.prepare()
    }

    /** The host committed or cancelled its layout. A window that kept its size can show its app again. */
    fun finishPlacement() {
        view?.resizeCover?.finishPlacement()
    }

    /** Where the picture that covers the app has its corner, in the view's own pixels. Seen in the same frame when called while drawing. */
    fun placePicture(x: Float, y: Float) {
        view?.resizeCover?.place(x, y)
    }

    /**
     * A picture of the app as it is now, at most [longest] pixels long, for the caller to keep in memory only. Null when the app protects
     * its screen, is not on screen or cannot be copied.
     */
    suspend fun picture(longest: Int): android.graphics.Bitmap? = view?.resizeCover?.picture(longest)

    /** The pixels of the display the app draws on, all of which [picture] shows. Null while there is none. */
    val displaySize: android.util.Size? get() = view?.geometry?.takeIf { it.isUsable }?.let { android.util.Size(it.displayWidth, it.displayHeight) }

    /**
     * Show only this part of the app, in the view's own pixels; null shows all of it. A clip in the host's window cuts its hole there but
     * not the app's surface behind it, which would show through a neighbour's.
     */
    fun crop(part: android.graphics.Rect?) {
        view?.crop(part)
    }

    fun back() {
        view?.back()
    }

    /** False when there is no app here to take it. See [AppPaneView.key]. */
    fun key(event: android.view.KeyEvent): Boolean = view?.key(event) == true

    fun focusApp() {
        view?.focusApp()
    }

    fun moveTaskTo(other: AppPaneController) {
        val to = other.view ?: return
        view?.moveTaskTo(to)
    }
}

@Composable
fun rememberAppPaneController(): AppPaneController = remember { AppPaneController() }

/**
 * One app in the rectangle [modifier] gives this composable. [paneId] is the caller's stable id for the pane (not its
 * position); bump [generation] to replace what the pane shows. The same [paneId] and [generation] composed in a second
 * host (the car's presentation) is a handover: the app moves there without starting again, and back when that host
 * lets go; [onNotice] reports it. See [AppPaneView] for states, touch rules and deadlines.
 *
 * Input to the app (touch, Back, key focus) is **denied unless the caller allows it**: pass
 * [interactionAllowedProvider], a cheap live check asked at the moment of every forwarded event (when given it alone
 * decides), or the fixed [interactionAllowed], which is false by default.
 * Key the call with `key(paneId)` when panes are reordered, so moving a pane keeps its app.
 *
 * [keepWhenReleased] is asked when this leaves the composition: true keeps the app running out of sight for a while,
 * for the next call with the same [paneId] and [generation]; false, the default, closes it.
 *
 * [onCar]: this is drawn in the car's picture, whose apps may go on while the phone is locked
 * ([dev.quantumbagel.autobahn.windows.WindowHost.carConnected]). It stays what it was first.
 *
 * [cover] is what the host says over the pane instead of showing its app, with up to three buttons ([onCoverAction],
 * [onCoverSecondAction], [onCoverThirdAction]); [look] is how that and the pane's own words are drawn.
 */
@Composable
fun AppPane(
    paneId: Int,
    generation: Int,
    target: PaneTarget,
    onOpenGuide: () -> Unit,
    modifier: Modifier = Modifier,
    interactionAllowed: Boolean = false,
    displayParams: PaneDisplayParams = PaneDisplayParams(),
    controller: AppPaneController? = null,
    onEvent: (PaneEvent) -> Unit = {},
    onNotice: (PaneNotice) -> Unit = {},
    elsewhereLabel: String? = null,
    look: PaneLook? = null,
    cover: PaneCover? = null,
    onCoverAction: () -> Unit = {},
    onCoverSecondAction: () -> Unit = {},
    onCoverThirdAction: () -> Unit = {},
    keepWhenReleased: () -> Boolean = { false },
    onCar: Boolean = false,
    interactionAllowedProvider: (() -> Boolean)? = null,
) {
    val latestProvider by rememberUpdatedState(interactionAllowedProvider)
    val hasProvider = interactionAllowedProvider != null
    val latestEvent by rememberUpdatedState(onEvent)
    val latestGuide by rememberUpdatedState(onOpenGuide)
    val latestNotice by rememberUpdatedState(onNotice)
    val latestAction by rememberUpdatedState(onCoverAction)
    val latestSecond by rememberUpdatedState(onCoverSecondAction)
    val latestThird by rememberUpdatedState(onCoverThirdAction)
    val latestKeep by rememberUpdatedState(keepWhenReleased)
    val shown = remember { arrayOfNulls<AppPaneView>(1) }
    AndroidView(
        factory = { context ->
            AppPaneView(context).apply {
                this.onCar = onCar
                this.onEvent = { latestEvent(it) }
                this.onOpenGuide = { latestGuide() }
                this.onNotice = { latestNotice(it) }
                this.onCoverAction = { latestAction() }
                this.onCoverSecondAction = { latestSecond() }
                this.onCoverThirdAction = { latestThird() }
                this.keepWhenReleased = { latestKeep() }
            }
        },
        modifier = modifier.pointerInput(Unit) { touches { shown[0] } },
        update = { view ->
            shown[0] = view
            if (look != null) view.look = look
            view.cover = cover
            view.elsewhereLabel = elsewhereLabel
            view.displayParams = displayParams
            if (hasProvider) {
                if (view.interactionPolicy == null) view.interactionPolicy = { latestProvider?.invoke() ?: false }
                view.reevaluateInteraction()
            } else {
                view.interactionPolicy = null
                view.interactionAllowed = interactionAllowed
            }
            view.bind(paneId, generation, target)
            controller?.view = view
        },
        onRelease = { view ->
            view.release()
            if (controller?.view === view) controller.view = null
        },
    )
}
