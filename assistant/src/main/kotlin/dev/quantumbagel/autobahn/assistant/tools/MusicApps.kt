// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.dashboard.ScreenView
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.core.screen.PaneContent

/** Which app plays something for somebody who named none. Playing in the wrong one does no harm, so it is only asked where nothing tells. */
internal class MusicApps(private val apps: AppCatalogPort?, private val player: PlayerPort?, private val screen: () -> ScreenView?) {
    /** Without [one], [among] is what there is to choose from. */
    class Meant(val one: InstalledApp?, val among: List<InstalledApp>)

    fun app(packageName: String): InstalledApp? = apps?.installed()?.firstOrNull { it.packageName == packageName }

    /** What plays, else what played last, else the only one on screen, the only one there is, or the only one that is open. */
    suspend fun meant(): Meant {
        val installed = apps?.installed().orEmpty()
        val music = installed.filter { it.kind == AppKind.MUSIC }
        // A film that is paused says nothing about where songs are played.
        fun player(packageName: String?) = installed.firstOrNull { it.packageName == packageName && (it.kind == AppKind.MUSIC || it.kind == null) }
        val now = player?.current()
        val view = screen()
        fun only(shown: List<PaneContent>) = shown.mapNotNull { (it as? PaneContent.App)?.packageName }.toSet().let { on -> music.singleOrNull { it.packageName in on } }
        val one = now?.takeIf { it.playing }?.let { player(it.packageName) } ?: player(apps?.usual(AppKind.MUSIC)) ?: player(now?.packageName)
            ?: only(view?.panes.orEmpty().filter { it.visible }.map { it.content })
            ?: music.singleOrNull()
            ?: view?.let { v -> only((v.sets.flatMap { it.members } + v.putAway).map { it.content }) }
        return Meant(one, music)
    }
}
