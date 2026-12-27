// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.car.output.LoadStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** What the app holds back for the car session of whichever source is in use ([Load]); nothing without one. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun carLoad(sources: Flow<CarSource>, scope: CoroutineScope): StateFlow<Load> =
    sources.flatMapLatest { it.state }.map { it.load }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, Load())

/** The rate a hosted app's window is asked for: the person's choice, unless the phone is too warm for more than 30. */
internal fun paneFps(chosen: Int?, load: Load): Int? = if (load.appsSlower) 30 else chosen

/** The one line in Control Center while something is held back; null when nothing is. */
@StringRes
internal fun loadLine(load: Load): Int? = when {
    load.step == LoadStep.FEWER_APPS -> R.string.load_hot
    load.step == LoadStep.PICTURE_SLOWER && load.memoryLow -> R.string.load_warm_picture_memory
    load.step == LoadStep.PICTURE_SLOWER -> R.string.load_warm_picture
    load.memoryLow -> R.string.load_memory
    load.step == LoadStep.APPS_SLOWER -> R.string.load_warm_apps
    else -> null
}
