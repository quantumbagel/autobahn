// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonTransformingSerializer

/** Development builds until 30 December 2026 kept a layout of more than four windows in `whole`, beside a part of it. */
@OptIn(ExperimentalSerializationApi::class)
internal object ScreenLayoutSerializer : JsonTransformingSerializer<ScreenLayout>(ScreenLayout.generatedSerializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement = (element as? JsonObject)?.get("whole") ?: element
}
