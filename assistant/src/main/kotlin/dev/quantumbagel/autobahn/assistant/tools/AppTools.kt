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
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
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
    override val description =
        "List installed apps and what Autobahn can really do with each here: how it can appear in a pane (only 'embedded' and 'system_split' are the real app running), whether its media library can be browsed, whether its UI can be operated and whether that and screen sharing are allowed."
    override val params =
        listOf(Param("query", ParamType.STRING, "Part of an app name to filter by.", required = false))
    override val capability = ToolCapability.APP_CATALOG
    override val sensitivity = Sensitivity.READ

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val q = args.string("query")?.lowercase()
        val apps =
            catalog.installed().filter { q == null || it.label.lowercase().contains(q) || it.packageName.contains(q) }
        val items = apps.map { app ->
            val modes = app.hostingModes.sortedBy { it.ordinal }
            val canDo = buildList {
                if (modes.any { it.presentation.isIndependentApp }) add("run_in_pane") else if (HostingMode.MIRROR in modes) add(
                    "mirror_only"
                ) else add("shortcut_only")
                if (app.mediaBrowsable) add("browse_media")
                if (app.controlMechanism != null) add("operate_ui")
            }
            ResultItem(
                id = "app:${app.packageName}",
                kind = "app",
                fields = mapOf(
                    "package" to JsonPrimitive(app.packageName),
                    "label" to JsonPrimitive(app.label),
                    "hosting_modes" to JsonArray(modes.map { JsonPrimitive(it.name.lowercase()) }),
                    "independent_window_possible" to JsonPrimitive(modes.any { it.presentation.isIndependentApp }),
                    "media_browsing_supported" to JsonPrimitive(app.mediaBrowsable),
                    "ui_control_available" to JsonPrimitive(app.controlMechanism != null),
                    "control_permission_granted" to JsonPrimitive(ctx.permissions.controlGranted(app.packageName)),
                    "screen_sharing_granted" to JsonPrimitive(ctx.permissions.shareGranted(app.packageName)),
                    "can_do" to JsonArray(canDo.map { JsonPrimitive(it) }),
                ),
                untrusted = setOf("label"),
                placeAs = PaneContent.App(app.packageName, ReferenceResolver.bestMode(app), app.label),
            )
        }
        return ctx.result(
            this, if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK, "${items.size} installed apps.",
            items = items, selectable = true,
        )
    }
}

private fun playbackJson(p: PlaybackState): JsonElement =
    obj("status" to p.status.name.lowercase(), "item_id" to p.itemId)

/** Searches one app's media catalog and returns the observed items. Never starts playback. */
class MediaSearchTool(private val media: MediaCatalogPort) : Tool {
    override val name = "media_search"
    override val description =
        "Search one app's media catalog (songs, albums, artists, podcasts) without playing anything. Returns the items the catalog actually returned and the playback state observed before and after. If the app does not let Autobahn search its catalog, the result says unsupported and why, or says that nothing was checked and gives the words as one item to play by name. None of this shows anything in the app: to find something in an app that is open, use app_action instead."
    override val params = listOf(
        Param("app", ParamType.STRING, "The media app.", ref = RefKind.APP),
        Param("query", ParamType.STRING, "What to search for."),
        Param("limit", ParamType.INTEGER, "How many items, 1 to 10 (default 5).", required = false),
    )
    override val capability = ToolCapability.MEDIA_CATALOG
    override val sensitivity = Sensitivity.READ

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
    untrusted = setOf("title", "artist"),
)

/**
 * Play, pause, skip and queue in one app, as separate explicit calls. Without an app they go to [player], the way the
 * wheel's playback keys and an automation's `play_music` do: the player on the music tile, else the last one. Starting
 * playback the person did not ask for needs confirmation; the observed playback state before and after is reported.
 */
class MediaControlTool(private val media: MediaCatalogPort, private val player: PlayerPort? = null) : Tool {
    override val name = "media_control"
    override val description =
        "Control playback: play (optionally a media item), pause, next, previous, or queue an item. Without an app it is about whatever plays now, or for play the player that played last. Reports the playback state observed before and after."
    override val params = listOf(
        Param("app", ParamType.STRING, "The media app. Leave it out unless the person named one or an item is played.", required = false, ref = RefKind.APP),
        Param("action", ParamType.STRING, "What to do.", allowed = MediaAction.entries.map { it.name.lowercase() }),
        Param("item", ParamType.STRING, "The media item to play or queue.", required = false, ref = RefKind.ITEM),
    )
    override val capability = ToolCapability.MEDIA_CONTROL
    override val sensitivity = Sensitivity.CONSEQUENTIAL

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
        )
    }

    /** What a press of that playback key would do, told by what can be seen of the player before and after. */
    private suspend fun onPlayer(action: MediaAction, ctx: ToolContext): ToolResult {
        val port = player?.takeIf { action != MediaAction.QUEUE } ?: return ctx.result(this, ResultStatus.REJECTED, "Which app?")
        val before = port.current()
        val answer = port.perform(action)
        fun status(p: Player?) = JsonPrimitive(if (p == null) "none" else if (p.playing) "playing" else "paused")
        val wanted = when (action) {
            MediaAction.PLAY -> true
            MediaAction.PAUSE -> false
            else -> null
        }
        var after = port.current()
        // A player says a moment later that it did.
        var looks = 0
        while (answer == PlayerAnswer.Sent && wanted != null && after?.playing != wanted && looks++ < PLAYER_LOOKS) {
            delay(PLAYER_LOOK_MS)
            after = port.current()
        }
        val facts = mapOf(
            "action" to JsonPrimitive(action.name.lowercase()),
            "playback_before" to JsonObject(mapOf("status" to status(before))),
            "playback_after" to JsonObject(mapOf("status" to status(after))),
        )
        return when (answer) {
            PlayerAnswer.Sent -> {
                val seen = if (wanted == null) after != null else after?.playing == wanted || (wanted == false && after == null)
                val name = (after ?: before)?.label
                ctx.result(
                    this, ResultStatus.OK,
                    when (action) {
                        MediaAction.PLAY -> "Playing${name?.let { " in $it" }.orEmpty()}."
                        MediaAction.PAUSE -> "Paused."
                        MediaAction.NEXT -> "On to the next one."
                        else -> "Back to the one before."
                    }.takeIf { seen } ?: "Asked${name?.let { " $it" } ?: " the player"} to do that.",
                    verified = seen, unverifiedReason = if (seen) null else "I can't see that the player did it.", facts = facts,
                )
            }

            PlayerAnswer.NeedsAccess -> ctx.result(
                this, ResultStatus.NOT_PERMITTED,
                "Autobahn can't see what plays yet. Turn on Now playing in Settings, under Setup, or say the app's name.", facts = facts,
            )

            PlayerAnswer.NothingPlaying ->
                if (action == MediaAction.PAUSE) ctx.result(this, ResultStatus.EMPTY, "Nothing is playing.", facts = facts)
                else ctx.result(this, ResultStatus.REJECTED, "Nothing is playing. Say it with the app's name.", facts = facts)

            is PlayerAnswer.Declined ->
                ctx.result(this, ResultStatus.UNSUPPORTED, "${answer.app} didn't take that.", facts = facts)

            PlayerAnswer.Silent -> ctx.result(
                this, ResultStatus.ERROR, "The last player was asked to go on, and nothing was heard.", facts = facts,
            )
        }
    }

    private companion object {
        const val PLAYER_LOOKS = 5
        const val PLAYER_LOOK_MS = 200L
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
        val after = media.playback(app.packageName)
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

            MediaControlResponse.Sent -> {
                val expected = when (action) {
                    MediaAction.PLAY -> after.status == PlaybackStatus.PLAYING
                    MediaAction.PAUSE -> after.status == PlaybackStatus.PAUSED || after.status == PlaybackStatus.STOPPED
                    else -> after.status != PlaybackStatus.UNKNOWN
                }
                ctx.result(
                    this, ResultStatus.OK,
                    "Done. Playback is now ${after.status.name.lowercase()}.",
                    verified = expected,
                    unverifiedReason = if (expected) null else "Playback didn't change as expected.",
                    facts = facts,
                )
            }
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
class NavigateTool(private val navigation: NavigationPort, private val places: SavedPlacesPort? = null) : Tool, LifecycleAware {
    /** How many times "Which one?" was asked. It is part of every ref, so that none is ever used again. */
    private var questions = 0L

    /** The names behind the refs of the open question. They stay on the phone. */
    private var offered: Map<String, String> = emptyMap()

    override val name = "navigate"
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

    override fun availability(): Availability =
        if (navigation.available) Availability.Available else Availability.Unavailable("No navigation app is available.")

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val preview = args.string("mode") == "preview"
        val ref = ref(args)
        val d = if (ref == null) destination(args) else null
        // A ref that is not open goes nowhere, so there is nothing to ask: execute refuses it.
        val where = if (ref != null) offered[ref] ?: return Assessment()
        else d?.let { listOfNotNull(it.label, it.address?.takeIf { a -> a != it.label }).joinToString(", ") }
            ?: args.string("place") ?: return Assessment()
        if (!preview && navigation.routeRunning) {
            return Assessment(consequence = Consequence(ConsequenceKind.START_NAVIGATION, "End the current route and start navigation to $where."))
        }
        if (ref == null && NavigationIntent.asked(ctx.userText) && theirs(args, ctx.userText)) return Assessment()
        // A preview also opens a navigation app on the phone, chosen by the model: it is asked like a start (F-28).
        val words = if (preview) {
            "Show $where in the navigation app on your phone. No route is started."
        } else {
            "Start navigation to $where."
        }
        return Assessment(consequence = Consequence(ConsequenceKind.START_NAVIGATION, words))
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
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
                unverifiedReason = r.reason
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
                    "place_id" to (d?.placeId?.let { JsonPrimitive(it) } ?: JsonNull),
                    "preview" to JsonPrimitive(preview),
                    "shown" to JsonPrimitive(r.shown.name.lowercase()),
                ),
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
    private fun theirs(args: ToolArgs, userText: String): Boolean {
        val item = args.item("destination")?.item
            ?: return InAppActions.said(args.string("address") ?: args.string("place"), userText)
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
) : Tool {
    override val name = "vehicle_reading"
    override val description =
        "Read vehicle signals (speed, gear, fuel level, range, outside temperature, ...). Every reading has a value with unit, source and age, or says unknown and why. Use 'all' for every signal. Values are in the units the person chose: say them as given."
    override val params =
        listOf(Param("signal", ParamType.STRING, "A signal id such as speed, fuel_level, outside_temp, or all."))
    override val capability = ToolCapability.VEHICLE_DATA
    override val sensitivity = Sensitivity.READ

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val view = monitor.view()
        val registry = view.signals.registry
        val wanted = args.string("signal")!!.lowercase()
        val descriptors = if (wanted == "all") registry.all else {
            val id = runCatching { SignalId(wanted) }.getOrNull()
            val d = id?.let { registry[it] } ?: registry.byExprName(wanted)
            if (d == null) return ctx.result(
                this,
                ResultStatus.REJECTED,
                "I don't have a reading called $wanted.",
                facts = mapOf("known_signals" to JsonArray(registry.all.map { JsonPrimitive(it.id.value) })),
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
