// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

// Builds before larger limits refuse a file with more than four windows or pins as a whole, and with it every saved
// layout in it. So what such a build reads is a layout it accepts, with four of the windows, and all of them are beside it
// in a field it ignores. A file within the old limits is written exactly as before.

/** What a build with the first limits accepts. Never change these two. */
private const val FIRST_PANES = 4
private const val FIRST_SHORTCUTS = 4

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private class StoredLayout(
    val panes: List<Pane>,
    val wide: LayoutNode,
    val compact: LayoutNode? = null,
    val portrait: LayoutNode? = null,
    val minimized: PaneId? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val alsoMinimized: List<PaneId> = emptyList(),
    /** The whole layout, when the fields above are only a part of it. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val whole: StoredLayout? = null,
) {
    constructor(l: ScreenLayout, whole: StoredLayout? = null) :
            this(l.panes, l.wide, l.compact, l.portrait, l.minimized, l.alsoMinimized, whole)

    fun layout(): ScreenLayout =
        whole?.layout() ?: ScreenLayout(panes, wide, compact, portrait, minimized, alsoMinimized)
}

/** This layout as a build with the first limits is given it: the windows on screen before the minimized ones, four in all. */
internal fun ScreenLayout.withinFirstLimits(): ScreenLayout {
    if (panes.size <= FIRST_PANES) return this
    val kept = (shownPanes + panes).map { it.id }.distinct().take(FIRST_PANES)
    val dropped = ids - kept.toSet()
    val minimized = minimizedPanes.filter { it in kept }
    return copy(
        panes = panes.filter { it.id in kept }, minimized = minimized.firstOrNull(), alsoMinimized = minimized.drop(1),
    ).mapArrangements { root -> dropped.fold(root) { tree, id -> tree.without(id) ?: tree } }
}

internal object ScreenLayoutSerializer : KSerializer<ScreenLayout> {
    override val descriptor: SerialDescriptor = StoredLayout.serializer().descriptor

    override fun serialize(encoder: Encoder, value: ScreenLayout) {
        val first = value.withinFirstLimits()
        val stored = if (first === value) StoredLayout(value) else StoredLayout(first, whole = StoredLayout(value))
        encoder.encodeSerializableValue(StoredLayout.serializer(), stored)
    }

    override fun deserialize(decoder: Decoder): ScreenLayout =
        decoder.decodeSerializableValue(StoredLayout.serializer()).layout()
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private class StoredRail(
    val dock: DockPosition = DockPosition.START,
    val shortcuts: List<Shortcut> = emptyList(),
    val autoDock: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val moreShortcuts: List<Shortcut> = emptyList(),
)

internal object RailConfigSerializer : KSerializer<RailConfig> {
    override val descriptor: SerialDescriptor = StoredRail.serializer().descriptor

    override fun serialize(encoder: Encoder, value: RailConfig) = encoder.encodeSerializableValue(
        StoredRail.serializer(),
        StoredRail(
            value.dock, value.shortcuts.take(FIRST_SHORTCUTS), value.autoDock, value.shortcuts.drop(FIRST_SHORTCUTS),
        ),
    )

    override fun deserialize(decoder: Decoder): RailConfig =
        decoder.decodeSerializableValue(StoredRail.serializer()).let { RailConfig(it.dock, it.shortcuts + it.moreShortcuts, it.autoDock) }
}
