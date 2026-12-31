// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R

@StringRes
internal fun pinName(pin: PlacePin): Int = if (pin == PlacePin.HOME) R.string.place_home else R.string.place_work
