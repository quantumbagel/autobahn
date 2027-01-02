// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.arrange.Line
import dev.quantumbagel.autobahn.core.arrange.Outcome
import dev.quantumbagel.autobahn.core.arrange.Rest
import dev.quantumbagel.autobahn.core.arrange.Standing
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.AppSet
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.UndoOffer
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.TextScaling
import dev.quantumbagel.autobahn.theme.androidFontScale
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.ui.animationsOn
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The one dashboard renderer: the windows of the set on screen, the lines between them and Autobahn's edge, on [profile], at the
 * rectangles `:core`'s solver computed. The phone and the car display both draw this. It keeps the profile's shape and
 * scales to the space it is given.
 *
 * The apps of the last set, those the edge brings back, and the ones that guide or play stay composed out of sight, so they go on and are
 * there at once. The others sleep: Android keeps them as it keeps any app in the background, and they come back behind their last picture. Apps are laid out once,
 * when something has been decided; until then their windows are only drawn elsewhere ([Desk]).
 */
@Composable
fun DeskSurface(
    state: DashboardState,
    profile: DisplayProfile,
    environment: DashboardEnvironment,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
    edge: EdgeState = EdgeState(),
    apps: DeskApps = DeskApps(),
    car: Boolean = false,
    pauseWhenHidden: Set<String> = emptySet(),
    /** Something else asks for the set view, or for it to go: counted, so that each asks once. */
    ask: DeskAsk? = null,
    /** Shortcuts belonging to the display, outside the app grid. */
    systemControls: (@Composable () -> Unit)? = null,
    onEdge: (EdgePlace) -> Unit = {},
    onPage: (EdgePlace) -> Boolean = { false },
    /** The sets or a window come to the front, so the notifications make way. */
    onReveal: () -> Unit = {},
    /** Something of the desk's own that Back closes opened or went: the set view, or the handles for arranging the windows. */
    onFar: (Boolean) -> Unit = {},
    /** Talk, the notifications or a question lies over all of this, so Back is for that first. */
    covered: Boolean = false,
    undo: UndoOffer? = null,
    onFull: () -> Unit = {},
    /** What stands under the apps while nothing is open. */
    way: HomeWay? = null,
    memory: DeskMemory = remember { DeskMemory() },
    /** Latest refused edit on this display. Repeating a refusal may not produce another notice. */
    rejection: Long? = null,
) {
    val doc = state.document
    val model = remember(doc, profile) { environment.mapper.build(doc, profile) }
    val plans = environment.plans
    val desk = remember(profile.widthPx, profile.heightPx, profile.densityDpi, model.rail.dock) { Desk(memory = memory) }
    val strip = remember(desk) { Strip(desk.glides) }
    val pictures = memory.pictures
    val rules = remember(doc, profile) { plans.rules(doc, profile) }
    val sets = doc.allSets
    val standings = remember(doc, profile, desk) {
        desk.forget(sets.map { it.id })
        // Placement edits the whole set, including neighbours behind a full-screen window.
        val all = if (doc.fullscreen == null) doc else doc.copy(fullscreen = null)
        sets.associate { set -> set.id to plans.standing(all, set, rules, profile)?.let { desk.standing(set.id, it) } }
    }
    val shared = remember(sets) {
        sets.flatMap { it.layout.ids }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    }
    val current = doc.sets.current
    val standing = if (doc.fullscreen == null) standings[current]
    else plans.standing(doc, sets.first { it.id == current }, rules, profile)
    val latestDoc by rememberUpdatedState(doc)
    val latestStanding by rememberUpdatedState(standing)
    val latestRejection by rememberUpdatedState(rejection)
    val send by rememberUpdatedState(onIntent)
    val palette = state.palette
    val views = remember { mutableStateMapOf<PaneId, AppPaneController>() }
    val scope = rememberCoroutineScope()
    val still = !animationsOn()
    val plan = remember(model) { FarPlan(model.content, model.rail.dock, members = sets.maxOfOrNull { it.members.size } ?: 1) }
    val bare = doc.layout.isBare
    // The strip learns of the first window a moment later than this.
    val alone = bare || strip.bare || strip.leaving
    val textScale = TextScaling.effective(doc.theme.textScale, androidFontScale())
    val first = bare && apps.all.isNotEmpty() && apps.all.none { it.open }
    val pickerText = rememberPickerText(apps, textScale)
    val run = remember(plan, apps, alone, way != null, textScale, first, systemControls != null, pickerText) {
        AppRun(
            plan, if (apps.retry == null) apps.all else emptyList(), apps.first, sets = !alone, HEAD_DP, foot = if (alone && way != null) WAY_DP else 0.0, font = textScale,
            controls = if (systemControls == null) 0.0 else 2 * Dash.TARGET.value.toDouble(),
            hint = if (first) HINT_DP * textScale * labelLines(textScale) else 0.0,
            text = pickerText,
        )
    }

    // Fewer apps or smaller letters: there may be nothing left where it was scrolled to.
    if (!strip.listing) LaunchedEffect(run) {
        if (strip.rows.target > run.tall) strip.rows.to(run.tall)
        if (strip.run.target > run.end) strip.run.to(run.end)
    }

    // The last one was closed in the list of open apps, which has no button to all apps any more.
    if (strip.listing && apps.all.none { it.open }) LaunchedEffect(strip) {
        strip.listing = false
        strip.rows.set(0.0)
        strip.run.set(0.0)
    }

    LaunchedEffect(desk, still) {
        desk.glides.scale = if (still) 0f else coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        desk.glides.run()
    }
    val places = remember(model) { model.panes.associate { it.id to it.bounds } }
    val arranging = desk.arranging
    val standsNow by rememberUpdatedState(places)
    // Before the first frame that has the new document, so nothing is ever drawn where it no longer belongs.
    var pull by remember(desk) { mutableStateOf<Pull?>(null) }
    val switchedSets = remember(desk, doc.revision, places) {
        val visited = strip.current != current && desk.ready
        val placed = strip.placingIn != null
        val fewer = sets.size < strip.order.size
        val fromPull = pull?.let { !it.held && it.id in places } == true
        // A held set was picked up from the previous order. It may no longer exist.
        if (strip.lifted?.held == true) strip.lifted = null
        strip.follow(sets.map { it.id }, current, !still, fromPull = fromPull)
        if (fewer && strip.roll.target > strip.most(plan)) strip.roll.to(strip.most(plan))
        // Home with nothing open is the apps to open.
        strip.empty(bare, animate = !still && desk.ready)
        // Another set stands as it stood. What moves is the strip.
        desk.settle(places, animate = !still && desk.ready && (!visited || fromPull) && !placed,
            committed = if (visited || doc.fullscreen != null) null else doc.layout.arrangementFor(profile.shape),
            revision = doc.revision) { id, r ->
            // The set is already moving out of Apps. Sliding a window across it as well gives it a second origin.
            pull?.takeIf { it.id == id }?.rect ?: if (strip.away) r else model.rail.entering(r)
        }
        if (fromPull) pull = null
        visited
    }
    // A swap or a local edit can leave several windows exactly the same size. No resize event will come for those.
    LaunchedEffect(desk, doc.revision) {
        views.values.forEach { it.finishPlacement() }
    }
    // The apps lose their surfaces a moment after this. Nothing waits for it.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { scope.launch { pictures.take(views, places, shared) } }
    val line = desk.run
    if (line != null && !line.held && !line.at.moving && desk.pending == null) SideEffect { desk.arrive(places) }
    LaunchedEffect(strip) { snapshotFlow { strip.zoom.moving || strip.focus.moving }.collect { if (!it) strip.sweep() } }

    AutobahnTheme(palette) {
        BoxWithConstraints(
            modifier.background(palette.background.toColor()),
            contentAlignment = Alignment.Center,
        ) {
            val byWidth = maxWidth.value / model.widthDp.toFloat()
            val byHeight = if (constraints.hasBoundedHeight) maxHeight.value / model.heightDp.toFloat() else byWidth
            val scale = minOf(byWidth, byHeight).takeIf { it.isFinite() && it > 0f } ?: 1f
            val outer = LocalDensity.current
            val inner = remember(outer.density, scale, textScale) { Density(outer.density * scale, textScale) }
            val haptics = LocalHapticFeedback.current.takeUnless { car }
            val resources = LocalResources.current
            val content = remember(doc) { doc.openPanes.associate { it.id to it.content } }
            fun named(it: PaneContent) = it.named(apps.names)
            fun name(id: PaneId) = content[id]?.let(::named).orEmpty()

            // Edits publish a new revision on success. Undo visual speculation on a refusal,
            // or after the same deadline if a duplicate notice was suppressed.
            fun propose(edit: EditIntent, onRefusal: () -> Unit) {
                val before = latestDoc.revision
                val notice = latestRejection
                send(edit)
                scope.launch {
                    withTimeoutOrNull(REFUSED_MS) {
                        snapshotFlow { latestDoc.revision != before || latestRejection != null && latestRejection != notice }.first { it }
                    }
                    if (latestDoc.revision == before) onRefusal()
                }
            }

            /** The apps on screen, and those that [come], get another size behind a picture of the old one, which stays until they are ready. */
            suspend fun hold(
                come: Collection<PaneId> = emptyList(), remembered: Boolean = true, hand: Taken? = null, release: Desk.Release? = null,
            ) = coroutineScope {
                fun active() = (hand == null || hand.held && arranging.taken === hand) && (release == null || desk.pending === release)
                if (!active()) return@coroutineScope
                // What leaves now is seen again as it looked, when something brings it back.
                if (remembered) launch { pictures.take(views, places, shared) }
                views.toMap().map { (id, view) ->
                    // A picture that covers it already stays the one there is.
                    if (!view.isCovered) places[id]?.let { desk.pictured[id] = it } ?: desk.pictured.remove(id)
                    async { if (active() && (id in places || id in come)) view.prepareResize() }
                }.awaitAll()
            }

            /** Taps, pulls and keyboard resizes can all prepare covers without a corresponding resize if refused. */
            suspend fun place(edit: EditIntent, fromEdge: Pull? = null) {
                val prepares = edit is EditIntent.Arrange || edit is EditIntent.TakeBack
                when {
                    edit is EditIntent.Arrange -> hold(edit.root.leaves())
                    // Undo can swap a row for a column. Capture before Android gets its new bounds.
                    edit is EditIntent.TakeBack -> {
                        hold(remembered = false)
                        if (latestDoc.revision != edit.offer.at) {
                            views.values.forEach { it.finishPlacement() }
                            return
                        }
                    }
                    fromEdge == null -> return send(edit)
                }
                propose(edit) {
                    if (fromEdge != null && pull === fromEdge) fromEdge.by.to(0.0)
                    if (prepares && desk.pending == null && arranging.taken == null && arranging.sent == null) {
                        views.values.forEach { it.finishPlacement() }
                    }
                }
            }

            fun rest(r: LineRun, to: Rest) {
                val release = desk.pending?.takeIf { it.run === r } ?: return
                scope.launch {
                    // A saved flick may still be on its way back to Compose when the next one ends.
                    if (desk.submitted != null) snapshotFlow { desk.submitted == null || desk.pending !== release }.first { it }
                    if (desk.pending !== release) return@launch
                    if (to.next.tree == latestStanding?.tree) {
                        desk.finish(release)
                        views.values.forEach { it.finishPlacement() }
                        return@launch
                    }
                    val next = plans.arrange(latestDoc, to.next, emptyMap(), null)
                    hold(to.next.tree.leaves(), release = release)
                    if (desk.submit(release, next.shownRevision)) {
                        desk.remember(current, to.next)
                        propose(next) {
                            if (desk.submitted === release) {
                                desk.finish(release)
                                views.values.forEach { it.finishPlacement() }
                            }
                        }
                    } else if (desk.pending == null && desk.submitted == null) {
                        views.values.forEach { it.finishPlacement() }
                    }
                }
            }

            /** The set that is left goes along as a picture, so that is taken first. The movement doesn't wait for it. */
            fun visit(key: Int, speed: Double = 0.0) {
                onReveal()
                if (key != strip.current) desk.arrive(places)
                val visit = strip.visit(key, speed) ?: return
                scope.launch {
                    pictures.take(views, places, shared)
                    if (strip.pending(visit)) send(EditIntent.VisitSet(key))
                }
            }

            /** An Open row goes to this app. Its separate Add here action must fit the current set. */
            fun open(app: PaneContent, origin: RectDp?, addHere: Boolean = false) {
                if (!strip.acceptsPickerInput) return
                onReveal()
                val id = doc.paneIdFor(app)
                if (strip.listing && !addHere) {
                    plans.existingSet(doc, id)?.takeIf { it != current }?.let { return visit(it) }
                }
                strip.opening = origin?.takeIf { id !in places || strip.picking }?.let { Strip.Opening(app.key, it) }
                if (strip.picking) {
                    val alone = sets.firstOrNull { set -> set.members.singleOrNull()?.id == doc.paneIdFor(app) }
                    strip.picking = false
                    if (alone != null) {
                        strip.opening = null
                        return visit(alone.id)
                    }
                    // No existing app is being resized. Leave its input and surface live for the return.
                    send(EditIntent.NewSet(app, before = strip.insertBefore, shownRevision = doc.revision))
                    strip.near()
                    return
                }
                val going = plans.going(doc, app, profile, memory)
                if (addHere && going is EditIntent.NewSet) {
                    strip.opening = null
                    return onFull()
                }
                when (going) {
                    null -> {
                        strip.near()
                        if (app is PaneContent.App && id in places) send(SurfaceIntent.AppPaneTouched(id))
                    }
                    is EditIntent.VisitSet -> visit(going.set)
                    else -> scope.launch {
                        place(going)
                        strip.near()
                    }
                }
            }

            /** The edge, a route and a notification all use the same placement rule. */
            fun action(app: PaneContent.App, fromEdge: Pull? = null) {
                onReveal()
                strip.near()
                val edit = fromEdge?.edit ?: plans.going(doc, app, profile, memory) ?: return
                scope.launch { place(edit, fromEdge) }
            }

            fun pullOut(place: EdgePlace): Pull? {
                val pkg = when (place) {
                    EdgePlace.TURN -> edge.turn?.takeUnless { it.visible }?.packageName
                    EdgePlace.PLAY -> edge.playing?.takeUnless { it.visible }?.packageName
                    else -> null
                } ?: return null
                val app = PaneContent.App(pkg, apps.names[pkg])
                val edit = plans.going(doc, app, profile, memory) ?: return null
                val arrange = edit as? EditIntent.Arrange
                val id = doc.paneIdFor(app)
                val at = arrange?.let { rules.places(rules.standing(it.root, it.ground))[id] }
                val rail = plan.rail
                val length = if (at == null || arrange.root is LayoutNode.Leaf) rail.long * 0.5 else if (rail.upright) at.width else at.height
                return Pull(desk.glides, rail, app, id, edit, length).also { pull = it }
            }

            fun pulled(hand: Pull, speed: Double, cancelled: Boolean) {
                hand.held = false
                if (cancelled || !hand.drop(speed)) return hand.by.to(0.0, minOf(0.0, speed))
                action(hand.content, hand)
            }

            var carry by remember(desk) { mutableStateOf<Carry?>(null) }
            // From taking an app up until its windows stand still, the set on screen is a picture too.
            var pictured by remember(desk) { mutableStateOf(false) }

            fun cancelCarry(hand: Carry) {
                hand.held = false
                hand.aim = null
                hand.on.to(0.0)
                pictured = false
                if (strip.placingIn != null) strip.near()
            }

            fun see(on: Boolean) {
                if (!on) {
                    val hand = carry?.takeIf { it.held }
                    val destination = hand?.aim?.takeIf { strip.open && !it.out }?.set
                    if (hand != null && destination == null) cancelCarry(hand)
                    if (strip.open) strip.near(placingIn = destination)
                    return
                }
                onReveal()
                desk.arrive(places)
                strip.afar(plan)
                scope.launch { pictures.take(views, places, shared) }
            }

            /** Where the windows stand in [next]. A window by itself has all of the room, also where the line at the edge lies over it. */
            fun placesIn(next: Standing): Map<PaneId, RectDp> = (next.tree as? LayoutNode.Leaf)?.let { mapOf(it.pane to model.content) } ?: rules.places(next)

            fun show(id: PaneId, move: Move?) {
                val into = move?.takeIf { it.drop == null }?.let { id to model.rail.beyond(places.getValue(id)) }
                desk.show(if (move == null) places else placesIn(move.next), into)
            }

            /** Window [id] to where [move] has it. It is on its way at once, and the document follows. */
            fun put(id: PaneId, move: Move) {
                if (arranging.sent != null || desk.pending != null || id !in places) return
                arranging.sent = move
                show(id, move)
                arranging.taken?.let { hand ->
                    hand.held = false
                    val to = if (move.drop == null) model.rail.bounds else placesIn(move.next).getValue(hand.id)
                    hand.x.to(to.x + to.width / 2)
                    hand.y.to(to.y + to.height / 2)
                }
                desk.remember(current, move.next)
                scope.launch {
                    hold(move.next.tree.leaves())
                    propose(plans.arrange(doc, move.next, emptyMap(), null).copy(moved = id.takeIf { move.drop != null })) {
                        if (arranging.sent === move) {
                            arranging.sent = null
                            desk.show(standsNow)
                            views.values.forEach { it.finishPlacement() }
                        }
                    }
                }
            }

            /** The one that is taken up goes back to where it stands. */
            fun leave(hand: Taken) {
                hand.held = false
                hand.aim = null
                val at = places[hand.id] ?: return
                hand.x.to(at.x + at.width / 2)
                hand.y.to(at.y + at.height / 2)
                if (arranging.sent == null) {
                    desk.show(places)
                    views.values.forEach { it.finishPlacement() }
                }
            }

            fun aim(hand: Taken, to: Move?) {
                if (to === hand.aim) return
                hand.aim = to
                show(hand.id, to)
                haptics?.performHapticFeedback(HapticFeedbackType.SegmentTick)
                scope.launch { hold(remembered = false, hand = hand) }
            }

            /** A finger has a window, and no other finger does anything meanwhile. */
            fun inHand() = arranging.taken?.let { it.held && it.byHand } == true

            fun takeUp(id: PaneId, x: Double, y: Double, byHand: Boolean): Boolean {
                val from = standing
                // A change that is on its way would take the windows from under the hand.
                if (from == null || arranging.sent != null || desk.pending != null || id !in places || inHand()) return false
                desk.arrive(places)
                arranging.taken?.let { old ->
                    if (old.held) leave(old)
                    if (old.id != id) arranging.swinging[old.id] = old
                }
                val (x0, y0) = arranging.handle(id) ?: (desk.pose(id) ?: places.getValue(id)).let { it.x + it.width / 2 to it.y + it.height / 2 }
                arranging.swinging.remove(id)
                val hand = Taken(desk.glides, id, from, rules, doc.revision, x0, y0, byHand).also { it.x.to(x); it.y.to(y) }
                arranging.taken = hand
                haptics?.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                // The apps are covered by pictures of themselves while anything moves, at the size they have.
                scope.launch { hold(hand = hand) }
                return true
            }

            /** One step back while the windows are arranged: what is taken up, and then the handles. */
            fun stepOut() = arranging.taken?.takeIf { it.held }?.let(::leave) ?: arranging.end()

            LaunchedEffect(ask) { ask?.let { if (!it.open && arranging.on && !strip.open) stepOut() else see(it.open) } }
            val far by rememberUpdatedState(onFar)
            LaunchedEffect(strip, arranging) { snapshotFlow { strip.handlesBack || arranging.on }.collect { far(it) } }
            if (arranging.on && (strip.away || covered || standing?.tree !is LayoutNode.Split)) SideEffect { arranging.end() }
            arranging.taken?.let { hand ->
                if (hand.held && (!arranging.on || hand.revision != doc.revision)) SideEffect { leave(hand) }
                if (!hand.held && !hand.x.moving && !hand.y.moving && arranging.sent == null) SideEffect { if (arranging.taken === hand) arranging.taken = null }
            }
            arranging.swinging.filterValues { !it.x.moving && !it.y.moving }.keys.let { if (it.isNotEmpty()) SideEffect { it.forEach(arranging.swinging::remove) } }
            desk.leaving.filterValues { !it.moving }.keys.let { if (it.isNotEmpty()) SideEffect { it.forEach(desk.leaving::remove) } }

            fun resize(next: Standing) {
                desk.remember(current, next)
                scope.launch { place(plans.arrange(doc, next, emptyMap(), null)) }
            }

            /** A tap toggles arrangement. The line at the edge brings back what was put away. */
            fun press(line: Line) {
                val from = standing ?: return
                if (arranging.loose || desk.pending != null) return
                when {
                    line.ref == null -> rules.broughtBack(from)?.let(::resize)
                    !arranging.on -> {
                        desk.arrive(places)
                        arranging.begin()
                    }
                    else -> stepOut()
                }
            }

            val handles = HandleActions(
                take = { id, x, y -> takeUp(id, x, y, byHand = true) },
                move = { x, y ->
                    arranging.taken?.takeIf { it.held && it.byHand }?.let { hand ->
                        if (hand.x.moving) hand.x.to(x) else hand.x.set(x)
                        if (hand.y.moving) hand.y.to(y) else hand.y.set(y)
                        aim(hand, hand.over(x, y))
                    }
                },
                drop = { cancelled -> arranging.taken?.takeIf { it.held && it.byHand }?.let { hand -> hand.aim?.takeUnless { cancelled }?.let { put(hand.id, it) } ?: leave(hand) } },
                press = { id ->
                    val hand = arranging.taken?.takeIf { it.held }
                    val at = places[id]
                    when {
                        at == null || inHand() -> Unit
                        hand == null -> (at.x + at.width / 2 to at.y + at.height / 2).let { (x, y) -> takeUp(id, x, y, byHand = false) }
                        hand.id == id -> hand.aim?.let { put(id, it) } ?: leave(hand)
                        // Of two ways that end the same only one is among the ways. Let go over its middle, it always trades places.
                        else -> (hand.ways.firstOrNull { (it.drop?.outcome as? Outcome.Swap)?.with == id } ?: hand.over(at.x + at.width / 2, at.y + at.height / 2))
                            ?.let { put(hand.id, it) }
                    }
                },
                tap = { x, y -> if (!inHand()) arranging.taken?.takeIf { it.held }?.let { hand -> hand.over(x, y)?.let { put(hand.id, it) } ?: leave(hand) } ?: arranging.end() },
                turn = { by -> arranging.taken?.takeIf { it.held }?.let { hand -> aim(hand, hand.turned(by)) } },
                put = { id, move -> if (!inHand()) put(id, move) },
                done = { if (!inHand()) stepOut() },
            )

            if (!car) BackHandler(!covered && arranging.on) { stepOut() }

            /** [from]: out of this set, by its icon there. */
            fun take(app: DeskApp, x: Double, y: Double, from: Int? = null): Carry? {
                if (strip.bare) return null
                val pane = app.content
                scope.launch { pictures.take(views, places, shared) }
                val far = strip.run.target > 0 && plan.upright
                if (far) strip.run.to(0.0)
                pictured = true
                return Carry(desk.glides, pane, doc.paneIdFor(pane), rules, standings, x, y, far, from).also {
                    it.x.to(x - Carry.ASIDE)
                    it.y.to(y - Carry.ABOVE)
                    carry = it
                }
            }

            /** A drop into Apps is a single edit, even if the hand passed other sets on its way. */
            fun removePreview(key: Int) {
                val last = sets.singleOrNull()?.takeIf { it.id == key }?.let(::membersOf)?.singleOrNull()
                if (last != null) send(EditIntent.CloseApp(last.id, doc.revision))
                else send(EditIntent.CloseSet(key, doc.revision))
            }

            /** Only an explicit choice on the window sheet can close a shared app in all its sets. */
            fun closeWindow(key: Int?, id: PaneId) {
                if (!strip.acceptsPickerInput || id !in content) return
                if (id in shared) {
                    val set = key ?: plans.existingSet(doc, id) ?: return
                    send(ShellIntent.OpenSheet(Sheet.Window(set, id, name(id), doc.revision)))
                } else send(EditIntent.CloseApp(id, doc.revision))
            }

            fun saveOrder(key: Int, to: Int) {
                val proposed = strip.order
                propose(EditIntent.MoveSet(key, to, doc.revision)) {
                    if (strip.order === proposed && strip.lifted?.held != true) {
                        strip.follow(latestDoc.allSets.map { it.id }, latestDoc.sets.current, !still)
                    }
                }
            }

            fun moveSet(key: Int, to: Int) {
                if (!strip.acceptsPickerInput || key !in strip.order || to !in strip.order.indices || strip.index(key) == to) return
                strip.reorder(key, to)
                strip.show(key, plan)
                saveOrder(key, to)
            }

            /** Taken up with the knob: turning goes through the sets, a press puts it there, and Back puts it back. */
            var byKnob by remember(desk) { mutableStateOf<DeskApp?>(null) }

            fun put(app: DeskApp, key: Int?) {
                byKnob = null
                val id = doc.paneIdFor(app.content)
                val from = key?.let(standings::get)
                if (key == null || from == null) return send(EditIntent.NewSet(app.content, shown = false))
                if (id in from.tree.leaves()) return
                val seat = rules.seat(from, id)
                if (seat.outcome is Outcome.Instead) return onFull()
                val next = seat.next
                desk.remember(key, next)
                send(plans.arrange(doc, next, mapOf(id to app.content), key).copy(moved = id))
            }

            if (!car) BackHandler(!covered && strip.handlesBack) { if (byKnob != null) byKnob = null else see(false) }
            if (byKnob != null && !strip.open) SideEffect { byKnob = null }

            /** Remove a window from one set and keep its app open. */
            fun takeOut(key: Int, id: PaneId) {
                scope.launch {
                    if (key == current) hold()
                    propose(EditIntent.TakeOut(id, key, doc.revision)) {
                        if (key == current && carry?.held != true) views.values.forEach { it.finishPlacement() }
                    }
                }
            }

            fun drop(hand: Carry, cancelled: Boolean) {
                if (!hand.held) return
                val expanded = strip.placingIn
                val aim = hand.aim.takeUnless { cancelled }
                if (expanded != null && (aim?.set != expanded || aim.next == null)) return cancelCarry(hand)
                hand.held = false
                // Retain the preview until the editor supplies the new layout, even for a quick release mid-zoom.
                if (expanded == null) hand.aim = null else pictured = false
                hand.on.to(0.0)
                if (strip.roll.value > strip.most(plan)) strip.roll.to(strip.most(plan))
                val next = aim?.next
                if (aim != null && aim.out) {
                    takeOut(aim.set!!, hand.id)
                    scope.launch {
                        delay(if (aim.set == current && !still) SETTLED_MS else 0)
                        if (carry == null || carry === hand) pictured = false
                    }
                    return
                }
                if (aim == null || (aim.set != null && next == null)) {
                    pictured = false
                    return
                }
                if (next == null) {
                    pictured = false
                    if (aim.before == null) strip.roll.to(strip.most(plan, carrying = true))
                    propose(EditIntent.NewSet(hand.content, shown = false, from = hand.from, before = aim.before, shownRevision = doc.revision)) {
                        if (carry?.held != true && strip.roll.target > strip.most(plan)) strip.roll.to(strip.most(plan))
                    }
                    return
                }
                aim.set?.let { desk.remember(it, next) }
                scope.launch {
                    if (aim.set == current) hold(listOf(hand.id))
                    propose(plans.arrange(doc, next, mapOf(hand.id to hand.content), aim.set).copy(
                        moved = hand.id, from = hand.from, visit = expanded != null,
                    )) {
                        if (expanded != null && carry === hand && strip.placingIn == expanded) cancelCarry(hand)
                        if (aim.set == current && carry?.held != true) views.values.forEach { it.finishPlacement() }
                    }
                    if (expanded == null) {
                        // Its windows get their new size under the picture, which goes when they are ready.
                        delay(if (aim.set == current && !still) SETTLED_MS else 0)
                        if (carry == null || carry === hand) pictured = false
                    }
                }
            }

            // What is handed on below are lambdas. A reference to one of the functions above equals the one before it, whichever document that
            // had, so Compose would keep the old one.
            Box(Modifier.size((model.widthDp * scale).toFloat().dp, (model.heightDp * scale).toFloat().dp).clipToBounds()) {
                // Everything is where it is on the display, whichever way the language runs, and the hands look for it there.
                CompositionLocalProvider(
                    LocalDensity provides inner, LocalDeskDirection provides LocalLayoutDirection.current, LocalLayoutDirection provides LayoutDirection.Ltr,
                    LocalResizeViews provides views, LocalAppNames provides apps.names,
                ) {
                    val openApps = apps.all.filter { it.open }
                    val hands = Hands(
                        strip, plan, run, model.rail.bounds, openApps to openColumns(run, LocalDensity.current.fontScale),
                        visit = ::visit, reordered = ::saveOrder, take = ::take,
                        carried = { hand -> hand.over(strip, plan, listOf(newSetAt(plan, run)), run.view).let { if (!(it?.sameAs(hand.aim) ?: (hand.aim == null))) { hand.aim = it; haptics?.performHapticFeedback(HapticFeedbackType.SegmentTick) } else hand.aim = it } },
                        pull = ::pullOut, pulled = ::pulled, out = onPage, places = remember(model) { edgePlaces(model.rail.bounds, model.rail.vertical) },
                        remove = { removePreview(it) }, drop = ::drop, members = sets.associate { it.id to membersOf(it) }, glides = desk.glides, tick = { haptics?.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) },
                        undo = edge.undo,
                    )
                    val hand = carry
                    val aim = hand?.aim?.takeIf { hand.held || strip.placingIn != null }
                    val lifted = strip.lifted
                    if (hand != null) {
                        LaunchedEffect(hand, strip.open) {
                            rollWhile({ hand.held && strip.open }) { seconds ->
                                if (hands.rollBy(hand.fingerX, hand.fingerY, seconds)) hands.carried(hand)
                            }
                        }
                        if (!strip.open && strip.placingIn == null && hand.held) SideEffect { cancelCarry(hand) }
                        if (!hand.held && !hand.on.moving && strip.placingIn == null) SideEffect { carry = null }
                    }
                    if (lifted != null && !lifted.held && !lifted.moving) SideEffect { strip.lifted = null }
                    val away = strip.away
                    // A drawer has already followed the finger. Let the empty grid recede behind it
                    // without scaling the incoming window down to a set preview on release.
                    val fromEdge = strip.leaving && strip.opening == null
                    // A lone set has nothing to pass over. Keep its live windows, including a just-resized last app.
                    val asPicture = strip.placingIn != null || pictured || (doc.fullscreen != null && strip.seen) ||
                        (lifted != null && (sets.size > 1 || !lifted.held && lifted.removing))
                    Desktop(Modifier.fillMaxSize().setHands(hands)) {
                        // What may be wanted next goes on out of sight, at the size it had.
                        val seen = remember(desk) { mutableMapOf<PaneId, PaneModel>() }
                        // A route and what plays go on, wherever their app is.
                        val busy = listOfNotNull(edge.turn?.packageName, edge.playing?.packageName)
                        val parked = remember(model, standing, busy, pictures.limited, pauseWhenHidden) {
                            model.panes.forEach { seen[it.id] = it }
                            val active = doc.openPanes.filter { it.content.key in busy }.map { it.id }
                            val near = if (pictures.limited) active else active + doc.layout.ids + doc.lastSet?.layout?.ids.orEmpty() +
                                standing?.tucked?.lastOrNull()?.ids.orEmpty() + listOfNotNull(doc.sets.resting.lastOrNull()?.id)
                            // Without an off-screen view, WindowHost suspends the display and keeps its task for the return.
                            environment.mapper.outOfSight(doc, profile, seen).filter {
                                it.id in near && (it.kind as? PaneKind.App)?.packageName !in pauseWhenHidden
                            }
                        }
                        (parked + if (bare) emptyList() else model.panes).forEach { pane ->
                            key(pane.id.value) {
                                DeskWindow(
                                    pane, model, state, environment, desk, send, parked = pane in parked, switchedSets = switchedSets, covered = covered,
                                    last = { pictures[pane.id, pane.bounds] },
                                    far = if (away && !fromEdge) Far(strip, plan, covered = asPicture) else null,
                                )
                            }
                        }
                        for (id in desk.leaving.keys) if (id !in places) key(id.value, "leaving") { ComingWindow(id, content[id], desk, model.content, pictures[id], environment.images) }
                        val arranged = arranging.on || arranging.out.moving || arranging.out.value > 0
                        if (arranged && !away) {
                            val ways = remember(standing, rules) { HashMap<PaneId, List<Move>>() }
                            Handles(
                                desk, places, model.content, { content[it] }, { id -> ways.getOrPut(id) { standing?.let { waysOf(rules, it, id) }.orEmpty() } },
                                { _, way -> way.drop?.outcome?.words(resources, name = ::name) ?: resources.getString(R.string.desk_away) },
                                environment.images, if (car) Dash.CAR_TARGET.value.toDouble() else Dash.TARGET.value.toDouble(), handles,
                            )
                        }
                        desk.run?.coming?.forEach { id ->
                            if (id !in places) key(id.value, "coming") { ComingWindow(id, content[id], desk, model.content, pictures[id], environment.images) }
                        }
                        if (standing != null && !away) {
                            val target = if (car) Dash.CAR_TARGET else LINE_TARGET
                            val back = standing.tucked.lastOrNull()?.ids.orEmpty().joinToString(transform = ::name)
                            rules.lines(standing).forEach { line ->
                                key(line.ref ?: "edge", desk.dividerGeneration) {
                                    DeskLine(
                                        line, rules, standing, desk, target,
                                        when {
                                            line.ref == null -> stringResource(R.string.desk_back, back)
                                            arranging.on -> stringResource(R.string.desk_done)
                                            else -> stringResource(R.string.desk_arrange)
                                        },
                                        enabled = !arranging.loose, haptics, onRest = { run, to -> rest(run, to) }, onTap = { press(line) }, arranging = arranging.on && line.ref != null,
                                        nextSize = if (arranging.on && line.ref != null) ({
                                            rules.further(standing, line)?.let { resize(it.next) }
                                        }) else null,
                                        state = if (arranging.on && line.ref != null) remember(line, standing) { sizeOf(rules, standing, line)?.words(resources, name = ::name) } else null,
                                    )
                                }
                            }
                        }
                        arranging.taken?.takeIf { it.held && !away }?.let { hand ->
                            val to = hand.aim
                            val words = when {
                                to == null -> resources.getString(R.string.desk_place, name(hand.id)).takeUnless { hand.byHand }?.let { it to null }
                                to.drop == null -> resources.getString(R.string.desk_away) to null
                                else -> to.drop.outcome.words(resources, name = ::name) to to.drop.lack?.words(resources, ::name)
                            }
                            if (words != null) HandleWords(desk, hand, words, model.content)
                        }
                        if (away) {
                            // One that is not on screen is its last picture. The one in the hand lies over the others.
                            if (!bare) for (key in strip.keys.sortedBy { it == lifted?.key }) {
                                if (key == current && !asPicture) continue
                                val over = aim?.takeIf { it.set == key && it.next != null }
                                val at = over?.next ?: standings[key]
                                key(key) {
                                    // A returning preview starts at the current split, even if it was
                                    // resized while the picker was closed. Only retarget a visible plate.
                                    val plate = remember(desk) { Plate(desk.glides) }
                                    // Only a held placement or the saved set can change this picture.
                                    // A rejected edit publishes no document to roll a speculative change back.
                                    remember(at, rules) {
                                        at?.let { plate.settle(rules.places(it), !still && plate.poses.isNotEmpty() && lifted?.key != key) }
                                        plate
                                    }
                                    SetPicture(
                                        plate, { if (it == hand?.id) hand.content else content[it] }, pictures, environment.images, plan, strip, key,
                                        mine = hand?.id?.takeIf { over != null },
                                    )
                                }
                            }
                            Box(Modifier.layoutId(model.content).pointerInput(Unit) { detectTapGestures { see(false) } })
                        }
                        // It takes many frames' time to make, so it is made once, while nothing moves, and stays, out of sight while it is
                        // closed. Then it follows what it shows only when nothing moves either.
                        val version = remember(doc, apps, plan) { Any() }
                        var calm by remember { mutableStateOf<Any?>(null) }
                        if (calm !== version) LaunchedEffect(version) {
                            snapshotFlow { strip.away || desk.run != null }.collectLatest { moves ->
                                if (moves) return@collectLatest
                                delay(CALM_MS)
                                calm = version
                            }
                        }
                        val shown = remember { Shown() }
                        val visible = strip.seen
                        val interactive by remember(strip) { derivedStateOf { strip.acceptsPickerInput } }
                        if (visible || (calm === version && shown.version !== version)) {
                            val plates = remember(sets, aim, hand, content) { sets.associate { set -> set.id to seenIn(set, aim, hand, content) } }
                            val stands = remember(standings, rules) { standings.mapNotNull { (key, now) -> now?.let { key to placesIn(it) } }.toMap() }
                            shown.version = version
                            shown.sets = remember(plan, run, apps, alone, sets, current, plates, hand, way, stands) {
                                SetsSeen(plan, run, apps, if (alone) emptyList() else sets, current, plates, hand, way.takeIf { alone }, stands)
                            }
                        }
                        val latest by rememberUpdatedState(
                            SetActions(
                                visit = { key -> if (strip.acceptsPickerInput) byKnob?.let { put(it, key) } ?: visit(key) },
                                closeSet = { if (strip.acceptsPickerInput) removePreview(it) },
                                closeWindow = { key, id -> closeWindow(key, id) },
                                app = { app, origin -> open(app.content, origin) },
                                addHere = { app, origin -> open(app.content, origin, addHere = true) },
                                takeOut = { key, id -> if (strip.acceptsPickerInput) takeOut(key, id) },
                                options = { key, id -> if (strip.acceptsPickerInput) send(ShellIntent.OpenSheet(Sheet.Window(key, id, name(id), doc.revision))) },
                                closeApp = { app -> closeWindow(null, doc.paneIdFor(app.content)) },
                                insert = { before ->
                                    if (!strip.acceptsPickerInput) return@SetActions
                                    val app = byKnob
                                    if (app == null) strip.insertBefore = before
                                    else {
                                        send(EditIntent.NewSet(app.content, shown = false, before = before, shownRevision = doc.revision))
                                        byKnob = null
                                    }
                                },
                                newSet = {
                                    if (!strip.acceptsPickerInput) return@SetActions
                                    byKnob?.let { return@SetActions put(it, null) }
                                    strip.insertBefore = strip.order.getOrNull(strip.index(current) + 1)
                                    strip.picking = !strip.picking
                                    strip.listing = false
                                },
                                list = { open ->
                                    if (!strip.acceptsPickerInput) return@SetActions
                                    strip.picking = false
                                    strip.listing = open
                                    strip.rows.set(0.0)
                                    strip.run.to(if (open) 0.0 else minOf(run.sets, run.end))
                                },
                                sets = { if (strip.acceptsPickerInput) strip.run.to(0.0) },
                                holdApp = { if (strip.acceptsPickerInput && !strip.bare) byKnob = it },
                                // Held on a set, it goes one place down, and from the last to the first.
                                holdSet = { key -> moveSet(key, (strip.index(key) + 1) % strip.order.size) },
                                moveSet = { key, to -> moveSet(key, to) },
                            ),
                        )
                        val taken = byKnob
                        val actions = remember(taken) { SetActions.of(taken) { latest } }
                        // It stays composed out of sight, and the knob must not stay in there with it.
                        var inside by remember { mutableStateOf(false) }
                        val focus = LocalFocusManager.current
                        LaunchedEffect(interactive) { if (!interactive && inside) focus.clearFocus(force = true) }
                        shown.sets?.let {
                            SetView(
                                strip, it, environment.images, actions, if (car) Dash.CAR_TARGET.value.toDouble() else AppRun.SHUT,
                                systemControls,
                                if (visible) Modifier.zIndex(if (fromEdge) -2f else 0f).onFocusChanged { inside = it.hasFocus }
                                    // Leave unclaimed space to the tap-to-dismiss layer while the grid is open.
                                    .then(if (interactive) Modifier else Modifier.pickerTouches(strip))
                                else Modifier.onFocusChanged { inside = it.hasFocus }.clearAndSetSemantics { }.outOfReach().layout { measurable, constraints ->
                                    val view = measurable.measure(constraints)
                                    layout(view.width, view.height) { view.place(0, -2 * view.height) }
                                },
                            )
                        }
                        pull?.let { out ->
                            if (!out.held && out.by.target == 0.0 && !out.by.moving) SideEffect { pull = null }
                            // A rejected launch never gets a window to replace the drag preview.
                            if (!out.held) LaunchedEffect(out) {
                                delay(REFUSED_MS)
                                if (pull === out && out.id !in standsNow) out.by.to(0.0)
                            }
                            val hint = if (out.edit is EditIntent.NewSet && !bare) stringResource(R.string.sets_new) else null
                            PulledWindow(out, environment.images, hint)
                        }
                        if (hand != null) HandIcon(hand, environment.images, wordsOf(aim, resources) { if (it == hand.id) named(hand.content) else name(it) }, model.content)
                        val backToDesk = covered || strip.handlesBack || arranging.on
                        val buttons = edge.copy(
                            open = strip.setsOpen || edge.open,
                            back = edge.back && (backToDesk || edge.canReturn || edge.backApp != null || doc.fullscreen != null),
                            backApp = edge.backApp.takeUnless { backToDesk },
                            last = if (edge.back) emptyList() else edge.last,
                        )
                        DeskEdge(
                            buttons, model.rail.bounds, model.rail.vertical, environment.images,
                            onPress = { place ->
                                when (place) {
                                    EdgePlace.APPS -> if (edge.open) onEdge(place) else see(!strip.open)
                                    EdgePlace.LAST -> if (!edge.back) doc.lastSet?.let { visit(it.id) } else if (strip.handlesBack && !covered) see(false) else onEdge(place)
                                    EdgePlace.TURN -> edge.turn?.let { action(PaneContent.App(it.packageName, it.label)) }
                                    EdgePlace.PLAY -> edge.playing?.takeIf { it.call }?.let { action(PaneContent.App(it.packageName, apps.names[it.packageName])) } ?: onEdge(place)
                                    EdgePlace.NOW, EdgePlace.TALK -> {
                                        if (strip.open) see(false)
                                        onEdge(place)
                                    }
                                }
                            },
                            onUndo = { undo?.let { offer -> scope.launch { place(EditIntent.TakeBack(offer)) } } },
                            bare = strip.bare, onChoosePlayer = { send(ShellIntent.OpenSheet(Sheet.Players)) },
                        )
                    }
                }
            }
        }
    }
}

/** Another part of the app asks for the set view ([open]) or for it to go. */
class DeskAsk(val open: Boolean)

/** The apps of [set] as its icons show them: with the one in the hand once it is over it. */
private fun seenIn(set: AppSet, aim: Aim?, hand: Carry?, content: Map<PaneId, PaneContent>): List<Member> {
    val here = aim?.takeIf { it.set == set.id } ?: return membersOf(set)
    if (here.out) return membersOf(set).filter { it.id != hand?.id }
    val next = here.next ?: return membersOf(set)
    return next.tree.leaves().mapNotNull { id -> (if (id == hand?.id) hand.content else content[id])?.let { Member(id, it) } }
}

private fun membersOf(set: AppSet): List<Member> =
    set.members.filter { it.content != PaneContent.Empty }.map { Member(it.id, it.content) }

/** What [line] stands at now. */
private fun sizeOf(rules: Arranger, standing: Standing, line: Line): Outcome? = rules.rests(standing, line).firstOrNull { it.brink == null && kotlin.math.abs(it.at - line.at) < 1 }?.outcome

private fun wordsOf(aim: Aim?, res: android.content.res.Resources, name: (PaneId) -> String): Pair<String, String?>? = when {
    aim == null -> null
    aim.out -> res.getString(R.string.sets_out) to null
    aim.set == null -> res.getString(R.string.sets_new) to null
    aim.outcome == null -> (aim.lack?.words(res, name) ?: res.getString(R.string.sets_already)) to null
    else -> aim.outcome.words(res, name = name) to aim.lack?.words(res, name)
}

/** While [on], [step] with the time since the last frame. */
private suspend fun rollWhile(on: () -> Boolean, step: (Double) -> Unit) {
    var last = withFrameNanos { it }
    while (on()) withFrameNanos { now ->
        step(((now - last) / 1e9).coerceAtMost(0.05))
        last = now
    }
}

/** A window against the edge slides out of it. An interior window opens in its own space, clear of its neighbours. */
internal fun RailModel.entering(r: RectDp): RectDp {
    val touches = when (dock) {
        DockPosition.START -> r.x <= bounds.right + 1
        DockPosition.END -> r.right >= bounds.x - 1
        DockPosition.BOTTOM -> r.bottom >= bounds.y - 1
    }
    return if (touches) beyond(r) else r.centred(r.width * 0.9, r.height * 0.9)
}

/** The same place, moved out of sight past Autobahn's edge. */
internal fun RailModel.beyond(r: RectDp): RectDp = when (dock) {
    DockPosition.START -> r.copy(x = bounds.right - r.width - 8)
    DockPosition.END -> r.copy(x = bounds.x + 8)
    DockPosition.BOTTOM -> r.copy(y = bounds.y + 8)
}

private val LINE_TARGET = 60.dp

/** An edit the document takes shows long before this, also behind the pictures the apps are resized under. */
private const val REFUSED_MS = 2_000L
private const val SETTLED_MS = 420L

/** So long after the last movement or edit, another is not likely to have begun already. */
private const val CALM_MS = 700L

/** What the set view was given last, and which [version] of it. */
private class Shown {
    var version: Any? = null
    var sets: SetsSeen? = null
}

/** Places each child at exactly the pixels of the rectangle that is its `layoutId`, so neighbours share their edges. */
@Composable
internal fun Desktop(modifier: Modifier, content: @Composable () -> Unit) = Layout(content, modifier) { measurables, constraints ->
    val d = density.toDouble()
    val placed = measurables.map { m ->
        val id = m.layoutId
        val rect = (id as? ParkedAt)?.rect ?: id as? RectDp
        if (rect == null) m.measure(Constraints.fixed(constraints.maxWidth, constraints.maxHeight)) to IntOffset.Zero
        else {
            val px = rect.toPx(d)
            m.measure(Constraints.fixed(maxOf(0, px.width), maxOf(0, px.height))) to
                    IntOffset(px.left, if (id is ParkedAt) px.top - 2 * constraints.maxHeight else px.top)
        }
    }
    layout(constraints.maxWidth, constraints.maxHeight) { placed.forEach { (placeable, at) -> placeable.place(at) } }
}
