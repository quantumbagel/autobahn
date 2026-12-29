// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.arrange.Line
import dev.quantumbagel.autobahn.core.arrange.Outcome
import dev.quantumbagel.autobahn.core.arrange.Rest
import dev.quantumbagel.autobahn.core.arrange.Seat
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.AppSet
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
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
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.TextScaling
import dev.quantumbagel.autobahn.theme.androidFontScale
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.animationsOn
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * The one dashboard renderer: the windows of the set on screen, the lines between them and Autobahn's edge, on [profile], at the
 * rectangles `:core`'s solver computed. The phone, the car display and the preview all draw this. It keeps the profile's shape and
 * scales to the space it is given.
 *
 * The apps of the last set, those the edge brings back, and the ones that guide or play stay composed out of sight, so they go on and are
 * there at once. The others sleep: Android keeps them as it keeps any app in the background, and they come back behind their last picture. Apps are laid out once,
 * when something has been decided; until then their windows are only drawn elsewhere ([Desk]).
 *
 * Not [interactive], it is a picture: nothing in it can be pressed, focused or found by an accessibility service.
 */
@Composable
fun DeskSurface(
    state: DashboardState,
    profile: DisplayProfile,
    environment: DashboardEnvironment,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    edge: EdgeState = EdgeState(),
    apps: DeskApps = DeskApps(),
    car: Boolean = false,
    /** Something else asks for the set view, or for it to go: counted, so that each asks once. */
    ask: DeskAsk? = null,
    /** An app that isn't one for a window: true when it was seen to. */
    onOwn: (String) -> Boolean = { false },
    onEdge: (EdgePlace) -> Unit = {},
    onPage: (EdgePlace) -> Boolean = { false },
    /** The set view opened or closed, whoever did it. */
    onFar: (Boolean) -> Unit = {},
    onUndo: () -> Unit = {},
    memory: DeskMemory = remember { DeskMemory() },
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
        sets.associate { set -> set.id to plans.standing(doc, set, rules, profile)?.let { desk.standing(set.id, it) } }
    }
    val current = doc.sets.current
    val standing = standings[current]
    val send by rememberUpdatedState(if (interactive) onIntent else { _: HomeIntent -> })
    val palette = state.palette
    val views = remember { mutableStateMapOf<PaneId, AppPaneController>() }
    val scope = rememberCoroutineScope()
    val still = !interactive || !state.motionAllowed || !animationsOn()
    val plan = remember(model) { FarPlan(model.content, model.rail.dock) }
    val bare = doc.layout.isBare
    val run = remember(plan, apps, bare) { AppRun(plan, apps.all, apps.first, sets = !bare, HEAD_DP) }

    LaunchedEffect(desk, still) {
        desk.glides.scale = if (still) 0f else coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        desk.glides.run()
    }
    val places = remember(model) { model.panes.associate { it.id to it.bounds } }
    // Before the first frame that has the new document, so nothing is ever drawn where it no longer belongs.
    var pull by remember(desk) { mutableStateOf<Pull?>(null) }
    remember(desk, doc.revision, places) {
        val visited = strip.current != current && desk.ready && !strip.atOnce
        strip.follow(sets.map { it.id }, current, !still)
        // Another set stands as it stood. What moves is the strip.
        desk.settle(places, animate = !still && desk.ready && !visited) { id, r -> pull?.takeIf { it.id == id }?.rect ?: model.rail.beyond(r) }
        pull?.takeIf { !it.held && it.id in places }?.let { pull = null }
        doc.revision
    }
    // The apps lose their surfaces a moment after this. Nothing waits for it.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { scope.launch { pictures.take(views) { places[it]?.width } } }
    val line = desk.run
    if (line != null && !line.held && !line.at.moving && desk.pending == null) SideEffect { desk.arrive(places) }
    val pending = desk.pending
    if (pending != null) LaunchedEffect(pending) {
        delay(REFUSED_MS)
        desk.refused()
    }
    LaunchedEffect(strip) { snapshotFlow { strip.zoom.moving || strip.focus.moving }.collect { if (!it) strip.sweep() } }

    AutobahnTheme(palette) {
        BoxWithConstraints(
            modifier.then(if (interactive) Modifier else Modifier.clearAndSetSemantics { }.outOfReach()).background(palette.background.toColor()),
            contentAlignment = Alignment.Center,
        ) {
            val byWidth = maxWidth.value / model.widthDp.toFloat()
            val byHeight = if (constraints.hasBoundedHeight) maxHeight.value / model.heightDp.toFloat() else byWidth
            val scale = minOf(byWidth, byHeight).takeIf { it.isFinite() && it > 0f } ?: 1f
            val outer = LocalDensity.current
            val textScale = TextScaling.effective(doc.theme.textScale, androidFontScale())
            val inner = remember(outer.density, scale, textScale) { Density(outer.density * scale, textScale) }
            val haptics = LocalHapticFeedback.current.takeUnless { car }
            val resources = LocalResources.current
            val content = remember(doc) { doc.openPanes.associate { it.id to it.content } }
            fun named(it: PaneContent) = it.named(apps.names)
            fun name(id: PaneId) = content[id]?.let(::named).orEmpty()

            /** The apps on screen, and those that [come], get another size behind a picture of the old one, which stays until they are ready. */
            suspend fun hold(come: Collection<PaneId> = emptyList()) = coroutineScope {
                // What leaves now is seen again as it looked, when something brings it back.
                launch { pictures.take(views) { places[it]?.width } }
                views.toMap().map { (id, view) ->
                    // A picture that covers it already stays the one there is.
                    if (!view.isCovered) places[id]?.let { desk.pictured[id] = it } ?: desk.pictured.remove(id)
                    async { if (id in places || id in come) view.prepareResize(animate = !still) }
                }.awaitAll()
            }

            fun rest(r: LineRun, to: Rest) {
                desk.remember(current, to.next)
                if (to.next.tree == r.from.tree) return
                val next = plans.arrange(doc, to.next, emptyMap(), null)
                scope.launch {
                    hold(to.next.tree.leaves())
                    send(next)
                }
            }

            /** The set that is left goes along as a picture, so that is taken first. The movement doesn't wait for it. */
            fun visit(key: Int, speed: Double = 0.0) {
                if (key == strip.current) return strip.near()
                desk.arrive()
                strip.visit(key, speed)
                scope.launch {
                    pictures.take(views) { places[it]?.width }
                    send(EditIntent.VisitSet(key))
                }
            }

            /** To an app wherever it is: here, in the set that has it, or, if none has, beside what is here. */
            fun open(app: PaneContent) {
                if (strip.picking) {
                    val alone = sets.firstOrNull { set -> set.layout.panes.singleOrNull()?.id == doc.paneIdFor(app) }
                    strip.picking = false
                    if (alone != null) return visit(alone.id)
                    scope.launch {
                        pictures.take(views) { places[it]?.width }
                        hold(listOf(doc.paneIdFor(app)))
                        send(EditIntent.NewSet(app))
                        strip.near()
                    }
                    return
                }
                when (val going = plans.going(doc, app, profile, memory)) {
                    null -> strip.near()
                    is EditIntent.VisitSet -> visit(going.set)
                    else -> {
                        strip.near()
                        scope.launch {
                            hold(listOf(doc.paneIdFor(app)))
                            send(going)
                        }
                    }
                }
            }

            /** What the edge says of an app, taken hold of. */
            fun pullOut(place: EdgePlace): Pull? {
                val pkg = when (place) {
                    EdgePlace.NOW -> edge.message
                    EdgePlace.TURN -> edge.turn?.packageName
                    EdgePlace.PLAY -> edge.playing?.packageName
                    else -> null
                } ?: return null
                val app = PaneContent.App(pkg, HostingMode.EMBEDDED, apps.all.firstOrNull { it.key == pkg }?.label)
                val id = doc.paneIdFor(app)
                val from = standing
                val seat = if (from == null) null else rules.seat(from, id)
                val at = seat?.let { rules.places(it.next)[id] }
                val next = seat ?: Seat(rules.standing(LayoutNode.Leaf(id)), Outcome.Only(listOf(id)))
                return Pull(desk.glides, plan, app, id, next, if (at == null) plan.long * 0.5 else if (plan.upright) at.width else at.height).also { pull = it }
            }

            fun pulled(hand: Pull, speed: Double, cancelled: Boolean) {
                val alone = if (cancelled) null else hand.drop(speed)
                hand.held = false
                if (alone == null) return hand.by.to(0.0, minOf(0.0, speed))
                // It goes on from where the finger left it, as a window.
                if (alone || standing == null) {
                    strip.atOnce = true
                    scope.launch {
                        pictures.take(views) { places[it]?.width }
                        hold(listOf(hand.id))
                        send(EditIntent.NewSet(hand.content))
                    }
                    return
                }
                desk.remember(current, hand.seat.next)
                scope.launch {
                    hold(listOf(hand.id))
                    send(plans.arrange(doc, hand.seat.next, mapOf(hand.id to hand.content), null))
                }
            }

            fun see(on: Boolean) {
                if (!on) return strip.near()
                desk.arrive()
                strip.afar(plan)
                scope.launch { pictures.take(views) { places[it]?.width } }
            }
            LaunchedEffect(ask) { ask?.let { see(it.open) } }
            val far by rememberUpdatedState(onFar)
            LaunchedEffect(strip) { snapshotFlow { strip.open }.collect { far(it) } }
            
            var asked by remember(desk) { mutableStateOf<Asked?>(null) }
            asked?.let { if (it.revision != doc.revision || strip.away || edge.open) SideEffect { it.leaving = true } }

            /** A line that was pressed: again, and it is let go of. */
            fun ask(line: Line) {
                val from = standing ?: return
                asked?.takeIf { !it.leaving }?.let {
                    it.leaving = true
                    if (it.line.ref == line.ref) return
                }
                val choices = sizeChoices(rules, from, line, { it.words(resources, ::name) }, resources.getString(R.string.desk_swap_two))
                val target = if (car) Dash.CAR_TARGET.value.toDouble() else AppRun.SHUT
                asked = Asked(line, sizesAt(choices.size, places.values, plan, target), choices, doc.revision)
            }

            fun choose(choice: SizeChoice) {
                asked?.leaving = true
                if (choice.on) return
                desk.remember(current, choice.next)
                scope.launch {
                    hold(choice.next.tree.leaves())
                    send(plans.arrange(doc, choice.next, emptyMap(), null))
                }
            }

            if (interactive && !car) BackHandler(asked?.leaving == false) { asked?.leaving = true }

            var carry by remember(desk) { mutableStateOf<Carry?>(null) }
            // From taking an app up until its windows stand still, the set on screen is a picture too.
            var pictured by remember(desk) { mutableStateOf(false) }
            val plates = remember(desk) { mutableStateMapOf<Int, Plate>() }

            fun take(app: DeskApp, x: Double, y: Double): Carry? {
                if (app.own) return null
                val pane = app.content
                scope.launch { pictures.take(views) { places[it]?.width } }
                val far = strip.run.target > 0 && plan.upright
                if (far) strip.run.to(0.0)
                pictured = true
                return Carry(desk.glides, pane, doc.paneIdFor(pane), rules, standings, x, y, far).also {
                    it.x.to(x - Carry.ASIDE)
                    it.y.to(y - Carry.ABOVE)
                    carry = it
                }
            }

            /** Taken up with the knob: turning goes through the sets, a press puts it there, and Back puts it back. */
            var byKnob by remember(desk) { mutableStateOf<DeskApp?>(null) }

            fun put(app: DeskApp, key: Int?) {
                byKnob = null
                val id = doc.paneIdFor(app.content)
                val from = key?.let(standings::get)
                if (key == null || from == null) return send(EditIntent.NewSet(app.content, shown = false))
                val base = rules.without(from, id)?.takeIf { id in from.tree.leaves() } ?: from
                if (id in base.tree.leaves()) return
                val next = rules.seat(base, id).next
                desk.remember(key, next)
                send(plans.arrange(doc, next, mapOf(id to app.content), key))
            }

            if (interactive && !car) BackHandler(strip.open) { if (byKnob != null) byKnob = null else see(false) }
            if (byKnob != null && !strip.open) SideEffect { byKnob = null }

            fun drop(hand: Carry, cancelled: Boolean) {
                hand.held = false
                val aim = hand.aim.takeUnless { cancelled }
                hand.aim = null
                hand.on.to(0.0)
                val next = aim?.next
                if (aim == null || (aim.set != null && next == null)) {
                    pictured = false
                    return
                }
                if (next == null) {
                    pictured = false
                    send(EditIntent.NewSet(hand.content, shown = false))
                    return strip.roll.to(strip.most(plan) + if ((sets.size + 1) * plan.pitch > plan.cross) plan.pitch else 0.0)
                }
                aim.set?.let { desk.remember(it, next) }
                plates[aim.set]?.settle(rules.places(next), !still)
                scope.launch {
                    if (aim.set == current) hold(listOf(hand.id))
                    send(plans.arrange(doc, next, mapOf(hand.id to hand.content), aim.set))
                    // Its windows get their new size under the picture, which goes when they are ready.
                    delay(if (aim.set == current && !still) SETTLED_MS else 0)
                    pictured = false
                }
            }

            // What is handed on below are lambdas. A reference to one of the functions above equals the one before it, whichever document that
            // had, so Compose would keep the old one.
            Box(Modifier.size((model.widthDp * scale).toFloat().dp, (model.heightDp * scale).toFloat().dp).clipToBounds()) {
                CompositionLocalProvider(LocalDensity provides inner, LocalResizeViews provides views, LocalAppNames provides apps.names) {
                    val openApps = apps.all.filter { it.open }
                    val hands = Hands(
                        strip, plan, run, model.rail.bounds, openApps to openColumns(run, LocalDensity.current.fontScale),
                        visit = ::visit, reordered = { key, to -> send(EditIntent.MoveSet(key, to)) }, take = ::take,
                        carried = { hand -> hand.over(strip, plan, listOf(newSetAt(plan, run))).let { if (!(it?.sameAs(hand.aim) ?: (hand.aim == null))) { hand.aim = it; haptics?.performHapticFeedback(HapticFeedbackType.SegmentTick) } else hand.aim = it } },
                        pull = ::pullOut, pulled = ::pulled, out = onPage, places = remember(model) { edgePlaces(model.rail.bounds, model.rail.vertical) },
                        drop = ::drop, glides = desk.glides, tick = { haptics?.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) },
                    )
                    val hand = carry
                    val aim = hand?.aim
                    val lifted = strip.lifted
                    if (hand != null) LaunchedEffect(hand) { rollWhile({ hand.held }) { seconds -> if (hands.rollBy(hand.fingerX, hand.fingerY, seconds)) hands.carried(hand) } }
                    if (hand != null && !hand.held && !hand.on.moving) SideEffect { carry = null }
                    if (lifted != null && !lifted.held && !lifted.moving) SideEffect { strip.lifted = null }
                    val away = strip.away
                    val asPicture = pictured || lifted != null
                    Desktop(Modifier.fillMaxSize().setHands(hands, interactive)) {
                        // What may be wanted next goes on out of sight, at the size it had.
                        val seen = remember(desk) { mutableMapOf<PaneId, PaneModel>() }
                        // A route and what plays go on, wherever their app is.
                        val busy = listOfNotNull(edge.turn?.packageName, edge.playing?.packageName)
                        val parked = if (interactive) remember(model, standing, busy) {
                            model.panes.forEach { seen[it.id] = it }
                            val near = doc.openPanes.filter { it.content.key in busy }.map { it.id } + doc.layout.ids + doc.lastSet?.layout?.ids.orEmpty() + standing?.back?.leaves().orEmpty() + listOfNotNull(doc.sets.resting.lastOrNull()?.id)
                            environment.mapper.outOfSight(doc, profile, seen).filter { it.id in near }
                        } else emptyList()
                        (parked + if (bare) emptyList() else model.panes).forEach { pane ->
                            key(pane.id.value) {
                                DeskWindow(
                                    pane, model, state, environment, desk, send, interactive, parked = pane in parked, last = { pictures[pane.id] },
                                    far = if (away) Far(strip, plan, covered = asPicture) else null,
                                )
                            }
                        }
                        if (bare && interactive && !away) Nothing(model.content) { see(true) }
                        asked?.let { page ->
                            if (!page.leaving) Box(Modifier.layoutId(model.content).pointerInput(page) { detectTapGestures { page.leaving = true } })
                            key(page) {
                                SizesPage(
                                    page.at, page.choices, plan, if (car) Dash.CAR_TARGET.value.toDouble() else AppRun.SHUT, page.leaving,
                                    onGone = { if (asked === page) asked = null }, { choose(it) },
                                )
                            }
                        }
                        desk.run?.coming?.forEach { id ->
                            if (id !in places) key(id.value, "coming") { ComingWindow(id, content[id], desk, model.content, pictures[id], environment.images) }
                        }
                        if (standing != null && interactive && !away) {
                            val target = if (car) Dash.CAR_TARGET else LINE_TARGET
                            rules.lines(standing).forEach { line ->
                                key(line.ref ?: "edge") {
                                    DeskLine(
                                        line, rules, standing, desk, target, stringResource(R.string.edge_size), enabled = true, haptics,
                                        onRest = { run, to -> rest(run, to) }, onTap = { ask(line) }, asked = asked?.let { !it.leaving && it.line.ref == line.ref } == true,
                                    )
                                }
                            }
                        }
                        if (away) {
                            // One that is not on screen is its last picture. The one in the hand lies over the others.
                            if (!bare) for (key in strip.keys.sortedBy { it == lifted?.key }) {
                                if (key == current && !asPicture) continue
                                val over = aim?.takeIf { it.set == key && it.next != null }
                                val at = over?.next ?: standings[key]
                                val plate = plates.getOrPut(key) { Plate(desk.glides) }
                                remember(at, rules) {
                                    at?.let { plate.settle(rules.places(it), !still && plate.poses.isNotEmpty()) }
                                    plate
                                }
                                key(key) {
                                    SetPicture(
                                        plate, { if (it == hand?.id) hand.content else content[it] }, pictures, environment.images, plan, strip, key,
                                        mine = hand?.id?.takeIf { over != null },
                                    )
                                }
                            }
                            Box(Modifier.layoutId(model.content).pointerInput(Unit) { detectTapGestures { see(false) } })
                        }
                        if (interactive) {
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
                            val seen = strip.seen
                            if (seen || (calm === version && shown.version !== version)) {
                                val plates = remember(sets, aim, hand, content) { sets.associate { set -> set.id to seenIn(set, aim, hand, content) } }
                                shown.version = version
                                shown.sets = remember(plan, run, apps, bare, sets, current, plates, hand) { SetsSeen(plan, run, apps, if (bare) emptyList() else sets, current, plates, hand) }
                            }
                            val latest by rememberUpdatedState(
                                SetActions(
                                    visit = { key -> byKnob?.let { put(it, key) } ?: visit(key) },
                                    closeSet = { send(EditIntent.CloseSet(it)) },
                                    app = { if (!onOwn(it.key)) open(it.content) },
                                    closeApp = { app -> send(EditIntent.CloseApp(doc.paneIdFor(app.content))) },
                                    newSet = {
                                        byKnob?.let { return@SetActions put(it, null) }
                                        strip.picking = !strip.picking
                                        strip.listing = false
                                    },
                                    list = { open ->
                                        strip.picking = false
                                        strip.listing = open
                                        strip.rows.set(0.0)
                                        strip.run.to(if (open) 0.0 else minOf(run.sets, run.end))
                                    },
                                    sets = { strip.run.to(0.0) },
                                    holdApp = { if (!it.own) byKnob = it },
                                    // Held on a set, it goes one place down, and from the last to the first.
                                    holdSet = { key ->
                                        val to = (strip.index(key) + 1) % strip.order.size
                                        strip.reorder(key, to)
                                        strip.show(key, plan)
                                        send(EditIntent.MoveSet(key, to))
                                    },
                                ),
                            )
                            val taken = byKnob
                            val actions = remember(taken) { SetActions.of(taken) { latest } }
                            shown.sets?.let {
                                SetView(
                                    strip, it, environment.images, actions, if (car) Dash.CAR_TARGET.value.toDouble() else AppRun.SHUT,
                                    if (seen) Modifier else Modifier.clearAndSetSemantics { }.outOfReach().layout { measurable, constraints ->
                                        val view = measurable.measure(constraints)
                                        layout(view.width, view.height) { view.place(0, -2 * view.height) }
                                    },
                                )
                            }
                        }
                        pull?.let { out ->
                            if (!out.held && out.by.target == 0.0 && !out.by.moving) SideEffect { pull = null }
                            PulledWindow(out, environment.images, out.seat.outcome.words(resources) { if (it == out.id) named(out.content) else name(it) }, stringResource(R.string.where_alone))
                        }
                        if (hand != null) HandIcon(hand, environment.images, wordsOf(aim, resources) { if (it == hand.id) named(hand.content) else name(it) }, model.content)
                        DeskEdge(
                            if (strip.open) edge.copy(open = true) else edge, model.rail.bounds, model.rail.vertical, environment.images, interactive,
                            onPress = { place ->
                                when (place) {
                                    EdgePlace.APPS -> if (edge.open && !strip.open) onEdge(place) else see(!strip.open)
                                    EdgePlace.LAST -> if (!edge.back) doc.lastSet?.let { visit(it.id) } else if (strip.open) see(false) else onEdge(place)
                                    EdgePlace.TURN -> edge.turn?.let { open(PaneContent.App(it.packageName, HostingMode.EMBEDDED, it.label)) }
                                    EdgePlace.PLAY -> edge.playing?.takeIf { it.call }?.let { open(PaneContent.App(it.packageName, HostingMode.EMBEDDED, apps.names[it.packageName])) } ?: onEdge(place)
                                    EdgePlace.NOW, EdgePlace.TALK -> {
                                        if (strip.open) see(false)
                                        onEdge(place)
                                    }
                                }
                            },
                            onUndo,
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
private fun seenIn(set: AppSet, aim: Aim?, hand: Carry?, content: Map<PaneId, PaneContent>): List<PaneContent> {
    val next = aim?.takeIf { it.set == set.id }?.next ?: return set.layout.shownPanes.map { it.content }.filter { it != PaneContent.Empty }
    return next.tree.leaves().mapNotNull { if (it == hand?.id) hand.content else content[it] }
}

private fun wordsOf(aim: Aim?, res: android.content.res.Resources, name: (PaneId) -> String): Pair<String, String?>? = when {
    aim == null -> null
    aim.set == null -> res.getString(R.string.sets_new) to null
    aim.outcome == null -> res.getString(R.string.sets_already) to null
    else -> aim.outcome.words(res, name) to aim.lack?.words(res, name)
}

/** While [on], [step] with the time since the last frame. */
private suspend fun rollWhile(on: () -> Boolean, step: (Double) -> Unit) {
    var last = withFrameNanos { it }
    while (on()) withFrameNanos { now ->
        step(((now - last) / 1e9).coerceAtMost(0.05))
        last = now
    }
}

/** Nothing is open yet. */
@Composable
private fun Nothing(at: RectDp, onOpen: () -> Unit) {
    val palette = LocalPalette.current
    val words = stringResource(R.string.desk_empty)
    Box(Modifier.layoutId(RectDp(at.x + at.width / 2 - 140, at.y + at.height / 2 - 38, 280.0, 76.0)), contentAlignment = Alignment.Center) {
        Row(
            Modifier.clip(Dash.control).touchPress(remember { MutableInteractionSource() }, onPress = onOpen).keyboardPress(Dash.control, onOpen).padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(24.dp), palette.onSurface.toColor())
            Text(words, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = palette.onSurface.toColor())
        }
    }
}

/** The same place, moved out of sight past Autobahn's edge: where something new comes from. */
internal fun RailModel.beyond(r: RectDp): RectDp = when (dock) {
    DockPosition.START -> r.copy(x = bounds.right - r.width - 8)
    DockPosition.END -> r.copy(x = bounds.x + 8)
    DockPosition.TOP -> r.copy(y = bounds.bottom - r.height - 8)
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
