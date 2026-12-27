// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pre-flight check the Car screen page shows before the first drive and after "Connect via USB" finds
 * nothing: what Autobahn can see without special access (USB accessories listed, permission held, other apps that
 * declare the car's accessory filter or are known projection apps), each finding with a code of the L01-L03 family and
 * one thing to do. Fake facts; the Android side only gathers them.
 */
class CarPreflightTest {
    private val car = AccessoryFacts("Android", "Android Auto", "1.0")
    private val androidAuto = OtherHandler(
        "Android Auto", CarPreflight.ANDROID_AUTO, listOf(AccessoryFilterEntry("Android", "Android Auto", null)),
        knownProjectionApp = true,
    )
    private val printer =
        OtherHandler("Print helper", "com.example.print", listOf(AccessoryFilterEntry("Acme", "Printer", null)))
    private val unreadable = OtherHandler("Gadget", "com.example.gadget", entries = null)

    private fun facts(
        accessories: List<AccessoryFacts>? = emptyList(),
        permitted: Boolean? = null,
        others: List<OtherHandler>? = emptyList(),
        supported: Boolean? = true,
    ) = PreflightFacts(supported, accessories, permitted, others)

    @Test
    fun androidAutoInstalledIsNamedWithHowToClearItsDefaultBeforeAnyCable() {
        val lines = CarPreflight.check(facts(others = listOf(androidAuto, printer)))
        val aa = lines.single { "Android Auto" in it.title }
        assertEquals("L01", aa.code)
        assertTrue(aa.sentence, "Clear default preferences" in aa.sentence)
        assertTrue(aa.sentence, "can't change this for you" in aa.sentence)
        assertTrue(
            "an app whose filter cannot match a car is not listed: $lines",
            lines.none { "Print helper" in it.title })
        val plug = lines.first()
        assertNull("nothing plugged in is not a fault", plug.code)
        assertTrue(plug.sentence, "choose autobahn" in plug.sentence.lowercase())
    }

    @Test
    fun aTestHandlerIsRecognizableWithoutConcealingTheActualAndroidDefault() {
        val pkg = "dev.quantumbagel.autobahn.car.test"
        val f = facts(others = listOf(OtherHandler(pkg, pkg, entries = null)))
        val conflict = CarPreflight.check(f).single { it.needsAttention }
        assertEquals("L01", conflict.code)
        assertEquals(listOf("Autobahn car tests"), CarPreflight.otherHandlerLabels(f))
        assertTrue(pkg !in conflict.title && pkg in conflict.sentence)
    }

    @Test
    fun anAppWhoseFilterCannotBeReadIsListedAsOneThatMayTakeTheCar() {
        val lines = CarPreflight.check(facts(others = listOf(unreadable)))
        assertTrue(lines.toString(), lines.any { it.code == "L01" && "Gadget" in it.title })
        assertEquals(listOf("Gadget"), CarPreflight.otherHandlerLabels(facts(others = listOf(unreadable, printer))))
    }

    @Test
    fun aConnectedCarWithoutPermissionIsL02AndWithPermissionIsReady() {
        val asked = CarPreflight.check(facts(accessories = listOf(car), permitted = false)).first()
        assertEquals("L02", asked.code)
        assertTrue(asked.sentence, "choose autobahn" in asked.sentence.lowercase())
        assertTrue(asked.needsAttention)
        val ready = CarPreflight.check(facts(accessories = listOf(car), permitted = true)).first()
        assertNull(ready.code)
        assertFalse(ready.needsAttention)
        assertTrue(ready.sentence, "Connect via USB" in ready.sentence)
    }

    @Test
    fun anAccessoryThatIsNotACarAndAPhoneWithoutAccessoryModeAreL01() {
        val other = CarPreflight.check(facts(accessories = listOf(AccessoryFacts("Acme", "Dock", "2")))).first()
        assertEquals("L01", other.code)
        assertTrue(other.sentence, "Acme" in other.sentence)
        val unsupported = CarPreflight.check(facts(supported = false))
        assertTrue(unsupported.toString(), unsupported.any { it.code == "L01" && "accessory mode" in it.sentence })
        assertTrue(unsupported.single { it.code == "L01" }.title.startsWith("This phone can't connect"))
    }

    @Test
    fun whatCouldNotBeSeenIsSaidAndNoOtherAppIsTold() {
        val unknown = CarPreflight.check(facts(accessories = null, others = null))
        assertEquals(unknown.toString(), 2, unknown.count { !it.known && !it.needsAttention })
        assertTrue(CarPreflight.check(facts()).all { it.known })
        val clear = CarPreflight.check(facts(others = emptyList()))
        assertTrue(clear.toString(), clear.any { it.code == null && "No other app" in it.title })
        assertFalse(clear.any { it.code == "L01" })
    }

    @Test
    fun anInstalledProjectionAppAndroidDoesNotListIsSaidWithoutBlame() {
        val idle = androidAuto.copy(listed = false)
        val lines = CarPreflight.check(facts(others = listOf(idle)))
        assertTrue(lines.toString(), lines.any { it.code == null && it.title == "Android Auto is installed" })
        assertTrue(lines.none { it.code == "L01" })
        assertEquals(emptyList<String>(), CarPreflight.otherHandlerLabels(facts(others = listOf(idle))))
    }

    @Test
    fun theL01ExplanationAfterAFailedLookNamesTheAppsThePreflightFound() {
        val labels = CarPreflight.otherHandlerLabels(facts(others = listOf(androidAuto, printer)))
        assertEquals(listOf("Android Auto"), labels)
        val e = UsbExplainer.explain(Diagnosis(DiagnosisCode.ACCESSORY_NOT_OFFERED), emptyList(), labels)
        assertTrue(e.actions.toString(), e.actions.any { "Android Auto" in it && "Clear default preferences" in it })
    }
}
