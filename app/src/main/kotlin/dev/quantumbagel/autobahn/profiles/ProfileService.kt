// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.carlink.CarPreference
import dev.quantumbagel.autobahn.carlink.CarPreferences
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.replace
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.nio.file.Path

/** The assistant's reply preferences, read and written through `:assistant-android`'s public settings intents. */
interface AssistantPreferencesPort {
    fun read(): ProfileAssistant?

    fun apply(preferences: ProfileAssistant)

    companion object {
        val NONE: AssistantPreferencesPort = object : AssistantPreferencesPort {
            override fun read(): ProfileAssistant? = null
            override fun apply(preferences: ProfileAssistant) = Unit
        }
    }
}

/** The rest of what is the person's own, each through its owner. Called where the editor (and the automation engine) runs. */
interface PersonalSettings {
    fun automations(): List<AutomationRule>

    /** Adds [rule] without an approval, as every new rule. */
    fun propose(rule: AutomationRule): RuleChange

    suspend fun places(): List<ProfilePlace>

    /** Keeps [more] too. Returns those that were not kept. */
    suspend fun keepPlaces(more: List<ProfilePlace>): List<ProfilePlace>

    fun apps(): List<ProfileApp>

    fun apply(app: ProfileApp)

    fun units(): UnitChoice

    fun apply(units: UnitChoice)
}

/** An app the profile names that is not installed here. Its window, or its [pinned] place on the rail, waits for it. */
data class MissingApp(val screen: String, val packageName: String, val label: String, val pinned: Boolean = false)

/** Content this build cannot show now. An app window waits for App windows; anything else (a widget) becomes empty. */
data class UnsupportedContent(val screen: String, val label: String, val reason: String)

/** A screen that does not fit a display: it is still imported where it is the live screen, refused as a saved one. */
data class FitLine(val screen: String, val display: String, val detail: String)

/** What importing a profile will do, shown before anything changes. [LIVE] names the live screen in these lists. */
data class ProfilePreview(
    val profile: ProfileFile,
    /** The live screen as it will be imported: only content this build has no way to show is emptied, never an app window. */
    val live: ScreenDocument,
    val added: List<String>,
    val replaced: List<String>,
    /** Saved screens over the limit of saved screens, or that do not fit a display: not imported. */
    val skipped: List<String>,
    val missingApps: List<MissingApp>,
    val unsupported: List<UnsupportedContent>,
    val fit: List<FitLine>,
    /** The wallpaper the profile names when it is not on this phone (the profile has the name only). */
    val missingWallpaper: String?,
    val cars: Int,
    val assistant: Boolean,
    /** The automations to add, by name. One that is here already, word for word, is not among them. */
    val automations: List<String>,
    val places: Int,
    val apps: Int,
    val units: UnitChoice?,
    /** The saved screens to import, prepared like [live]. */
    internal val screens: List<ProfileNamedScreen>,
) {
    companion object {
        const val LIVE: String = ""
    }
}

/** One thing of a profile that was not applied, by its name ([ProfilePreview.LIVE]: the live screen), and why. */
data class NotApplied(val name: String, val reason: String)

/** The live screen went from revision [before] to [after] by the import. */
data class HomeChange(val before: Long, val after: Long)

/** What applying a profile came to. */
sealed interface ApplyOutcome {
    /** What is here could not be saved first, so nothing was changed. */
    data object NoSafetyCopy : ApplyOutcome

    /**
     * What was there before is in the backup. [home]: null when the live screen was left alone. [kept]: saved screens of the
     * same name that the person chose to keep. [stopped]: something failed on the way, and what came after it was not tried.
     */
    data class Applied(
        val home: HomeChange?, val screens: List<String>, val automations: List<String>, val kept: List<String>,
        val refused: List<NotApplied>, val stopped: Boolean = false,
    ) : ApplyOutcome
}

/**
 * Export and import of profiles ([ProfileFile]). Everything that changes a screen goes through [editor]: saved
 * screens with `PutNamedScreen`, the live screen with one `ReplaceScreen` (so Undo, or [undoHome], brings the previous one
 * back). Before an import the current profile is written to
 * [backup], so saved screens it replaces can be brought back by importing that file. The backup is written through
 * `:vehicle`'s [StoreFiles.replace] (forced to storage before the rename), so a power cut leaves the previous backup or
 * the new one, never a torn file. Call where the editor runs.
 */
class ProfileService(
    private val editor: () -> ScreenEditor?,
    private val cars: CarPreferences,
    private val assistant: AssistantPreferencesPort,
    private val personal: PersonalSettings,
    private val installed: InstalledApps,
    private val capability: CapabilityCheck,
    private val fit: FitValidator,
    private val displays: () -> List<DisplayProfile>,
    private val wallpaperExists: (String) -> Boolean,
    private val backup: Path,
    private val newRequestId: () -> String,
    private val files: StoreFiles = StoreFiles.SYSTEM,
) {
    suspend fun export(): ProfileFile {
        val e = checkNotNull(editor()) { "Home has not opened its screens yet" }
        val live = e.saved
        return ProfileFile(
            live = ProfileScreen(live.layout, live.rail, live.theme, live.activeScreen),
            screens = e.namedScreenLayouts.map { ProfileNamedScreen(it.name, it.layout) },
            cars = cars.all().map { (k, p) -> ProfileCar(k, p.lastScreen, p.defaultScreen, p.themeMode) },
            assistant = assistant.read(),
            automations = personal.automations()
                .map { ProfileAutomation(it.id, it.name, it.trigger, it.conditions, it.actions, it.limits) },
            places = personal.places(),
            apps = personal.apps(),
            units = personal.units().name,
        )
    }

    private fun ProfileAutomation.rule() = AutomationRule(id, name, trigger, conditions, actions, limits)

    /** The automations of [profile] that are not here yet, each under an id that nothing here has. */
    private fun newAutomations(profile: ProfileFile): List<AutomationRule> {
        val here = personal.automations()
        val taken = here.map { it.id }.toMutableSet()
        return profile.automations.map { it.rule() }
            .filterNot { rule -> here.any { it.name == rule.name && it.fingerprint == rule.fingerprint } }
            .map { rule ->
                val id = generateSequence(1) { it + 1 }
                    .map { n -> if (n == 1) rule.id else "${rule.id.take(MAX_ID - 4)}-$n" }.first(taken::add)
                rule.copy(id = id)
            }
    }

    fun preview(profile: ProfileFile): ProfilePreview {
        val e = checkNotNull(editor()) { "Home has not opened its screens yet" }
        val missing = mutableListOf<MissingApp>()
        val unsupported = mutableListOf<UnsupportedContent>()
        val liveLayout = prepare(PROFILE_LIVE, profile.live.layout, missing, unsupported)
        val rail = profile.live.rail
        rail.shortcuts.filterNot { installed.isInstalled(it.packageName) }
            .mapTo(missing) { MissingApp(PROFILE_LIVE, it.packageName, it.label ?: it.packageName, pinned = true) }
        val wallpaper = profile.live.theme.wallpaper
        val missingWallpaper = wallpaper?.takeUnless(wallpaperExists)
        val theme = if (missingWallpaper != null) profile.live.theme.copy(wallpaper = null) else profile.live.theme
        val live = e.live.copy(layout = liveLayout, rail = rail, theme = theme)

        val existing = e.namedScreens
        val fitLines = mutableListOf<FitLine>()
        fitLines += fitOf(PROFILE_LIVE, live)
        val prepared = mutableListOf<ProfileNamedScreen>()
        val skipped = mutableListOf<String>()
        var room = ScreenLimits.MAX_NAMED_SCREENS - existing.size
        for (s in profile.screens) {
            val layout = prepare(s.name, s.layout, missing, unsupported)
            val lines = fitOf(s.name, live.copy(layout = layout))
            fitLines += lines
            val replaces = existing.any { ScreenNames.same(it, s.name) }
            when {
                lines.isNotEmpty() -> skipped += s.name
                !replaces && room <= 0 -> skipped += s.name
                else -> {
                    if (!replaces) room--
                    prepared += ProfileNamedScreen(s.name, layout)
                }
            }
        }
        return ProfilePreview(
            profile = profile,
            live = live,
            added = prepared.filter { p -> existing.none { ScreenNames.same(it, p.name) } }.map { it.name },
            replaced = prepared.filter { p -> existing.any { ScreenNames.same(it, p.name) } }.map { it.name },
            skipped = skipped,
            missingApps = missing,
            unsupported = unsupported,
            fit = fitLines,
            missingWallpaper = missingWallpaper,
            cars = profile.cars.size,
            assistant = profile.assistant != null,
            automations = newAutomations(profile).map { it.name },
            places = profile.places.size,
            apps = profile.apps.size,
            units = profile.units?.let(UnitChoice::of),
            screens = prepared,
        )
    }

    /**
     * Applies [preview] after the person confirmed. Saved screens of the same name are replaced only with
     * [replaceExisting] (they cannot be brought back by Undo; the backup has them). Writes the backup first and
     * changes nothing if it cannot be written. Fails only before the first change; a failure after it is in the outcome.
     */
    suspend fun apply(preview: ProfilePreview, replaceExisting: Boolean): ApplyOutcome {
        val e = checkNotNull(editor()) { "Home has not opened its screens yet" }
        try {
            writeBackup(safetyCopy(preview.profile))
        } catch (x: IOException) {
            return ApplyOutcome.NoSafetyCopy
        }
        var home: HomeChange? = null
        val screens = mutableListOf<String>()
        val automations = mutableListOf<String>()
        val kept = mutableListOf<String>()
        val refused = mutableListOf<NotApplied>()
        fun submit(name: String, op: EditOp, confirmed: Boolean = false): EditResult.Committed? =
            when (val r =
                e.submit(EditRequest(newRequestId(), EditSource.IMPORT, e.live.revision, op, confirmed = confirmed))) {
                is EditResult.Committed -> r
                is EditResult.Rejected -> null.also { refused += NotApplied(name, r.reason) }
            }
        val stopped = try {
            for (s in preview.screens) {
                val replaces = e.namedScreens.any { ScreenNames.same(it, s.name) }
                if (replaces && !replaceExisting) {
                    kept += s.name
                    continue
                }
                submit(s.name, EditOp.PutNamedScreen(s.name, s.layout, replace = replaces), confirmed = replaces)
                    ?.let { screens += s.name }
            }
            submit(
                PROFILE_LIVE,
                EditOp.ReplaceScreen(preview.live.layout, preview.live.rail, preview.live.theme, keepsMissingApps = true),
            )?.let { home = HomeChange(it.previousRevision, it.revision) }
            for (c in preview.profile.cars) {
                cars.put(c.car, CarPreference(c.lastScreen, c.themeMode, c.defaultScreen))
            }
            preview.profile.assistant?.let(assistant::apply)
            for (rule in newAutomations(preview.profile)) {
                when (val change = personal.propose(rule)) {
                    is RuleChange.Changed -> automations += rule.name
                    is RuleChange.Invalid ->
                        refused += NotApplied(rule.name, change.problems.joinToString(" ") { it.message })
                    is RuleChange.NotSaved ->
                        refused += NotApplied(rule.name, "It couldn't be saved. Check free storage and try again.")
                    else -> refused += NotApplied(rule.name, "It couldn't be added.")
                }
            }
            personal.keepPlaces(preview.profile.places)
                .mapTo(refused) { NotApplied(it.label, "It couldn't be saved. You may have too many saved places.") }
            preview.profile.apps.forEach(personal::apply)
            preview.units?.let(personal::apply)
            false
        } catch (x: CancellationException) {
            throw x
        } catch (x: RuntimeException) {
            true
        }
        return ApplyOutcome.Applied(home, screens, automations, kept, refused, stopped)
    }

    /**
     * What is here, to go back to after [incoming]. An export leaves out apps that are at their defaults; the ones that
     * [incoming] sets are in this one, so that going back sets them to their defaults again.
     */
    private suspend fun safetyCopy(incoming: ProfileFile): ProfileFile {
        val now = export()
        val known = now.apps.map { it.packageName }.toSet()
        return now.copy(apps = now.apps + incoming.apps.map { it.packageName }.filter { it !in known }.map { ProfileApp(it) })
    }

    /** Takes back [change] alone. False, and nothing happens, once anything else changed the live screen since. */
    fun undoHome(change: HomeChange): Boolean {
        val request = EditRequest(newRequestId(), EditSource.IMPORT, change.after, EditOp.RestoreRevision(change.before))
        return editor()?.submit(request) is EditResult.Committed
    }

    fun backupAvailable(): Boolean = try {
        files.exists(backup)
    } catch (x: IOException) {
        false
    }

    fun readBackup(): ProfileRead = try {
        ProfileCodec.decode(files.read(backup))
    } catch (x: IOException) {
        ProfileRead.Refused("Couldn't read your setup from before the last restore.")
    }

    private fun writeBackup(profile: ProfileFile) {
        files.replace(backup, ProfileCodec.encode(profile).toByteArray(Charsets.UTF_8))
    }

    /** [layout] with what cannot be shown here noted. App windows stay, whatever they are waiting for. */
    private fun prepare(
        screen: String,
        layout: ScreenLayout,
        missing: MutableList<MissingApp>,
        unsupported: MutableList<UnsupportedContent>,
    ): ScreenLayout = layout.copy(panes = layout.panes.map { pane ->
        val c = pane.content
        val keep = when {
            c is PaneContent.App && !installed.isInstalled(c.packageName) -> {
                missing += MissingApp(screen, c.packageName, c.label ?: c.packageName)
                true
            }

            else -> when (val v = capability.check(c)) {
                CapabilityVerdict.Supported -> true
                is CapabilityVerdict.Unsupported -> {
                    unsupported += UnsupportedContent(screen, label(c), v.reason)
                    c is PaneContent.App
                }
            }
        }
        if (keep) pane else pane.copy(content = PaneContent.Empty)
    })

    private fun label(c: PaneContent): String = when (c) {
        is PaneContent.App -> c.label ?: c.packageName
        is PaneContent.Widget -> c.label ?: c.provider.packageName
        is PaneContent.Tile -> c.tileId
        PaneContent.Empty -> "empty"
    }

    private fun fitOf(screen: String, doc: ScreenDocument): List<FitLine> =
        fit.validate(doc, displays()).map { FitLine(screen, it.profile ?: "", it.detail) }

    private companion object {
        val PROFILE_LIVE = ProfilePreview.LIVE

        /** `:vehicle`'s longest rule id. */
        const val MAX_ID = 40
    }
}
