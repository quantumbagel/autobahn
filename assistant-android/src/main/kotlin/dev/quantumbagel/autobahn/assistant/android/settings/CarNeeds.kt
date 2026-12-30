// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.Manifest
import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidCalendar

/**
 * What one feature needs from Android. In the car the phone is away and nobody can be asked there, so it is allowed beforehand, on
 * the page "Ready for the car". A feature has its row by being on the list: [ownNeeds] for this module's, `AssistantDeps.needs` for
 * the app's.
 */
class CarNeed(
    /** Unique among them. */
    val id: String,
    /** What the person gets, in one or two words. */
    @param:StringRes val title: Int,
    /** What it is needed for, in one short sentence. */
    @param:StringRes val reason: Int,
    /** Permissions that Android asks about in a dialog. */
    val permissions: List<String> = emptyList(),
    /** A switch in Android's settings, which only the person can turn on there. */
    val switch: AndroidSwitch? = null,
)

/** One switch in Android's settings. */
interface AndroidSwitch {
    /** The feature can use it now. */
    fun on(): Boolean

    /** Turns on what Autobahn has to have on for it, and opens the page with the switch if that isn't enough. */
    fun open()

    /** Android may keep it grey for a copy that didn't come from a store, until that is allowed in App info. */
    val restricted: Boolean

    /** It is on, but Android didn't connect it: off and on again helps. */
    val stuck: Boolean get() = false
}

/** What the one button of a row does next. */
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

/** How far the person has come with [needs]. Android says what is allowed; the rest is what happened on the page. */
internal class CarNeeds(private val needs: List<CarNeed>, private val permitted: (String) -> Boolean) {
    init {
        require(needs.map { it.id }.toSet().size == needs.size) { "two needs have the same id" }
    }

    private var opened: String? = null
    private val tried = HashSet<String>()
    private val refused = HashSet<String>()

    fun rows(): List<NeedRow> = needs.map { need ->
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

    /** Android answered. [silently]: those it refused without showing its question. */
    fun answered(silently: Set<String>) {
        refused += silently
    }

    /** Back from Android's settings. */
    fun returned() {
        opened?.let { tried += it }
        opened = null
    }

    /** The button of [id]'s row, where Android doesn't ask here. */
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

/** What the features of this module need. [settings] turns on Autobahn's own switch, which Android's is for. */
internal fun ownNeeds(access: SpecialAccessControls, screens: SystemScreens, settings: (SettingsIntent) -> Unit): List<CarNeed> {
    fun switch(state: () -> SpecialAccessState, wanted: SettingsIntent, page: () -> Unit) = object : AndroidSwitch {
        override fun on() = state().let { it.componentEnabled && it.grantedInAndroid }

        override fun open() {
            if (!state().componentEnabled) settings(wanted)
            if (!state().grantedInAndroid || stuck) page()
        }

        override val stuck get() = state().stuck

        override val restricted get() = access.restrictedSettingsLikely()
    }
    return listOf(
        CarNeed("microphone", R.string.assistant_need_microphone, R.string.assistant_need_microphone_why, listOf(Manifest.permission.RECORD_AUDIO)),
        CarNeed("contacts", R.string.assistant_need_contacts, R.string.assistant_need_contacts_why, listOf(Manifest.permission.READ_CONTACTS)),
        CarNeed(
            "calls", R.string.assistant_need_calls, R.string.assistant_need_calls_why,
            listOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS),
        ),
        CarNeed(
            "texting", R.string.assistant_need_texting,
            if (access.restrictedSettingsLikely()) R.string.assistant_need_texting_why_restricted else R.string.assistant_need_texting_why,
            listOf(Manifest.permission.SEND_SMS),
        ),
        CarNeed("calendar", R.string.assistant_need_calendar, R.string.assistant_need_calendar_why, AndroidCalendar.PERMISSIONS),
        CarNeed(
            "music", R.string.assistant_need_music, R.string.assistant_need_music_why,
            switch = switch(access::mediaAccess, SettingsIntent.SetMediaAccess(true), screens::notificationAccess),
        ),
        CarNeed(
            "apps", R.string.assistant_need_apps, R.string.assistant_need_apps_why,
            switch = switch(access::assistedControl, SettingsIntent.SetAssistedControl(true), screens::accessibility),
        ),
    )
}
