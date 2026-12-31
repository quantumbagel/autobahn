// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.Manifest
import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidCalendar

/**
 * What one feature needs from Android. In the car the phone is away and nobody can be asked there, so it is allowed beforehand, on
 * Autobahn's Setup page. A feature has its row by being on the list: [ownNeeds] for this module's, `AssistantDeps.needs` for the app's.
 */
class CarNeed(
    /** Unique among them. */
    val id: String,
    /** What the person gets, in one or two words. */
    @param:StringRes val title: Int,
    /** What it is needed for, in one short sentence. Two lines beside a button at the most. */
    @param:StringRes val reason: Int,
    /** Permissions that Android asks about in a dialog. */
    val permissions: List<String> = emptyList(),
    /** A switch in Android's settings, which only the person can turn on there. */
    val switch: AndroidSwitch? = null,
    /** What to do once Android doesn't ask any more, where allowing it in App info isn't enough. */
    @param:StringRes val refused: Int? = null,
    /** Whether something would use it now. What nothing uses has no row. */
    val used: (assistantOn: Boolean) -> Boolean = { true },
)

/** One switch in Android's settings. */
interface AndroidSwitch {
    /** The feature can use it now. */
    fun on(): Boolean

    /** Has Android list Autobahn on that page. It takes Android a moment, so this comes well before [open]. */
    fun offer() {}

    /** Turns on what Autobahn itself has to have on for the feature, and opens Android's page with the switch unless that is on there already. */
    fun open()

    /** What to do on the page that [open] opens, where that isn't turning Autobahn on there. */
    @get:StringRes
    val how: Int? get() = null

    /** Android may keep it grey for a copy that didn't come from a store, until that is allowed in App info. */
    val restricted: Boolean

    /** It is on, but Android didn't connect it: off and on again helps. */
    val stuck: Boolean get() = false
}

/** What the button of a row does next. */
enum class NeedStep {
    READY,

    /** Android asks, right here. */
    ASK,

    /** Android doesn't ask any more. It can only be allowed in App info. */
    REFUSED,
    SWITCH,

    /** The person was at the switch and came back without it, and Android restricts this copy. */
    RESTRICTED,

    /** The switch is on and does nothing until it was off once. */
    STUCK,
}

/** [need] as it stands. [missing]: the permissions Android would be asked for. */
data class NeedRow(val need: CarNeed, val step: NeedStep, val missing: List<String> = emptyList())

/** What still waits for the person: a row each on Setup. */
val AssistantSettingsUiState.needsWaiting: List<NeedRow> get() = needs.filter { it.step != NeedStep.READY }

/** How far the person has come with [needs]. Android says what is allowed; the rest is what happened on the page. */
internal class CarNeeds(private val needs: List<CarNeed>, private val assistantOn: () -> Boolean = { true }, private val permitted: (String) -> Boolean) {
    init {
        require(needs.map { it.id }.toSet().size == needs.size) { "two needs have the same id" }
    }

    private var opened: String? = null

    /** Whose switch the person has been to, and came back without. */
    private val tried = HashSet<String>()
    private val refused = HashSet<String>()
    private val offered = HashSet<String>()

    fun rows(): List<NeedRow> = needs.filter { it.used(assistantOn()) }.map { need ->
        val missing = need.permissions.filterNot(permitted)
        val switch = need.switch
        when {
            missing.any { it in refused } -> NeedRow(need, NeedStep.REFUSED, missing)
            missing.isNotEmpty() -> NeedRow(need, NeedStep.ASK, missing)
            switch?.stuck == true -> NeedRow(need, NeedStep.STUCK)
            switch == null || switch.on() -> NeedRow(need, NeedStep.READY)
            need.id in tried && switch.restricted -> NeedRow(need, NeedStep.RESTRICTED)
            else -> NeedRow(need, NeedStep.SWITCH)
        }
    }

    /** Prepares the switches that something would use now, each once. */
    fun offer() = needs.filter { it.switch != null && it.used(assistantOn()) && it.id !in offered }.forEach {
        offered += it.id
        it.switch?.offer()
    }

    /** Android answered. [silently]: those it refused without showing its question. */
    fun answered(silently: Set<String>) {
        refused += silently
    }

    /** Back from Android's settings. */
    fun returned() {
        opened?.let { tried += it }
        opened = null
    }

    /** The button of the row called [id], where Android doesn't ask in place. */
    fun press(id: String, appInfo: () -> Unit) {
        val row = rows().firstOrNull { it.need.id == id } ?: return
        when (row.step) {
            NeedStep.SWITCH -> {
                opened = id
                row.need.switch?.open()
            }

            NeedStep.RESTRICTED -> {
                // The switch itself again next: by then Android has let go of it, or says so once more.
                tried -= id
                appInfo()
            }

            NeedStep.STUCK -> row.need.switch?.open()
            NeedStep.REFUSED -> appInfo()
            NeedStep.READY, NeedStep.ASK -> Unit
        }
    }
}

/** What the features of this module need. All but the music and [repliesByVoice] are the assistant's, so they wait until it is on. */
internal fun ownNeeds(access: SpecialAccessControls, screens: SystemScreens, repliesByVoice: () -> Boolean): List<CarNeed> {
    val music = object : AndroidSwitch {
        override fun on() = access.mediaAccess()
        override fun open() = screens.notificationAccess()
        override val restricted get() = access.restrictedSettingsLikely()
    }
    val apps = object : AndroidSwitch {
        override fun on() = access.assistedControl() != ServiceState.OFF
        override fun offer() = screens.offerAccessibility()
        override fun open() = screens.accessibility()
        override val restricted get() = access.restrictedSettingsLikely()
        override val stuck get() = access.assistedControl() == ServiceState.STUCK
    }
    fun ask(id: String, @StringRes title: Int, @StringRes reason: Int, permissions: List<String>) = CarNeed(id, title, reason, permissions) { it }
    return listOf(
        CarNeed("microphone", R.string.assistant_need_microphone, R.string.assistant_need_microphone_why, listOf(Manifest.permission.RECORD_AUDIO)) {
            it || repliesByVoice()
        },
        CarNeed("music", R.string.assistant_need_music, R.string.assistant_need_music_why, switch = music),
        ask("contacts", R.string.assistant_need_contacts, R.string.assistant_need_contacts_why, listOf(Manifest.permission.READ_CONTACTS)),
        ask(
            "calls", R.string.assistant_need_calls, R.string.assistant_need_calls_why,
            listOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS),
        ),
        CarNeed(
            "texting", R.string.assistant_need_texting, R.string.assistant_need_texting_why, listOf(Manifest.permission.SEND_SMS),
            refused = if (access.restrictedSettingsLikely()) R.string.assistant_need_texting_refused else null,
        ) { it },
        ask("calendar", R.string.assistant_need_calendar, R.string.assistant_need_calendar_why, AndroidCalendar.PERMISSIONS),
        CarNeed("apps", R.string.assistant_need_apps, R.string.assistant_need_apps_why, switch = apps) { it },
    )
}
