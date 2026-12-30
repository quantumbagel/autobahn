// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.tools.AppGoal
import dev.quantumbagel.autobahn.assistant.tools.AppName
import dev.quantumbagel.autobahn.assistant.tools.AppStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a model writes a step, and which control of a real app's screen it means. */
class AppNamesTest {
    private fun fits(name: String, label: String) = AppName(name).fits(UiNode("0.1", "button", label, emptySet()))

    @Test
    fun aNameIsFoundInWhateverWayTheAppWritesIt() {
        for ((name, label) in listOf(
            "Skylark" to "11\nSkylark\n2021", "Season 2" to "Season 2\nSeason 2", "Episode 8" to "EPISODE 8\nUP NEXT", "season two" to "Season 2", "Staffel 2" to "2. Staffel",
            "Second season" to "Season 2", "S2 E2" to "Season 2 Episode 2", "Musica" to "M\u00fasica", "NASA's site" to "NASA\u2019s site",
            "Sky Lark" to "11\nSkylark\n2021", "Skylark" to "Sky Lark: Bridge of Sorrows",
        )) assertNotNull("$name in $label", fits(name, label))
        assertEquals("exactly it before what only contains it", listOf(0, 3), listOf(fits("Skylark", "Skylark\n2021"), fits("Skylark", "Skylark: Bridge of Sorrows\n2022")))
        assertNotNull(fits("Episode 2", "S2:E2 - Watch It Go"))
        assertNotNull(fits("Episode 2", "2. Watch It Go"))
        for ((name, label) in listOf("Episode 2" to "EPISODE 12", "Season 1" to "S11", "Episode 2" to "Watch It Go", "Play" to "Playlist", "Skylark" to "2021")) assertNull("$name in $label", fits(name, label))
        assertEquals(0, AppName("#0.1").fits(UiNode("0.1", "button", null, emptySet())))
    }

    @Test
    fun stepsAreUnderstoodAsAPersonSaysThem() {
        fun tap(s: String) = (AppStep.of(s) as AppStep.Tap).name.said
        assertEquals(listOf("Search", "Season 2", "Add to queue", "#0.1"), listOf("tap Search", "open \"Season 2\"", "press Add to queue.", "tap #0.1").map(::tap))
        val typed = AppStep.of("type \"see you in Berlin\" in Message") as AppStep.Type
        assertEquals("see you in Berlin" to "Message", typed.text to typed.into?.said)
        assertEquals("tea in the garden", (AppStep.of("type tea in the garden") as AppStep.Type).text)
        assertTrue(AppStep.of("back") is AppStep.Back && AppStep.of("enter") is AppStep.Enter && AppStep.of("scroll down") is AppStep.Scroll)
        assertEquals("Reviews", (AppStep.of("scroll to Reviews") as AppStep.Scroll).to?.said)
        for (s in listOf("play Skylark season 2 episode 3", "play Skylark S2E3", "watch Skylark, season two, episode three", "play season 2 episode 3 of Skylark")) {
            val p = AppStep.of(s) as AppStep.Play
            assertEquals(s, listOf("Skylark", 2, 3), listOf(p.title.removePrefix("of ").trim(), p.season, p.episode))
        }
        assertEquals(listOf("Low Tide Lights", null), (AppStep.of("play Low Tide Lights") as AppStep.Play).let { listOf(it.title, it.season) })
        for (s in listOf("go to example.com", "open www.example.com")) assertEquals(s, "address bar", (AppStep.of(s) as AppStep.Type).into?.said)
        assertEquals("a page of the app, and no site", "Settings", tap("go to Settings"))
        assertTrue(AppName("the address bar").isField(UiNode("0.1", "address_field", "news.example.test", emptySet())))
        for (s in listOf("dance", "tap 50% 62%", "tap 120% 20% Claim")) assertEquals(AppStep.None(s), AppStep.of(s))
        for (s in listOf("tap 50% 62.5% Claim", "tap at 50%, 62.5% \"Claim\"", "press 50 % 62.5 %: Claim")) {
            assertEquals(s, Triple(0.5f, 0.625f, "Claim"), (AppStep.of(s) as AppStep.Place).let { Triple(it.x, it.y, it.name) })
        }
        assertEquals("a name with a number in it is a name", "50 songs", tap("tap 50 songs"))
        assertEquals(5_000L, (AppStep.of("wait 5 s") as AppStep.Pause).ms)
        assertEquals(AppGoal.Plays(null), AppGoal.of("plays"))
        for (s in listOf("Skylark season 2 plays", "Skylark season 2 is playing", "plays Skylark season 2")) assertEquals(s, AppGoal.Plays("Skylark season 2"), AppGoal.of(s))
        assertEquals(AppGoal.Shows(AppName("Season 2")), AppGoal.of("shows Season 2"))
        assertEquals(AppGoal.Gone(AppName("Cancel")), AppGoal.of("Cancel is gone"))
    }
}
