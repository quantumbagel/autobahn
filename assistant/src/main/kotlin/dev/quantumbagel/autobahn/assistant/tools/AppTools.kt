// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import java.util.Locale
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaSearchResponse
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.PhoneAway
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlaybackChange
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.Player
import dev.quantumbagel.autobahn.assistant.port.PlayerAnswer
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.session.LifecycleAware
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.fact
import dev.quantumbagel.autobahn.assistant.tool.plainId
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.code
import dev.quantumbagel.autobahn.vehicle.policy.sentence
import dev.quantumbagel.autobahn.vehicle.signals.Freshness
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Installed apps and what Autobahn can honestly do with each on this device. */
class InstalledAppsTool(private val catalog: AppCatalogPort) : Tool {
    override val name = "installed_apps"
    override val plain = PlainWords("I looked at the apps on the phone.", "looking at the apps")
    override val outsideText = OutsideText.NAMES
    override val description =
        "List installed apps and what Autobahn can really do with each here (can_do): run_in_pane is the real app running, shortcut_only is not; browse_media and operate_ui are named where they work. allowed names what the person already allowed. A long list is cut short: give a query to find an app that isn't in it."
    override val params =
        listOf(Param("query", ParamType.STRING, "An app's name, or part of it. Every installed app is searched.", required = false))
    override val capability = ToolCapability.APP_CATALOG
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("can_do", "allowed", "not_listed")
    override val outsideFields = setOf("label")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val q = args.string("query")?.trim()?.lowercase()?.ifEmpty { null }
        val found = catalog.installed().filter { q == null || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
        // The app of exactly that name must not be the one that is cut off.
        val apps = found.sortedByDescending { q != null && (it.label.lowercase() == q || it.packageName.lowercase() == q) }.take(MOST)
        val more = found.size - apps.size
        val items = apps.map { app ->
            val canDo = buildList {
                when {
                    app.hostingModes.any { it.presentation.isIndependentApp } -> add("run_in_pane")
                    HostingMode.MIRROR in app.hostingModes -> add("mirror_only")
                    HostingMode.SHORTCUT in app.hostingModes -> add("shortcut_only")
                }
                if (app.mediaBrowsable) add("browse_media")
                if (app.controlMechanism != null) add("operate_ui")
            }
            val allowed = buildList {
                if (ctx.permissions.controlGranted(app.packageName)) add("operate_ui")
                if (ctx.permissions.shareGranted(app.packageName)) add("share_screen")
            }
            // The id has the package. Only what is so is said: a model reads this list again with every later request.
            ResultItem(
                id = "app:${app.packageName}",
                kind = "app",
                fields = mapOf("label" to JsonPrimitive(app.label), "can_do" to JsonArray(canDo.map { JsonPrimitive(it) })) +
                        if (allowed.isEmpty()) emptyMap() else mapOf("allowed" to JsonArray(allowed.map { JsonPrimitive(it) })),
                placeAs = PaneContent.App(app.packageName, ReferenceResolver.bestMode(app), app.label),
            )
        }
        return ctx.result(
            this, if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK,
            if (more == 0) "${items.size} installed apps."
            else "The first ${items.size} of ${found.size} installed apps, and $more more. Part of a name finds the others.",
            items = items, facts = if (more == 0) emptyMap() else mapOf("not_listed" to JsonPrimitive(more)), selectable = true,
        )
    }

    private companion object {
        const val MOST = 40
    }
}

private fun playbackJson(p: PlaybackState): JsonElement =
    obj("status" to p.status.name.lowercase(), "item_id" to p.itemId?.let(::plainId))

/** Searches one app's media catalog and returns the observed items. Never starts playback. */
class MediaSearchTool(private val media: MediaCatalogPort) : Tool {
    override val name = "media_search"
    override val plain = PlainWords.search("The app's music was searched.", "searching the app's music") { r ->
        if (r.facts["by_name_only"] != JsonPrimitive(true)) null
        else "Nothing was found or checked: the app can't be searched, only asked to play that by name. Nothing was played."
    }
    override val outsideText = OutsideText.PAGE
    override val description =
        "Search one app's media catalog (songs, albums, artists, podcasts) without playing anything. Returns the items the catalog actually returned and the playback state observed before and after. If the app does not let Autobahn search its catalog, the result says unsupported and why, or says that nothing was checked and gives the words as one item to play by name. None of this shows anything in the app: to find something in an app that is open, use app_action instead."
    override val params = listOf(
        Param("app", ParamType.STRING, "The media app.", ref = RefKind.APP),
        Param("query", ParamType.STRING, "What to search for."),
        Param("limit", ParamType.INTEGER, "How many items, 1 to 10 (default 5).", required = false),
    )
    override val capability = ToolCapability.MEDIA_CATALOG
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf(
        "media_kind", "app", "playback_before", "playback_after", "playback_change", "playback_unchanged", "unsupported_reason",
        "by_name_only", "searched_at_ms",
    )
    override val outsideFields = setOf("title", "artist")
    override val ownMessages = true

    override fun assess(args: ToolArgs, ctx: ToolContext) =
        Assessment(app = args.app("app")?.packageName, needsControlGrant = true)

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val app = args.app("app") ?: return ctx.result(this, ResultStatus.REJECTED, "Which app should I search?")
        val before = media.playback(app.packageName)
        val response = media.search(
            app.packageName,
            args.string("query").orEmpty(),
            (args.long("limit") ?: 5).toInt().coerceIn(1, 10)
        )
        val after = media.playback(app.packageName)
        val change = PlaybackChange.of(before, after)
        val facts = linkedMapOf(
            "app" to JsonPrimitive(app.packageName),
            "playback_before" to playbackJson(before),
            "playback_after" to playbackJson(after),
            // Unknown on either side cannot be compared: it is neither unchanged nor changed, and says so.
            "playback_change" to JsonPrimitive(change.name.lowercase()),
            "playback_unchanged" to when (change) {
                PlaybackChange.UNCHANGED -> JsonPrimitive(true)
                PlaybackChange.CHANGED -> JsonPrimitive(false)
                PlaybackChange.UNVERIFIED -> JsonNull
            },
        )
        return when (response) {
            is MediaSearchResponse.Unsupported -> ctx.result(
                this,
                ResultStatus.UNSUPPORTED,
                "That app doesn't allow media search. ${sentenceOf(response.reason)}",
                facts = facts + ("unsupported_reason" to JsonPrimitive(response.reason)),
            )

            is MediaSearchResponse.ByName -> ctx.result(
                this, ResultStatus.OK,
                "Nothing was found or checked: ${app.label} doesn't let me look. It can only be asked to play that by name, " +
                        "and then picks what it plays. Nothing was played.",
                items = listOf(item(response.item, app.packageName)),
                facts = facts + mapOf(
                    "by_name_only" to JsonPrimitive(true),
                    "searched_at_ms" to JsonPrimitive(response.retrievedAtMs),
                ),
                verified = false,
                unverifiedReason = "The app doesn't say what it has. Don't say that anything was found.",
                selectable = true,
                outsideWords = true,
                // The item is only the person's own words, so "play it" can mean it.
            ).copy(pickable = true)

            is MediaSearchResponse.Results -> {
                val items = response.items.map { item(it, app.packageName) }
                val changed = when (change) {
                    PlaybackChange.UNCHANGED -> ""
                    PlaybackChange.CHANGED ->
                        " Playback changed during the search (${before.status.name.lowercase()} to ${after.status.name.lowercase()})."

                    PlaybackChange.UNVERIFIED ->
                        " Couldn't check whether playback changed during the search."
                }
                ctx.result(
                    this,
                    if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK,
                    "Found ${items.size}. Nothing was played.$changed",
                    items = items,
                    facts = facts + ("searched_at_ms" to JsonPrimitive(response.retrievedAtMs)),
                    selectable = true,
                )
            }
        }
    }
}

private fun item(it: MediaItem, packageName: String) = ResultItem(
    id = it.id, kind = "media_${it.kind.name.lowercase()}",
    fields = mapOf(
        "title" to JsonPrimitive(it.title),
        "artist" to (it.artist?.let { a -> JsonPrimitive(a) } ?: JsonNull),
        "media_kind" to JsonPrimitive(it.kind.name.lowercase()),
        "app" to JsonPrimitive(packageName),
    ),
)

/**
 * Play, pause, skip and queue in one app, as separate explicit calls. Without an app they go to [player], the way the
 * wheel's playback keys and an automation's `play_music` do: the player on the edge, else the last one. Starting
 * playback the person did not ask for needs confirmation; the observed playback state before and after is reported.
 */
class MediaControlTool(private val media: MediaCatalogPort, private val player: PlayerPort? = null) : Tool {
    override val name = "media_control"
    override val plain = PlainWords("Playback changed.", "controlling playback") { r ->
        when ((((r.facts["playback_after"] as? JsonObject)?.get("status")) as? JsonPrimitive)?.content) {
            "playing" -> "It's playing."
            "paused", "stopped" -> "It's paused."
            else -> null
        }.takeIf { r.status == ResultStatus.OK }
    }
    override val outsideText = OutsideText.NAMES
    override val description =
        "Control playback: play (optionally a media item), pause, next, previous, or queue an item. Without an app it is about whatever plays now, or for play the player that played last. Reports the playback state observed before and after."
    override val params = listOf(
        Param("app", ParamType.STRING, "The media app. Leave it out unless the person named one or an item is played.", required = false, ref = RefKind.APP),
        Param("action", ParamType.STRING, "What to do.", allowed = MediaAction.entries.map { it.name.lowercase() }),
        Param("item", ParamType.STRING, "The media item to play or queue.", required = false, ref = RefKind.ITEM),
    )
    override val capability = ToolCapability.MEDIA_CONTROL
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("app", "action", "playback_before", "playback_after", "failure")
    override val ownMessages = true

    /** "Next" twice is two skips. */
    override val repeatable = true

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val app = args.app("app")
        val action = action(args)
        val unasked = action == MediaAction.PLAY && !PlayIntent.asked(ctx.userText)
        val what = args.item("item")?.let { "\"${ReferenceResolver.label(it.item)}\"" } ?: "the current item"
        return Assessment(
            // The person's playback keys need no app allowed: Autobahn's own media access is the leave for them.
            app = app?.packageName, needsControlGrant = app != null, driving = Capability.MEDIA_TRANSPORT,
            consequence = if (unasked) Consequence(
                ConsequenceKind.START_PLAYBACK_UNASKED,
                if (app == null) "Start playing music." else "Start playing $what in ${app.label}."
            ) else null,
            noConsequenceBecause = when {
                unasked -> null
                action == MediaAction.PLAY -> "The person asked to play."
                else -> "It doesn't start playback."
            },
        )
    }

    /** What a press of that playback key would do, told by what can be seen of the player before and after. */
    private suspend fun onPlayer(action: MediaAction, ctx: ToolContext): ToolResult {
        val port = player?.takeIf { action != MediaAction.QUEUE } ?: return ctx.result(this, ResultStatus.REJECTED, "Which app?")
        val before = port.current()
        val answer = port.perform(action)
        fun status(p: Player?) = JsonPrimitive(if (p == null) "none" else if (p.playing) "playing" else "paused")
        val after = if (answer != PlayerAnswer.Sent) port.current() else seen(action, { port.current() }) { it?.playing == true }
        val facts = mapOf(
            "action" to JsonPrimitive(action.name.lowercase()),
            "playback_before" to JsonObject(mapOf("status" to status(before))),
            "playback_after" to JsonObject(mapOf("status" to status(after))),
        )
        return when (answer) {
            PlayerAnswer.Sent ->
                sent(action, (after ?: before)?.label, after?.playing ?: if (action == MediaAction.PAUSE) false else null, facts, ctx)

            PlayerAnswer.NeedsAccess -> ctx.result(
                this, ResultStatus.NOT_PERMITTED,
                "Autobahn can't see what plays yet. Turn on Now playing in Settings, under Setup, or say the app's name.", facts = facts,
            )

            PlayerAnswer.NothingPlaying ->
                if (action == MediaAction.PAUSE) ctx.result(this, ResultStatus.EMPTY, "Nothing is playing.", facts = facts)
                else ctx.result(this, ResultStatus.REJECTED, "Nothing is playing. Say it with the app's name.", facts = facts)

            is PlayerAnswer.Declined ->
                ctx.result(this, ResultStatus.UNSUPPORTED, "${answer.app} didn't take that.", facts = facts, outsideWords = true)

            PlayerAnswer.Silent -> ctx.result(
                this, ResultStatus.ERROR, "The last player was asked to go on, and nothing was heard.", facts = facts,
            )
        }
    }

    /** What [look] shows once playback is as [action] wants it, or after a second: a player says a moment later that it did. */
    private suspend fun <T> seen(action: MediaAction, look: suspend () -> T, playing: (T) -> Boolean): T {
        val wanted = when (action) {
            MediaAction.PLAY -> true
            MediaAction.PAUSE -> false
            else -> return look()
        }
        var now = look()
        var looks = 0
        while (playing(now) != wanted && looks++ < LOOKS) {
            delay(LOOK_MS)
            now = look()
        }
        return now
    }

    /** What to say of a command that was sent, told by whether [app] was then seen [playing]; null: that can't be seen. */
    private fun sent(action: MediaAction, app: String?, playing: Boolean?, facts: Map<String, JsonElement>, ctx: ToolContext): ToolResult {
        val seen = when (action) {
            MediaAction.PLAY -> playing == true
            MediaAction.PAUSE -> playing == false
            else -> playing != null
        }
        val done = when (action) {
            MediaAction.PLAY -> "Playing${app?.let { " in $it" }.orEmpty()}."
            MediaAction.PAUSE -> "Paused."
            MediaAction.NEXT -> "On to the next one."
            MediaAction.PREVIOUS -> "Back to the one before."
            MediaAction.QUEUE -> "Sent to the queue."
        }
        val asked = "Asked ${app ?: "the player"} to " + when (action) {
            MediaAction.PLAY -> "play"
            MediaAction.PAUSE -> "pause"
            MediaAction.NEXT -> "go on to the next one"
            MediaAction.PREVIOUS -> "go back to the one before"
            MediaAction.QUEUE -> "add it to the queue"
        }
        val unseen = when (playing) {
            true -> "it's still playing"
            false -> "it isn't playing yet"
            null -> "I can't see whether it did"
        }
        return ctx.result(
            this, ResultStatus.OK, if (seen) done else "$asked, but $unseen.",
            verified = seen, unverifiedReason = if (seen) null else sentenceOf(unseen), facts = facts,
            outsideWords = app != null && (action == MediaAction.PLAY || !seen),
        )
    }

    private companion object {
        const val LOOKS = 5
        const val LOOK_MS = 200L
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val action = action(args) ?: return ctx.result(this, ResultStatus.REJECTED, "Unknown action.")
        val app = args.app("app")
            ?: return if (args.item("item") == null) onPlayer(action, ctx) else ctx.result(this, ResultStatus.REJECTED, "Which app?")
        val item = args.item("item")?.item
        if (action == MediaAction.QUEUE && item == null) return ctx.result(
            this,
            ResultStatus.REJECTED,
            "Which item should be queued?"
        )
        val before = media.playback(app.packageName)
        val response = media.control(app.packageName, action, item?.id)
        fun playing(p: PlaybackState): Boolean? = if (p.status == PlaybackStatus.UNKNOWN) null else p.status == PlaybackStatus.PLAYING
        val after = if (response != MediaControlResponse.Sent) media.playback(app.packageName)
        // What can't be seen is neither: it can still turn out to be what was wanted.
        else seen(action, { media.playback(app.packageName) }) { playing(it) ?: (action != MediaAction.PLAY) }
        val facts = mapOf(
            "app" to JsonPrimitive(app.packageName),
            "action" to JsonPrimitive(action.name.lowercase()),
            "playback_before" to playbackJson(before),
            "playback_after" to playbackJson(after),
        )
        return when (response) {
            is MediaControlResponse.Unsupported -> ctx.result(
                this,
                ResultStatus.UNSUPPORTED,
                "That app doesn't accept that. ${sentenceOf(response.reason)}",
                facts = facts
            )

            is MediaControlResponse.Failed -> ctx.result(
                this,
                ResultStatus.ERROR,
                "That didn't work.",
                facts = facts + ("failure" to JsonPrimitive(response.reason))
            )

            MediaControlResponse.Sent -> sent(action, app.label, playing(after), facts, ctx)
        }
    }

    private fun action(args: ToolArgs): MediaAction? =
        args.string("action")?.let { a -> MediaAction.entries.firstOrNull { it.name.equals(a, ignoreCase = true) } }
}

/**
 * Start or preview navigation. Starting is consequential; what the navigation app then did is not observable. It is asked
 * about unless the person's own words asked for it, to a place found in this conversation, one they keep, or an address
 * they said; and always when it would end a route that is running. A place they keep is looked up here, on the phone, and
 * gone to as their own tap on it does ([places]); the model gives the person's word for it. Where several fit it gets a ref
 * for each and never their names, which may be addresses. A ref is good for that one question, and always asked about.
 */
class NavigateTool(
    private val navigation: NavigationPort,
    private val places: SavedPlacesPort? = null,
    private val lock: PhoneLockPort = PhoneLockPort { null },
) : Tool, LifecycleAware {
    /** How many times "Which one?" was asked. It is part of every ref, so that none is ever used again. */
    private var questions = 0L

    /** The names behind the refs of the open question. They stay on the phone. */
    private var offered: Map<String, String> = emptyMap()

    /** The call nobody was asked about because of the phone's lock. Unlocked a moment later, it still starts nothing. */
    private var held: Pair<String, PhoneAway>? = null

    override val name = "navigate"
    override val plain = PlainWords("The navigation app got the destination.", "starting navigation") { r ->
        when ((r.facts["shown"] as? JsonPrimitive)?.content) {
            "opened_on_phone" -> "The map opened on the phone, not in a dashboard window."
            "shown_in_pane" -> "The map opened in a dashboard window."
            "place_only" -> "Only the place was shown. No route was started."
            else -> null
        }.takeIf { r.status == ResultStatus.OK }
    }
    override val outsideText = OutsideText.NAMES
    override val description =
        "Start or preview navigation to a place result, saved place or address. For a request to show navigation in a window, place the map window on the current display first and verify it. Without a map window this may open on the phone. Check shown before reporting where it opened."
    override val params = listOf(
        Param("destination", ParamType.STRING, "A place result.", required = false, ref = RefKind.ITEM),
        Param("address", ParamType.STRING, "A street address, when there is no place result.", required = false),
        Param("place", ParamType.STRING, "A place the person saved, as they call it, such as home or work, or a candidate's ref.", required = false),
        Param(
            "mode",
            ParamType.STRING,
            "start (default) or preview.",
            required = false,
            allowed = listOf("start", "preview")
        ),
    )
    override val capability = ToolCapability.NAVIGATION
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("place_id", "preview", "shown")
    override val outsideFields = setOf("app")
    override val ownMessages = true

    override fun availability(): Availability =
        if (navigation.available) Availability.Available else Availability.Unavailable("No navigation app is available.")

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        // Nothing can be started, so there is nothing to ask: execute says why.
        held = lock.away()?.let { ctx.callId to it }
        if (held != null) return Assessment(noConsequenceBecause = "Behind the phone's lock no route starts.")
        val preview = args.string("mode") == "preview"
        val ref = ref(args)
        val d = if (ref == null) destination(args) else null
        // A ref that is not open goes nowhere, so there is nothing to ask: execute refuses it.
        val where = if (ref != null) offered[ref] ?: return Assessment(noConsequenceBecause = "That choice isn't open.")
        else d?.let { listOfNotNull(it.label, it.address?.takeIf { a -> a != it.label }).joinToString(", ") }
            ?: args.string("place") ?: return Assessment(noConsequenceBecause = "No destination was given.")
        if (!preview && navigation.routeRunning) {
            return Assessment(consequence = Consequence(ConsequenceKind.START_NAVIGATION, "End the current route and start navigation to $where."))
        }
        if (ref == null && NavigationIntent.asked(ctx.userText) && theirs(args, ctx)) {
            return Assessment(noConsequenceBecause = "The person asked to go there.")
        }
        // A preview also opens a navigation app on the phone, chosen by the model: it is asked like a start (F-28).
        val words = if (preview) {
            "Show $where in the navigation app on your phone. No route is started."
        } else {
            "Start navigation to $where."
        }
        return Assessment(consequence = Consequence(ConsequenceKind.START_NAVIGATION, words))
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        // A map in a window takes no route behind the lock. Sent to the phone's own screen instead, the map would leave its
        // window, unseen, and Android doesn't say whether it opened at all.
        (lock.away() ?: held?.takeIf { it.first == ctx.callId }?.second)?.let {
            return ctx.result(this, ResultStatus.UNAVAILABLE, "No route was started. ${it.todo}, then ask again.", facts = it.fact())
        }
        val ref = ref(args)
        val d = if (ref == null) destination(args) else null
        val preview = args.string("mode") == "preview"
        val kept = when {
            ref != null -> offered[ref]?.let { keptPlace(it, exactly = true) } ?: Kept.None
            d != null -> null
            else -> args.string("place")?.let { keptPlace(it) }
        }
        val response = when {
            d != null -> navigation.navigate(d, preview)
            kept is Kept.One && places != null && !preview -> places.go(kept.place.name)
            // The map is asked for the name alone, which only an address or a position behind it would make sense of.
            kept is Kept.One -> return ctx.result(this, ResultStatus.UNSUPPORTED, "A saved place can only be gone to, not previewed.")
            kept is Kept.Several -> {
                val question = ++questions
                val choices = kept.names.mapIndexed { i, name -> Candidate("$REF$question:${i + 1}", name) }
                // The list may have come after End, which nothing offered may outlive.
                if (ctx.isCurrent()) offered = choices.associate { it.ref to it.label }
                return ctx.result(this, ResultStatus.NEEDS_CLARIFICATION, "Which one?", clarification = choices)
            }

            kept is Kept.None -> return ctx.result(
                this, ResultStatus.REJECTED,
                if (ref != null) "That choice is no longer open. Say again which place you mean."
                else "No place called \"${args.string("place")}\" is saved. Say its address, or let me look for it.",
            )

            else -> return ctx.result(this, ResultStatus.REJECTED, "Where to? Give a place result, a saved place or an address.")
        }
        // On the way somewhere: the question is settled, by a ref or by a name.
        if (response is NavigationResponse.Requested && !preview) offered = emptyMap()
        return when (val r = response) {
            is NavigationResponse.Unavailable -> ctx.result(
                this,
                ResultStatus.UNAVAILABLE,
                "Navigation isn't available. ${sentenceOf(r.reason)}",
                verified = false,
                unverifiedReason = r.reason,
                outsideWords = true,
            )

            is NavigationResponse.Requested -> ctx.result(
                this, ResultStatus.OK,
                requestedMessage(r, preview),
                verified = r.guidanceObserved,
                unverifiedReason = when {
                    r.guidanceObserved -> null
                    r.shown == NavigationShown.PLACE_ONLY -> "Only showed the place in ${r.app}. No route was started."
                    else -> "Sent to ${r.app}. I can't see whether guidance started."
                },
                facts = mapOf(
                    "app" to JsonPrimitive(r.app),
                    "place_id" to (d?.placeId?.let { JsonPrimitive(plainId(it)) } ?: JsonNull),
                    "preview" to JsonPrimitive(preview),
                    "shown" to JsonPrimitive(r.shown.name.lowercase()),
                ),
                outsideWords = true,
            )
        }
    }

    /** Stop and new words keep the question open: an answer to it is new words too. */
    override fun onCancelled(cause: CancelCause) {
        if (cause == CancelCause.END || cause == CancelCause.DISCONNECT) offered = emptyMap()
    }

    /** What was given as a ref, open or not, in either argument. It is never taken for a name or an address. */
    private fun ref(args: ToolArgs): String? =
        listOf("place", "address").firstNotNullOfOrNull { p -> args.string(p)?.takeIf { it.contains(REF, ignoreCase = true) } }

    /** The destination comes from the person, not from a page or a model: a found place, or words they used themselves. */
    private fun theirs(args: ToolArgs, ctx: ToolContext): Boolean {
        val item = args.item("destination")?.item
            ?: return ctx.said(args.string("address") ?: args.string("place"))
        return "address" in item.fields || "latitude" in item.fields
    }

    private sealed interface Kept {
        class One(val place: SavedPlace) : Kept
        class Several(val names: List<String>) : Kept
        data object None : Kept
    }

    /** [exactly]: the place of that very name, which may fit others too. */
    private suspend fun keptPlace(name: String, exactly: Boolean = false): Kept {
        val all = places?.list().orEmpty()
        val found = if (exactly) all.filter { it.name == name } else SavedPlaces.match(name, all)
        return when (found.size) {
            0 -> Kept.None
            1 -> Kept.One(found.single())
            else -> Kept.Several(found.map { it.name }.take(5))
        }
    }

    private fun requestedMessage(r: NavigationResponse.Requested, preview: Boolean): String = when (r.shown) {
        NavigationShown.PLACE_ONLY -> "Showed the place in ${r.app}. No route was started."
        NavigationShown.OPENED_ON_PHONE ->
            (if (preview) "Route preview requested in ${r.app}" else "Navigation requested in ${r.app}") + ", opened on your phone."

        NavigationShown.SHOWN_IN_PANE ->
            (if (preview) "Route preview requested in ${r.app}" else "Navigation requested in ${r.app}") + ", shown in a window."

        NavigationShown.UNSPECIFIED ->
            if (preview) "Route preview requested in ${r.app}." else "Navigation requested in ${r.app}."
    }

    private fun destination(args: ToolArgs): NavDestination? {
        args.item("destination")?.item?.let { item ->
            val address = (item.fields["address"] as? JsonPrimitive)?.content
            return NavDestination(
                item.id, ReferenceResolver.label(item), address,
                (item.fields["latitude"] as? JsonPrimitive)?.content?.toDoubleOrNull(),
                (item.fields["longitude"] as? JsonPrimitive)?.content?.toDoubleOrNull(),
            )
        }
        return args.string("address")?.let { NavDestination(null, it, it, null, null) }
    }

    private companion object {
        const val REF = "saved_place:"
    }
}

/** Read-only vehicle readings from `:vehicle`: value, unit, source and age, or an explicit unknown. */
class VehicleReadingTool(
    private val monitor: DrivingMonitor,
    /** What the person reads values in; asked at every call. */
    private val units: () -> UnitSystem = { UnitSystem.METRIC },
    /** Known by name, but never filled by a car here. */
    private val unreadable: Set<SignalId> = emptySet(),
) : Tool {
    override val name = "vehicle_reading"
    override val plain = PlainWords("The car's values were read.", "reading the car's values")
    override val description =
        "Read vehicle signals (speed, gear, fuel level, outside temperature, ...). Every reading has a value with unit, source and age, or says unknown and why. Use 'all' for every signal. Values are in the units the person chose: say them as given."
    override val params =
        listOf(Param("signal", ParamType.STRING, "A signal id such as speed, fuel_level, outside_temp, or all."))
    override val capability = ToolCapability.VEHICLE_DATA
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf(
        "signal", "label", "value", "unit", "source", "trusted_source", "simulated", "age_ms", "freshness", "unknown_reason",
        "known_signals", "driving_decision", "driving_code", "stale_count",
    )
    override val ownMessages = true

    override fun told(result: ToolResult): String = if (result.items.isEmpty()) result.message
    else result.items.take(MOST_TOLD).joinToString(" ") { r ->
        fun text(field: String) = (r.fields[field] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
        "${text("label")}: ${listOfNotNull(text("value")?.removeSuffix(".0"), text("unit")).joinToString(" ")}."
    }

    private companion object {
        const val MOST_TOLD = 5
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val view = monitor.view()
        val registry = view.signals.registry
        val wanted = args.string("signal")!!.lowercase()
        val readable = registry.all.filter { it.id !in unreadable }
        val descriptors = if (wanted == "all") readable else {
            val id = runCatching { SignalId(wanted) }.getOrNull()
            val d = id?.let { registry[it] } ?: registry.byExprName(wanted)
            if (d == null) return ctx.result(
                this,
                ResultStatus.REJECTED,
                "I don't have a reading called $wanted.",
                facts = mapOf("known_signals" to JsonArray(readable.map { JsonPrimitive(it.id.value) })),
            )
            if (d.id in unreadable) return ctx.result(
                this, ResultStatus.UNSUPPORTED, "Autobahn can't read the ${d.label.lowercase()} from cars yet.",
                facts = mapOf("signal" to JsonPrimitive(d.id.value)),
            )
            listOf(d)
        }
        val shown = Units(units(), Locale.ROOT)
        val items = descriptors.map { d ->
            val r = view.signals.reading(d.id)
            val value: JsonElement = when (val v = r.value) {
                is SignalValue.Numeric -> JsonPrimitive(d.unit?.let { shown.rounded(v.amount, it) } ?: v.amount)
                is SignalValue.Gear -> JsonPrimitive(v.position.wire)
                is SignalValue.Flag -> JsonPrimitive(v.on)
                is SignalValue.Unknown -> JsonPrimitive("unknown")
            }
            ResultItem(
                id = d.id.value, kind = "reading",
                fields = mapOf(
                    "signal" to JsonPrimitive(d.id.value),
                    "label" to JsonPrimitive(d.label),
                    "value" to value,
                    "unit" to (d.unit?.let { JsonPrimitive(shown.symbol(it)) } ?: JsonNull),
                    "source" to (r.source?.let { JsonPrimitive(it.provider) } ?: JsonNull),
                    "trusted_source" to JsonPrimitive(r.isTrusted),
                    "simulated" to JsonPrimitive(r.source?.simulated == true),
                    "age_ms" to (r.ageMs?.let { JsonPrimitive(it) } ?: JsonNull),
                    "freshness" to JsonPrimitive(r.freshness.name.lowercase()),
                    "unknown_reason" to ((r.value as? SignalValue.Unknown)?.reason?.name?.lowercase()
                        ?.let { JsonPrimitive(it) } ?: JsonNull),
                ),
            )
        }
        val unknown = descriptors.count { view.signals.reading(it.id).value is SignalValue.Unknown }
        return ctx.result(
            this,
            ResultStatus.OK,
            "${if (items.size == 1) "1 reading" else "${items.size} readings"}, $unknown unknown. ${sentenceOf(view.decision.sentence)}",
            verified = unknown == 0,
            unverifiedReason = if (unknown == 0) null else "$unknown of them aren't known. The car may not report them, or they're out of date.",
            items = items,
            facts = mapOf(
                "driving_decision" to JsonPrimitive(view.decision.javaClass.simpleName),
                // The stable code for the same decision (`driving_speed`, `verified_park_gear`, ...): branch on this.
                "driving_code" to JsonPrimitive(view.decision.code.wire),
                "stale_count" to JsonPrimitive(descriptors.count { view.signals.reading(it.id).freshness == Freshness.STALE }),
            ),
        )
    }
}
