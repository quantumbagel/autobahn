// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.prefs

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The first-launch answer: where Autobahn will mainly be used. */
enum class StartChoice { THIS_DEVICE, CAR_SCREEN }

/**
 * Device preferences that are not part of the screen document. Layout, rail and theme live in the document and change
 * only through the editor; this does not travel with an imported profile.
 */
interface AppPrefs {
    /** Null until the first-launch question is answered. */
    var startChoice: StartChoice?

    /** App windows was turned on, and not turned off since: its helper may be started again when Autobahn is opened. */
    var keepAppWindowsOn: Boolean

    /**
     * The one answer an earlier build kept for every car, if apps may go on there while the phone is locked. Null without one.
     * Each car has its own now ([dev.quantumbagel.autobahn.carlink.CarsWhileLocked]), and this is cleared once it was moved there.
     */
    var earlierCarAnswer: Boolean?

    /**
     * In a car that is allowed while the phone is locked, apps go on there too. Off unless the person turned it on: Android 17 can get stuck behind its lock
     * screen when windows change their display, which only this makes them do (`:windows`' README, "While the phone is locked").
     */
    var appsWhileLocked: Boolean
}

class InMemoryAppPrefs(
    override var startChoice: StartChoice? = null,
    override var keepAppWindowsOn: Boolean = false,
    override var earlierCarAnswer: Boolean? = null,
    override var appsWhileLocked: Boolean = false,
) : AppPrefs

/** [AppPrefs] in a private [SharedPreferences] file, opened by [open] on first use. Reads the disk: not on Main. */
class SharedPreferencesAppPrefs(open: () -> SharedPreferences) : AppPrefs {
    private val prefs by lazy(open)

    override var startChoice: StartChoice?
        get() = prefs.getString(KEY_START, null)?.let { v -> StartChoice.entries.firstOrNull { it.name == v } }
        set(value) {
            prefs.edit { if (value == null) remove(KEY_START) else putString(KEY_START, value.name) }
        }

    override var keepAppWindowsOn: Boolean
        get() = prefs.getBoolean(KEY_APP_WINDOWS, false)
        set(value) = prefs.edit { putBoolean(KEY_APP_WINDOWS, value) }

    override var earlierCarAnswer: Boolean?
        get() = if (prefs.contains(KEY_CAR_WHILE_LOCKED)) prefs.getBoolean(KEY_CAR_WHILE_LOCKED, false) else null
        set(value) = prefs.edit { if (value == null) remove(KEY_CAR_WHILE_LOCKED) else putBoolean(KEY_CAR_WHILE_LOCKED, value) }

    override var appsWhileLocked: Boolean
        get() = prefs.getBoolean(KEY_APPS_WHILE_LOCKED, false)
        set(value) = prefs.edit { putBoolean(KEY_APPS_WHILE_LOCKED, value) }

    companion object {
        const val FILE: String = "autobahn-prefs"
        private const val KEY_START = "start_choice"
        private const val KEY_APP_WINDOWS = "keep_app_windows_on"
        private const val KEY_CAR_WHILE_LOCKED = "car_while_locked"
        private const val KEY_APPS_WHILE_LOCKED = "apps_while_locked"
    }
}

/**
 * The preferences the first screen needs, read once by [preload] on a worker that `Application.onCreate` starts
 * first. Until then [answer] is null and nothing here touches the disk: the activity shows its background frame
 * ([Route.Starting]) and waits, it never guesses. Afterwards the answer is in memory; an answer the person gives is
 * kept at once and written through ([SharedPreferences.edit] applies asynchronously).
 *
 * [open] builds the stored preferences; it is called once, on the preloading thread.
 */
class PreloadedAppPrefs(open: () -> AppPrefs) : AppPrefs {
    /** What is stored: [choice] null means the first-launch question was never answered. */
    data class Answer(val choice: StartChoice?, val keepAppWindowsOn: Boolean = false, val appsWhileLocked: Boolean = false)

    private val stored by lazy(open)
    private val known = MutableStateFlow<Answer?>(null)

    /** Null until [preload] has read the stored answer. */
    val answer: StateFlow<Answer?> = known.asStateFlow()

    /** Reads the stored answer, once. Call off the main thread. */
    @Synchronized
    fun preload() {
        if (known.value != null) return
        known.value = Answer(stored.startChoice, stored.keepAppWindowsOn, stored.appsWhileLocked)
    }

    /** The stored answer; reads it here if [preload] has not run yet (so call off the main thread until it has). */
    override var startChoice: StartChoice?
        get() = known.value?.choice ?: run {
            preload()
            known.value?.choice
        }
        set(value) {
            synchronized(this) {
                preload()
                known.value = known.value?.copy(choice = value)
                stored.startChoice = value
            }
        }

    override var keepAppWindowsOn: Boolean
        get() {
            preload()
            return known.value?.keepAppWindowsOn == true
        }
        set(value) {
            synchronized(this) {
                preload()
                known.value = known.value?.copy(keepAppWindowsOn = value)
                stored.keepAppWindowsOn = value
            }
        }

    override var appsWhileLocked: Boolean
        get() {
            preload()
            return known.value?.appsWhileLocked == true
        }
        set(value) {
            synchronized(this) {
                preload()
                known.value = known.value?.copy(appsWhileLocked = value)
                stored.appsWhileLocked = value
            }
        }

    override var earlierCarAnswer: Boolean?
        get() = stored.earlierCarAnswer
        set(value) {
            stored.earlierCarAnswer = value
        }
}
