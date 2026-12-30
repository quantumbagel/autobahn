// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a turn's results put on the screen. The tools here have names nothing knows. */
class TalkCardsTest {
    private var results = 0

    private fun result(card: Card? = null, items: List<ResultItem> = emptyList()) = ToolResult(
        "res-${++results}", "tool_$results", ResultStatus.OK, "", 0, verified = true, items = items, selectable = items.isNotEmpty(), card = card,
    )

    private fun TalkUiState.after(vararg results: ToolResult, chosen: Selection? = null) = TalkReducer.turnFinished(
        this, TurnOutcome(1, 1, InputMode.TYPED, TurnStatus.COMPLETED, "", emptyList(), results.map { ToolExecution("", it.tool, null, it) }), chosen,
    )

    private val TalkUiState.cards get() = entries.mapNotNull { (it as? ConversationEntry.Shown)?.shown }

    @Test
    fun aNewerCardAboutTheSameTakesThePlaceOfTheOldOne() {
        fun score(points: String) = Card("Game", Card.Facts(listOf(Fact(points, "Home"), Fact("3", "Away"))), about = "game:1")
        val list = Card("List", Card.Rows(listOf(Row("Milk"))))
        val once = TalkUiState().after(result(score("0")), result(list), result(score("7")))
        assertEquals(listOf(list, score("7")), once.cards.map { it.card })
        assertEquals(listOf(list, score("10")), once.after(result(score("10"))).cards.map { it.card })
    }

    @Test
    fun whatCanBeChosenIsShownWithoutACardToo() {
        val items = listOf("a" to "Garden", "b" to "Park").map { (id, name) -> ResultItem(id, "thing", mapOf("name" to JsonPrimitive(name))) }
        val found = result(items = items)
        val state = TalkUiState().after(found, result(Card("Nothing", Card.Rows(emptyList()))), chosen = Selection.Item(found.resultId, "b"))
        val shown = state.cards.single()
        assertEquals(listOf("Garden", "Park"), (shown.card.shape as Card.Rows).rows.map { it.title })
        assertEquals("b", shown.chosen)
        assertNull(TalkReducer.select(state, null).cards.single().chosen)
    }
}
