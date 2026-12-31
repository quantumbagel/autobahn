// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaKind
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
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.port.Way
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.session.LifecycleAware
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.Resolved
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Suggestion
import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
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
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Installed apps and what Autobahn can honestly do with each on this device. */
class InstalledAppsTool(
    private val catalog: AppCatalogPort,
    /** The map app, by its name: one that everybody has and knows. */
    private val map: () -> String? = { null },
) : Tool {
    override val name = "installed_apps"
    override val sayings = Sayings(Topic.WINDOWS, "Which music apps do I have?", last = true)
    override val plain = PlainWords("I looked at the apps on the phone.", "looking at the apps")
    override val outsideText = OutsideText.NAMES
    override val description =
        "Find installed apps and what works with each here (can_do): run_in_pane is the real app in a window, shortcut_only is not; browse_media and operate_ui are named where they work. allowed names what the person already allowed. Other tools take an app by the name the person said, without this one."
    override val params = listOf(
        Param("query", ParamType.STRING, "An app's name or part of it. Without it, a long list is cut short.", required = false),
        Param("kind", ParamType.STRING, "Instead of a name: what they are for.", required = false, allowed = AppKind.entries.map { it.name.lowercase() }),
    )
    override val capability = ToolCapability.APP_CATALOG
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("can_do", "allowed", "not_listed")
    override val outsideFields = setOf("label")
    override val ownMessages = true

    /** One with music that can stand in a window, else the map. Any other could be one they'd rather not have named, such as a bank's. */
    override suspend fun suggestion(): Suggestion? =
        (catalog.installed().firstOrNull { HostingMode.EMBEDDED in it.hostingModes && it.mediaBrowsable }?.label ?: map())?.let { Suggestion("Open $it") }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val q = args.string("query")?.trim()?.lowercase()?.ifEmpty { null }
        val kind = AppKind.called(args.string("kind") ?: q.orEmpty())
        val installed = catalog.installed()
        val named = installed.filter { q == null || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
        val found = when {
            kind == null -> named
            // "Music" is a kind and can be a name.
            q != null && AppKind.called(q) != kind -> named.filter { it.kind == kind }
            else -> installed.filter { it.kind == kind || q != null && it in named }
        }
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
            card = Card("Apps", Card.Rows(apps.zip(items) { app, item -> Row(app.label, abilities(item).ifEmpty { null }, item.id) })),
        )
    }

    private fun abilities(item: ResultItem): String =
        (item.fields["can_do"] as JsonArray).mapNotNull { ABILITIES[(it as JsonPrimitive).content] }.joinToString(" \u00b7 ")

    private companion object {
        const val MOST = 40
        val ABILITIES = mapOf(
            "run_in_pane" to "Opens in a window", "mirror_only" to "Shows the phone's screen", "shortcut_only" to "Opens on its own",
            "browse_media" to "Can be searched", "operate_ui" to "Can be used for you",
        )
    }
}

private fun playbackJson(p: PlaybackState): JsonElement =
    obj("status" to p.status.name.lowercase(), "item_id" to p.itemId?.let(::plainId))

/** What the results of a search say, whichever tool made it. */
private val SEARCH_FACTS = setOf(
    "media_kind", "app", "playback_before", "playback_after", "playback_change", "playback_unchanged", "unsupported_reason",
    "by_name_only", "searched_at_ms",
)
private val SEARCH_TEXTS = setOf("title", "artist")

/** Searches the library of [app] for [tool], and says what was found and that nothing began to play. */
private suspend fun MediaCatalogPort.searched(
    tool: Tool, app: Resolved.App, query: String, limit: Int, ctx: ToolContext,
): Pair<MediaSearchResponse, ToolResult> {
    val before = playback(app.packageName)
    val response = search(app.packageName, query, limit)
    val after = playback(app.packageName)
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
    return response to when (response) {
        is MediaSearchResponse.Unsupported -> ctx.result(
            tool,
            ResultStatus.UNSUPPORTED,
            "That app doesn't allow media search. ${sentenceOf(response.reason)}",
            facts = facts + ("unsupported_reason" to JsonPrimitive(response.reason)),
        )

        is MediaSearchResponse.ByName -> ctx.result(
            tool, ResultStatus.OK,
            "Nothing was found or checked: ${app.label} doesn't let me look. It can only be asked to play that by name, " +
                    "and then picks what it plays. Nothing was played.",
            items = listOf(item(response.item, app.packageName)),
            card = card(listOf(response.item), app.label, response.retrievedAtMs, change),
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
                tool,
                if (items.isEmpty()) ResultStatus.EMPTY else ResultStatus.OK,
                "Found ${items.size}. Nothing was played.$changed",
                items = items,
                facts = facts + ("searched_at_ms" to JsonPrimitive(response.retrievedAtMs)),
                selectable = true,
                card = card(response.items, app.label, response.retrievedAtMs, change),
            )
        }
    }
}

/** Searches one app's media catalog and returns the observed items. Never starts playback. */
class MediaSearchTool(private val media: MediaCatalogPort) : Tool {
    override val name = "media_search"
    override val sayings = Sayings(Topic.MUSIC, "Which albums does this artist have?", last = true)
    override val plain = PlainWords.search("The app's music was searched.", "searching the app's music") { r ->
        if (r.facts["by_name_only"] != JsonPrimitive(true)) null
        else "Nothing was found or checked: the app can't be searched, only asked to play that by name. Nothing was played."
    }
    override val outsideText = OutsideText.PAGE
    override val holds = setOf(PrivateData.NOW_PLAYING)
    override val onTheWay = true

    /** Why an app's library stays closed is for the model, and nothing to hear in a car. */
    override fun told(result: ToolResult): String =
        if (result.status == ResultStatus.UNSUPPORTED) "I can't search that app's music from here." else result.message

    override val description =
        "Look up what an app has: songs, albums, artists, podcasts. It never plays anything, and shows nothing in the app's own window. To play something by name, use media_control at once: it searches by itself."
    override val params = listOf(
        Param("app", ParamType.STRING, "The media app.", ref = RefKind.APP),
        Param("query", ParamType.STRING, "What to search for."),
        Param("limit", ParamType.INTEGER, "1 to 10, default 5.", required = false),
    )
    override val capability = ToolCapability.MEDIA_CATALOG
    override val sensitivity = Sensitivity.READ
    override val ownFields = SEARCH_FACTS
    override val outsideFields = SEARCH_TEXTS
    override val ownMessages = true

    override fun assess(args: ToolArgs, ctx: ToolContext) =
        Assessment(app = args.app("app")?.packageName, needsControlGrant = true)

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val app = args.app("app") ?: return ctx.result(this, ResultStatus.REJECTED, "Which app should I search?")
        val limit = (args.long("limit") ?: 5).toInt().coerceIn(1, 10)
        return media.searched(this, app, args.string("query").orEmpty(), limit, ctx).second
    }
}

private fun MediaItem.kindWord(): String? = kind.takeIf { it != MediaKind.OTHER }?.name?.lowercase()

/** What was found, and whether anything began to play meanwhile, as far as that could be seen. */
private fun card(items: List<MediaItem>, app: String, atMs: Long, change: PlaybackChange) = Card(
    "Media",
    Card.Rows(items.map { Row(it.title, listOfNotNull(it.artist, it.kindWord()).joinToString(" \u00b7 ").ifEmpty { null }, it.id) }),
    source = app, asOfMs = atMs,
    note = when (change) {
        PlaybackChange.UNCHANGED -> "Nothing started playing."
        PlaybackChange.CHANGED -> "Playback changed."
        PlaybackChange.UNVERIFIED -> "Couldn't check whether anything started playing."
    },
)

private fun item(it: MediaItem, packageName: String) = ResultItem(
    id = it.id, kind = "$MEDIA${it.kind.name.lowercase()}",
    fields = mapOf(
        "title" to JsonPrimitive(it.title),
        "artist" to (it.artist?.let { a -> JsonPrimitive(a) } ?: JsonNull),
        "media_kind" to JsonPrimitive(it.kind.name.lowercase()),
        "app" to JsonPrimitive(packageName),
    ),
)

/** What the kinds of items from an app's library begin with. */
private const val MEDIA = "media_"

private fun media(item: ResultItem): MediaItem? {
    if (!item.kind.startsWith(MEDIA)) return null
    val kind = MediaKind.entries.firstOrNull { it.name.equals(item.kind.removePrefix(MEDIA), ignoreCase = true) } ?: MediaKind.OTHER
    return MediaItem(item.id, ReferenceResolver.label(item), (item.fields["artist"] as? JsonPrimitive)?.takeIf { it.isString }?.content, kind)
}

/**
 * Play, pause, skip and queue in one app, as separate explicit calls. Without an app they go to [player], the way the
 * wheel's playback keys and an automation's `play_music` do: the player on the edge, else the last one. Something to play or
 * queue goes to the app that [music] finds, and the result says which. Starting
 * playback the person did not ask for needs confirmation; the observed playback state before and after is reported.
 *
 * What to play can be something found before or just its name. A name is searched for, and played or queued if [NamedMedia] says that one
 * thing is clearly meant. Otherwise the person gets the choices and nothing plays, as when they said not to play anything. It
 * is reported as playing only once the app shows that this is what it plays.
 */
class MediaControlTool internal constructor(
    private val media: MediaCatalogPort, private val player: PlayerPort?, private val music: MusicApps,
) : Tool, LifecycleAware {
    override val name = "media_control"
    override val sayings = Sayings(Topic.MUSIC, "Play some jazz", "Next song", "What’s playing?")
    override val plain = PlainWords("Playback changed.", "controlling playback") { r ->
        when ((((r.facts["playback_after"] as? JsonObject)?.get("status")) as? JsonPrimitive)?.content) {
            "playing" -> "It's playing."
            "paused", "stopped" -> "It's paused."
            else -> null
        }.takeIf { r.status == ResultStatus.OK }
    }
    override val outsideText = OutsideText.PAGE
    override val holds = setOf(PrivateData.NOW_PLAYING)

    /** As with a search: why an app takes no songs by name is for the model. */
    override fun told(result: ToolResult): String =
        if (result.status != ResultStatus.UNSUPPORTED || "unsupported_reason" !in result.facts) result.message
        else "I can't play something by name in ${(result.facts[APP_NAME] as? JsonPrimitive)?.content ?: "that app"} from here."

    override val description =
        "What plays now, and control of it: now only tells what it is, play, pause, next, previous, or queue. To play or queue something, give its name, without searching first: Autobahn takes the app they use, plays it if it's clear what is meant, and otherwise asks the person. YouTube, Netflix, Moonfin and other video apps take nothing by name: there app_action plays it. Without an app it is about whatever plays now, or for play the player that played last."
    override val params = listOf(
        Param("app", ParamType.STRING, "Only if the person named one.", required = false, ref = RefKind.APP),
        Param("action", ParamType.STRING, "What to do.", allowed = listOf(NOW) + MediaAction.entries.map { it.name.lowercase() }),
        Param(
            "item", ParamType.STRING, "What to play or queue: a song, album, artist or podcast as the person called it.",
            required = false, ref = RefKind.ITEM, orName = true,
        ),
        Param("any", ParamType.BOOLEAN, "True if item is only a kind, such as jazz in \"some jazz\": whatever fits will do.", required = false),
    )
    override val capability = ToolCapability.MEDIA_CONTROL
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = SEARCH_FACTS + setOf("action", "failure")
    override val outsideFields = SEARCH_TEXTS + APP_NAME
    override val ownMessages = true

    /** "Next" twice is two skips. */
    override val repeatable = true

    /** What the person was given to choose from when they asked to play something, and until when a choice is an answer to that. */
    private class Offer(val app: String, val items: Set<String>, val until: Long)

    private var offer: Offer? = null

    override fun onCancelled(cause: CancelCause) {
        if (cause == CancelCause.END) offer = null
    }

    /** They asked to play, were asked which one, and now name it. */
    private fun chosen(app: String?, item: ResultItem?, ctx: ToolContext): Boolean {
        val open = offer?.takeIf { it.app == app && ctx.nowMs <= it.until && item?.id in it.items } ?: return false
        if (PlayIntent.forbidden(ctx.userText)) return false
        val place = ReferenceResolver.ordinal(ReferenceResolver.normalize(ctx.userText))
        return ctx.said(ReferenceResolver.label(item!!)) || place != null && open.items.size > place
    }

    /** With this said, a name is only looked up. */
    private fun onlyLooks(action: MediaAction?, args: ToolArgs, ctx: ToolContext) =
        action == MediaAction.PLAY && args.string("item") != null && args.item("item") == null && PlayIntent.forbidden(ctx.userText)

    /** The app each call goes to that the person didn't name, but means. */
    private val meant = Assessed<Resolved.App>()

    /** What was found before is played where it was found. A model may name the app, too: it is the same one, or the person's own choice. */
    override suspend fun prepare(args: ToolArgs, ctx: ToolContext): ToolResult? {
        val item = args.string("item").takeIf { action(args).let { it == MediaAction.PLAY || it == MediaAction.QUEUE } }
        if (item == null) return null
        val named = args.app("app")
        val from = args.item("item")?.item?.fields?.get("app")?.let { (it as? JsonPrimitive)?.content }
        val found = if (from != null) MusicApps.Meant(music.app(from), emptyList()) else music.meant()
        found.one?.takeIf { named == null || named.packageName == it.packageName }?.let { meant.put(ctx, Resolved.App(it.packageName, it.label)) }
        if (named != null || found.one != null) return null
        if (found.among.isEmpty()) return ctx.result(this, ResultStatus.REJECTED, "I don't know which app plays music here. Say it with the app's name.")
        return ctx.result(this, ResultStatus.NEEDS_CLARIFICATION, "In which app?", clarification = found.among.map { Candidate("app:${it.packageName}", it.label) })
    }

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val chosenApp = meant.take(ctx)?.also { meant.put(ctx, it) }
        val app = args.app("app") ?: chosenApp
        val action = action(args)
        val item = args.item("item")?.item
        val quiet = onlyLooks(action, args, ctx)
        val chosen = chosen(app?.packageName, item, ctx)
        val unasked = action == MediaAction.PLAY && !quiet && !chosen && !PlayIntent.asked(ctx.userText)
        val what = (item?.let(ReferenceResolver::label) ?: args.string("item"))?.let { "\"$it\"" } ?: "the current item"
        return Assessment(
            // The person's playback keys need no app allowed: Autobahn's own media access is the leave for them.
            app = app?.packageName, needsControlGrant = app != null, driving = Capability.MEDIA_TRANSPORT, 
            // One that played last can be a browser, too. Playing there is fine, but opening it up is asked.
            meant = chosenApp != null && music.app(chosenApp.packageName)?.kind == AppKind.MUSIC,
            consequence = if (unasked) Consequence(
                ConsequenceKind.START_PLAYBACK_UNASKED,
                if (app == null) "Start playing music." else "Start playing $what in ${app.label}.",
                always = PlayIntent.forbidden(ctx.userText),
                // "Open season 2 episode 2 of Skylark" names it, and that is a wish to have it played, whatever the verb.
                askedFor = !PlayIntent.forbidden(ctx.userText) && ctx.said(args.string("item")),
            ) else null,
            noConsequenceBecause = when {
                unasked -> null
                quiet -> "The person said not to play it, so it is only looked up."
                chosen -> "The person asked to play, and chose this one."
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
    private suspend fun <T> seen(action: MediaAction, look: suspend () -> T, playing: (T) -> Boolean): T = when (action) {
        MediaAction.PLAY -> once(LOOKS, look, playing)
        MediaAction.PAUSE -> once(LOOKS, look) { !playing(it) }
        else -> look()
    }

    private suspend fun <T> once(looks: Int, look: suspend () -> T, enough: (T) -> Boolean): T {
        var now = look()
        var looked = 0
        while (!enough(now) && looked++ < looks) {
            delay(LOOK_MS)
            now = look()
        }
        return now
    }

    /** What to say of a command that was sent, told by whether [app] was then seen [playing]; null: that can't be seen. */
    private fun sent(
        action: MediaAction, app: String?, playing: Boolean?, facts: Map<String, JsonElement>, ctx: ToolContext, item: String? = null,
    ): ToolResult {
        val seen = when (action) {
            MediaAction.PLAY -> playing == true
            MediaAction.PAUSE -> playing == false
            else -> playing != null
        }
        val done = when (action) {
            MediaAction.PLAY -> "Playing${item?.let { " \"$it\"" }.orEmpty()}${app?.let { " in $it" }.orEmpty()}."
            MediaAction.PAUSE -> "Paused."
            MediaAction.NEXT -> "On to the next one."
            MediaAction.PREVIOUS -> "Back to the one before."
            MediaAction.QUEUE -> "Sent ${item?.let { "\"$it\" " }.orEmpty()}to the queue."
        }
        val asked = "Asked ${app ?: "the player"} to " + when (action) {
            MediaAction.PLAY -> "play${item?.let { " \"$it\"" }.orEmpty()}"
            MediaAction.PAUSE -> "pause"
            MediaAction.NEXT -> "go on to the next one"
            MediaAction.PREVIOUS -> "go back to the one before"
            MediaAction.QUEUE -> "add ${item?.let { "\"$it\"" } ?: "it"} to the queue"
        }
        val unseen = when (playing) {
            true -> "it's still playing"
            false -> "it isn't playing yet"
            null -> "I can't see whether it did"
        }
        return ctx.result(
            this, ResultStatus.OK, if (seen) done else "$asked, but $unseen.",
            verified = seen, unverifiedReason = if (seen) null else sentenceOf(unseen), facts = facts,
            outsideWords = item != null || app != null && (action == MediaAction.PLAY || !seen),
        )
    }

    /** What plays, for whoever only asks. It changes nothing. */
    private suspend fun now(app: Resolved.App?, ctx: ToolContext): ToolResult {
        val seen = if (app == null) player?.current() else null
        val from = app?.packageName ?: seen?.packageName
        val state = from?.let(media::playback)
        val where = app?.label ?: seen?.label
        val playing = seen?.playing ?: (state?.status == PlaybackStatus.PLAYING)
        val what = state?.title?.let { t -> "\"$t\"" + state.artist?.takeIf { it.isNotBlank() }?.let { " by $it" }.orEmpty() }
        return ctx.result(
            this, if (playing) ResultStatus.OK else ResultStatus.EMPTY,
            when {
                playing -> "${what ?: "Something"} is playing in $where."
                what != null -> "Nothing is playing. $where is paused at $what."
                else -> "Nothing is playing, as far as Autobahn can see."
            },
            facts = mapOf("action" to JsonPrimitive(NOW)), outsideWords = where != null,
        )
    }

    private companion object {
        const val NOW = "now"
        const val APP_NAME = "app_name"
        const val LOOKS = 5

        /** Another song takes a player longer than going on with the one it has. */
        const val LOOKS_FOR_ITEM = 15
        const val LOOK_MS = 200L
        const val MOST_FOUND = 10
        const val OFFER_MS = 120_000L
    }

    override suspend fun suggestion(): Suggestion? = if (player?.current()?.playing == true) Suggestion("Next song", now = true) else null

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (args.string("action") == NOW) return now(args.app("app"), ctx)
        val action = action(args) ?: return ctx.result(this, ResultStatus.REJECTED, "Unknown action.")
        val takesItem = action == MediaAction.PLAY || action == MediaAction.QUEUE
        val name = args.string("item").takeIf { takesItem }
        val app = args.app("app") ?: meant.take(ctx)
            ?: return if (name == null) onPlayer(action, ctx) else ctx.result(this, ResultStatus.REJECTED, "Which app?")
        if (action == MediaAction.QUEUE && name == null) return ctx.result(
            this,
            ResultStatus.REJECTED,
            "Which item should be queued?"
        )
        val found = args.item("item")?.item
        return when {
            name == null -> command(app, action, ctx)
            // Nobody has said yet which app that is.
            found == null -> named(app, action, name, onlyLooks(action, args, ctx), args.bool("any") == true, ctx)
                .let { if (args.app("app") == null) it.copy(facts = it.facts + (APP_NAME to JsonPrimitive(app.label))) else it }
            else -> command(app, action, ctx, media(found) ?: return ctx.result(this, ResultStatus.REJECTED, "That isn't something to play."))
        }
    }

    /** Looks [name] up and plays or queues it, if that is clear, or if [any] that fits is good. */
    private suspend fun named(app: Resolved.App, action: MediaAction, name: String, onlyLook: Boolean, any: Boolean, ctx: ToolContext): ToolResult {
        suspend fun search(words: String) = media.searched(this, app, words, MOST_FOUND, ctx)
        val first = search(name)
        val again = NamedMedia.bare(name)?.takeIf { (first.first as? MediaSearchResponse.Results)?.items?.isEmpty() == true }
        val (response, searched) = if (again == null) first else search(again)
        if (onlyLook) return searched
        val meant = when (response) {
            // The model has another way, and goes it in the same app.
            is MediaSearchResponse.Unsupported -> return searched.copy(
                message = "This app takes nothing by name from here. In its window it does: open that and use app_action, with \"play\" and the name. ${sentenceOf(response.reason)}",
            )
            is MediaSearchResponse.ByName -> response.item
            is MediaSearchResponse.Results -> {
                val found = NamedMedia.of(name, response.items)
                found.one ?: response.items.firstOrNull { any && it.playable } ?: return choices(app, action, name, found.among, searched, ctx)
            }
        }
        if (!ctx.isCurrent()) return ctx.result(this, ResultStatus.CANCELLED, "Cancelled. Nothing was played.")
        return command(app, action, ctx, meant)
    }

    private fun choices(
        app: Resolved.App, action: MediaAction, name: String, among: List<MediaItem>, searched: ToolResult, ctx: ToolContext,
    ): ToolResult {
        if (among.isEmpty()) return ctx.result(
            this, ResultStatus.REJECTED, "${app.label} found nothing to play for \"$name\". Nothing was played.",
            facts = searched.facts, outsideWords = true,
        )
        if (action == MediaAction.PLAY && PlayIntent.asked(ctx.userText)) {
            offer = Offer(app.packageName, among.map { it.id }.toSet(), ctx.nowMs + OFFER_MS)
        }
        return searched.copy(
            status = ResultStatus.NEEDS_CLARIFICATION, message = "Which one do you mean?",
            items = among.map { item(it, app.packageName) },
            clarification = among.map { Candidate(it.id, NamedMedia.label(it), it.kindWord().takeIf { _ -> it.artist != null }) },
        )
    }

    private suspend fun command(app: Resolved.App, action: MediaAction, ctx: ToolContext, wanted: MediaItem? = null): ToolResult {
        val before = media.playback(app.packageName)
        val response = media.control(app.packageName, action, wanted?.id)
        fun playing(p: PlaybackState): Boolean? = if (p.status == PlaybackStatus.UNKNOWN) null else p.status == PlaybackStatus.PLAYING
        val look = suspend { media.playback(app.packageName) }
        val after = when {
            response != MediaControlResponse.Sent -> look()
            action == MediaAction.PLAY && wanted != null ->
                once(LOOKS_FOR_ITEM, look) { playing(it) == true && (NamedMedia.plays(it, wanted) || it.other(before)) }
            // What can't be seen is neither: it can still turn out to be what was wanted.
            else -> seen(action, look) { playing(it) ?: (action != MediaAction.PLAY) }
        }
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
                val started = action == MediaAction.PLAY && wanted != null && playing(after) == true
                if (started && !NamedMedia.plays(after, wanted!!)) somethingElse(app, wanted, before, after, facts, ctx)
                else sent(action, app.label, playing(after), facts, ctx, (after.title.takeIf { started } ?: wanted?.title))
            }
        }
    }

    /** This names something, and [then] was something else. */
    private fun PlaybackState.other(then: PlaybackState): Boolean =
        (itemId != null || title != null) && (itemId != then.itemId || title != then.title)

    /** The app plays, but it doesn't show that it is [wanted]. Never told as if it were. */
    private fun somethingElse(
        app: Resolved.App, wanted: MediaItem, before: PlaybackState, after: PlaybackState, facts: Map<String, JsonElement>, ctx: ToolContext,
    ): ToolResult {
        val asked = "Asked ${app.label} to play \"${wanted.title}\""
        val known = after.itemId != null || after.title != null
        if (known && !after.other(before)) {
            val wentOn = before.status == PlaybackStatus.PLAYING
            return ctx.result(
                this, if (wentOn) ResultStatus.UNSUPPORTED else ResultStatus.PARTIAL,
                "$asked, but it ${if (wentOn) "goes on with" else "started"} what it had before.", facts = facts, outsideWords = true,
            )
        }
        val now = after.title?.let { "It's playing \"$it\" now, and I can't tell whether that belongs to it." }
            ?: "It's playing, but I can't see what."
        return ctx.result(this, ResultStatus.OK, "$asked. $now", verified = false, unverifiedReason = now, facts = facts, outsideWords = true)
    }

    private fun action(args: ToolArgs): MediaAction? =
        args.string("action")?.let { a -> MediaAction.entries.firstOrNull { it.name.equals(a, ignoreCase = true) } }
}

/**
 * Start or preview navigation. Starting is consequential; what the navigation app then did is not observable. It is asked
 * about unless the person's own words asked for it, to a place found in this conversation, one they keep, or an address
 * they said; and always when it would end a route that is running. A place they keep is looked up here, on the phone, and
 * gone to as their own tap on it does ([places]); the model gives the person's word for it. Where several fit it gets a ref
 * for each and never their names, which may be addresses. A ref is good for that one question.
 */
class NavigateTool(
    private val navigation: NavigationPort,
    private val places: SavedPlacesPort? = null,
    private val lock: PhoneLockPort = PhoneLockPort { null },
    private val route: RoutePort? = null,
    private val before: RoutesBefore = RoutesBefore(navigation, route, lock),
) : Tool, LifecycleAware, TakesBack {
    /** How many times "Which one?" was asked. It is part of every ref, so that none is ever used again. */
    private var questions = 0L

    /** The names behind the refs of the open question. They stay on the phone. */
    private var offered: Map<String, String> = emptyMap()

    /** The call nobody was asked about because of the phone's lock. Unlocked a moment later, it still starts nothing. */
    private var held: Pair<String, PhoneAway>? = null

    override val name = "navigate"
    override val sayings = Sayings(Topic.ROUTES, "Take me home")
    override val plain = PlainWords("The navigation app got the destination.", "starting navigation") { r ->
        val where = when ((r.facts["shown"] as? JsonPrimitive)?.content) {
            "opened_on_phone" -> "The map opened on the phone, not in a dashboard window."
            "shown_in_pane" -> "The map opened in a dashboard window."
            "place_only" -> "Only the place was shown. No route was started."
            else -> null
        }
        listOfNotNull(where, REPLACES.takeIf { r.facts[REPLACED] == JsonPrimitive(true) }).joinToString(" ")
            .takeIf { r.status == ResultStatus.OK && it.isNotEmpty() }
    }
    override val outsideText = OutsideText.NAMES
    override val holds = setOf(PrivateData.PLACES_AND_ROUTE)
    override val description =
        "Start or preview a route to a place result, a saved place or an address. Any request to start a route or get somewhere is for this tool, not for operating a map app. To show navigation in a window, place the map window on the current display first and verify it; without one it may open on the phone. Check shown before reporting where it opened."
    override val params = listOf(
        Param("destination", ParamType.STRING, "A place result, or a calendar event to go to.", required = false, ref = RefKind.ITEM),
        Param("address", ParamType.STRING, "When there is no place result: the place in the person's words, without a street or city they didn't say. Put a name right that was clearly misheard.", required = false),
        Param("place", ParamType.STRING, "A saved place or one they went to lately, as the person calls it, such as home or work, or a candidate's ref. If they were asked which one, also 'the second one'.", required = false),
        Param("avoid", ParamType.STRING, "tolls, highways or ferries, if the person wants a route without them.", required = false),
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
    override val ownFields = setOf("place_id", "preview", "shown", "avoid", REPLACED)
    override val outsideFields = setOf("app")
    override val ownMessages = true

    override fun availability(): Availability =
        if (navigation.available) Availability.Available else Availability.Unavailable("No navigation app is available.")

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        // Nothing can be started, so there is nothing to ask: execute says why.
        held = lock.away()?.let { ctx.callId to it }
        if (held != null) return Assessment(noConsequenceBecause = "Behind the phone's lock no route starts.")
        val item = args.item("destination")?.item
        if (item?.nowhere() != null) return Assessment(noConsequenceBecause = "The event has no place to go to.")
        val preview = args.string("mode") == "preview"
        val ref = ref(args)
        val d = if (ref == null) destination(args) else null
        // A ref that is not open goes nowhere, so there is nothing to ask: execute refuses it.
        val where = if (ref != null) offered[ref] ?: return Assessment(noConsequenceBecause = "That choice isn't open.")
        else d?.let { listOfNotNull(it.label, it.address?.takeIf { a -> a != it.label }).joinToString(", ") }
            ?: args.string("place") ?: return Assessment(noConsequenceBecause = "No destination was given.")
        val own = if (ref != null) chose(ref, ctx) else NavigationIntent.asked(ctx.userText) && theirs(args, ctx)
        val words = when {
            !preview && navigation.routeRunning -> "End the current route and start navigation to $where."
            ref == null && own -> return Assessment(noConsequenceBecause = "The person asked to go there.")
            // A preview also opens a navigation app on the phone, chosen by the model: it counts like a start (F-28).
            preview -> "Show $where in the navigation app on your phone. No route is started."
            else -> "Start navigation to $where."
        }
        val against = !preview && NavigationIntent.forbidden(ctx.userText)
        // An event's place is a stranger's text, also where the model hasn't read it: the person keeps it on the phone, or no model was asked.
        val always = against || item?.eventPlace() != null && !own
        return Assessment(consequence = Consequence(ConsequenceKind.START_NAVIGATION, words + unclearPlace(item), askedFor = own, always = always))
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        // A map in a window takes no route behind the lock. Sent to the phone's own screen instead, the map would leave its
        // window, unseen, and Android doesn't say whether it opened at all.
        (lock.away() ?: held?.takeIf { it.first == ctx.callId }?.second)?.let {
            return ctx.result(this, ResultStatus.UNAVAILABLE, "No route was started. ${it.todo}, then ask again.", facts = it.fact())
        }
        args.item("destination")?.item?.nowhere()?.let { return ctx.result(this, ResultStatus.REJECTED, it) }
        val ref = ref(args)
        val own = args.item("destination")?.item?.takeIf { it.kind == SAVED_PLACE }
        val d = if (ref == null && own == null) destination(args) else null
        val preview = args.string("mode") == "preview"
        // Looked at before the new one is under way.
        val was = before.now()
        val running = !preview && navigation.routeRunning
        val kept = when {
            ref != null -> offered[ref]?.let { keptPlace(it, exactly = true) } ?: Kept.None
            own != null -> keptPlace(ReferenceResolver.label(own), exactly = true)
            d != null -> null
            else -> args.string("place")?.let { keptPlace(it) }
        }
        val wanted = Avoid.of(args.string("avoid"))
        val avoid = if (preview) emptySet() else wanted.filter { it in route?.app()?.avoid.orEmpty() }.toSet()
        val response = when {
            d != null -> navigation.navigate(d.copy(way = Way(avoid = avoid)), preview)
            kept is Kept.One && places != null && !preview -> places.go(kept.place.name, avoid)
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
        val ends = running && (response as? NavigationResponse.Requested)?.shown != NavigationShown.PLACE_ONLY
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
                requestedMessage(r, preview) + (if (ends) " $REPLACES" else "") + when {
                    preview || wanted.isEmpty() -> ""
                    avoid == wanted -> " Without ${avoid.joinToString(" or ") { it.words }}."
                    else -> " ${r.app} doesn't take what to avoid from another app. You can choose it in ${r.app}'s own route settings."
                },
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
                ) + (if (ends) mapOf(REPLACED to JsonPrimitive(true)) else emptyMap()) + if (avoid.isEmpty()) emptyMap() else mapOf("avoid" to JsonArray(avoid.map { JsonPrimitive(it.words) })),
                outsideWords = true,
            ).copy(undo = if (preview || r.shown == NavigationShown.PLACE_ONLY) null else before.changed(ctx, was))
        }
    }

    override suspend fun takeBack(token: String): TakenBack = before.takeBack(token)

    /** Stop and new words keep the question open: an answer to it is new words too. */
    override fun onCancelled(cause: CancelCause) {
        if (cause == CancelCause.END || cause == CancelCause.DISCONNECT) offered = emptyMap()
    }

    /**
     * What was given as a ref, open or not, in either argument. It is never taken for a name or an address. "The second one" is
     * the ref of the second choice, for a model that wasn't given them because they stay on the phone.
     */
    private fun ref(args: ToolArgs): String? = listOf("place", "address").firstNotNullOfOrNull { p ->
        args.string(p)?.let { said -> said.takeIf { it.contains(REF, ignoreCase = true) } ?: ReferenceResolver.nth(said, offered.keys.toList()) }
    }

    /** The person picked the choice behind [ref] themselves: by its number or its name. */
    private fun chose(ref: String, ctx: ToolContext): Boolean =
        ReferenceResolver.nth(ctx.userText, offered.keys.toList()) == ref || ctx.said(offered[ref])

    /** The destination comes from the person, not from a page or a model: a found place, or words they used themselves. */
    private fun theirs(args: ToolArgs, ctx: ToolContext): Boolean {
        val item = args.item("destination")?.item
            ?: return ctx.said(args.string("address") ?: args.string("place"))
        if (item.eventPlace() != null) return item.eventMeant(ctx)
        return item.kind == SAVED_PLACE || "address" in item.fields || "latitude" in item.fields
    }

    private sealed interface Kept {
        class One(val place: SavedPlace) : Kept
        class Several(val names: List<String>) : Kept
        data object None : Kept
    }

    /** [exactly]: the place of that very name, which may fit others too. One they only went to counts where none they keep fits. */
    private suspend fun keptPlace(name: String, exactly: Boolean = false): Kept {
        fun fits(all: List<SavedPlace>) = if (exactly) all.filter { it.name == name } else SavedPlaces.match(name, all)
        val found = fits(places?.list().orEmpty()).ifEmpty { fits(places?.recent().orEmpty()) }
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
        args.item("destination")?.item?.let { return it.destination() }
        return args.string("address")?.let { NavDestination(null, it, it, null, null) }
    }

    private companion object {
        const val REF = "saved_place:"

        /** A fact, true where a route was running that this one ends. */
        const val REPLACED = "replaced_route"
        const val REPLACES = "It takes the place of the route you were on."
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
    override val sayings = Sayings(Topic.CAR, "How much fuel is left?", "How cold is it outside?")
    override val plain = PlainWords("The car's values were read.", "reading the car's values")
    override val description =
        "Read what the car reports: speed, gear, fuel level, outside temperature and more, or that it's unknown and why. Values are in the units the person chose: say them as given."
    override val params =
        listOf(Param("signal", ParamType.STRING, "Such as speed, fuel_level, outside_temp, or all."))
    override val capability = ToolCapability.VEHICLE_DATA
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf(
        "signal", "label", "value", "unit", "source", "trusted_source", "simulated", "age_ms", "freshness", "unknown_reason",
        "known_signals", "driving_decision", "driving_code", "stale_count",
    )
    override val ownMessages = true

    override fun told(result: ToolResult): String {
        fun ResultItem.text(field: String) = (fields[field] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
        val known = result.items.filter { it.text("unknown_reason") == null }
        return when {
            result.items.isEmpty() -> result.message
            known.isEmpty() -> "Your car doesn't tell ${if (result.items.size == 1) "the ${result.items.single().text("label")!!.lowercase()}" else "any of that"} right now."
            else -> known.take(MOST_TOLD).joinToString(" ") { r ->
                "${r.text("label")}: ${listOfNotNull(r.text("value")?.removeSuffix(".0"), r.text("unit")).joinToString(" ")}."
            }
        }
    }

    private companion object {
        const val MOST_TOLD = 5
    }

    override suspend fun suggestion(): Suggestion? = Suggestion("How much fuel is left?", now = true).takeIf {
        Signals.FUEL_LEVEL !in unreadable && monitor.view().signals.reading(Signals.FUEL_LEVEL).value is SignalValue.Numeric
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
        // Somebody who asks about the cold wants an answer, and not where it is from.
        val elsewhere = if (unknown > 0 && descriptors.singleOrNull()?.id == Signals.OUTSIDE_TEMP) " The weather where the person is has it, too." else ""
        return ctx.result(
            this,
            ResultStatus.OK,
            "${if (items.size == 1) "1 reading" else "${items.size} readings"}, $unknown unknown.$elsewhere ${sentenceOf(view.decision.sentence)}",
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
