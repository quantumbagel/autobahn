// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.companion.ServiceRepair.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one setting of the phone's that the companion writes: it must never turn on, lose or change anything there. */
class ServiceRepairTest {
    private val mine = "a.b/a.b.control.Service"
    private val reader = "x.y/.Reader"

    /** Android as it was read on a tablet: a service that waits is bound once it was off the list. */
    private open class Phone(var list: String?, var binding: Set<String> = emptySet(), var bound: Set<String> = emptySet()) : ServiceRepair.Android {
        val written = ArrayList<String>()
        var asked = 0

        /** Happens while Android is asked for the nth time how far it is. */
        var meanwhile: Pair<Int, () -> Unit>? = null
        var binds = true

        override fun enabled() = list
        override fun enable(services: List<String>) {
            list = services.joinToString(":").ifEmpty { null }
            written += list.orEmpty()
            if (binds) bound = services.toSet() - binding
            binding = binding intersect services.toSet()
        }

        override fun state(): String {
            val ids = bound.joinToString { "Service[label=S, id=${it.replace("a.b/a.b.", "a.b/.")}, isDefault=false]" }
            val now = "     Bound services:{$ids}\n     Enabled services:{$list}\n" +
                    "     Binding services:{${binding.joinToString { "{$it}" }}}\n     Crashed services:{}\n"
            meanwhile?.takeIf { it.first == ++asked }?.second?.invoke()
            return now
        }

        override fun sleep(ms: Long) = Unit
    }

    @Test
    fun aServiceThatAndroidWaitsForIsOffForAMomentAndTheRestStaysAsItWas() {
        val phone = Phone("$mine:$reader", binding = setOf(mine), bound = setOf(reader))
        val repair = ServiceRepair(phone)
        assertEquals(Outcome.CONNECTED, repair.run(mine))
        assertEquals(listOf(reader, "$mine:$reader"), phone.written)
        phone.binding = setOf(mine)
        assertEquals("once is enough to tell whether it helps", Outcome.TRIED, repair.run(mine))
        assertEquals(2, phone.written.size)

        val alone = Phone("a.b/.control.Service", binding = setOf("a.b/.control.Service"))
        assertEquals(Outcome.CONNECTED, ServiceRepair(alone).run(mine))
        assertEquals("written as Android had it", "a.b/.control.Service", alone.list)
    }

    @Test
    fun nothingIsEverTurnedOnOrTouchedWithoutNeed() {
        // Turned off by the person in the moment in which Android was asked.
        val late = Phone("$reader:$mine", binding = setOf(mine))
        late.meanwhile = 1 to { late.list = reader }
        for ((phone, outcome) in listOf(
            Phone(reader, bound = setOf(reader)) to Outcome.NOT_ON,
            Phone(null) to Outcome.NOT_ON,
            Phone("$reader:$mine", bound = setOf(reader, mine)) to Outcome.NOT_STUCK,
            // Somebody else's service waits: that is theirs.
            Phone("$reader:$mine", binding = setOf(reader), bound = setOf(mine)) to Outcome.NOT_STUCK,
            late to Outcome.NOT_ON,
        )) {
            assertEquals(outcome, ServiceRepair(phone).run(mine))
            assertEquals(emptyList<String>(), phone.written)
        }
        assertEquals(Outcome.NOT_ON, ServiceRepair(Phone(mine)).run("a.b"))
    }

    @Test
    fun whatChangesMeanwhileStaysAndThePermissionComesBackWhateverGoesWrong() {
        val phone = Phone(mine, binding = setOf(mine))
        phone.meanwhile = 2 to { phone.list = reader }
        ServiceRepair(phone).run(mine)
        assertEquals("another service was turned on meanwhile", "$reader:$mine", phone.list)

        val stubborn = Phone("$reader:$mine", binding = setOf(mine)).apply { binds = false }
        assertEquals(Outcome.FAILED, ServiceRepair(stubborn).run(mine))
        assertEquals("$reader:$mine", stubborn.list)

        val dies = Phone("$reader:$mine", binding = setOf(mine))
        dies.meanwhile = 2 to { throw IllegalStateException("gone") }
        assertTrue(runCatching { ServiceRepair(dies).run(mine) }.isFailure)
        assertEquals("$reader:$mine", dies.list)
    }
}
