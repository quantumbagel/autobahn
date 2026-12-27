// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.SessionStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UsbDiagnosisTest {
    private val auto = AccessoryFacts("Android", "Android Auto", "1.0")

    @Test
    fun theFilterMatchesTheRecordedStringsAndNothingElse() {
        assertTrue(AccessoryFilter.matches("Android", "Android Auto"))
        assertTrue(AccessoryFilter.matches("Android", "Android Open Automotive Protocol"))
        assertFalse(AccessoryFilter.matches("Google", "Android Auto"))
        assertFalse(AccessoryFilter.matches("Android", "Android Accessory"))
        assertFalse(AccessoryFilter.matches(null, null))
    }

    @Test
    fun theManifestFilterXmlSaysTheSameAsTheCode() {
        val xml = File("src/main/res/xml/car_accessory_filter.xml").readText()
        val pairs = Regex("""manufacturer="([^"]+)"\s+model="([^"]+)"""").findAll(xml)
            .map { it.groupValues[1] to it.groupValues[2] }.toSet()
        assertEquals(AccessoryFilter.MODELS.map { AccessoryFilter.MANUFACTURER to it }.toSet(), pairs)
    }

    private fun explain(code: DiagnosisCode, vararg obs: UsbObservation, others: List<String> = emptyList()) =
        UsbExplainer.explain(Diagnosis(code, SessionStage.AWAITING_VERSION), obs.toList(), others)

    @Test
    fun neverHandedOverExplainsTheDefaultHandlerAndTheReceiverSide() {
        val e = explain(
            DiagnosisCode.ACCESSORY_NOT_OFFERED,
            UsbObservation.Scan(emptyList(), null),
            others = listOf("Android Auto")
        )
        assertEquals("L01", e.code)
        assertTrue(e.actions.any { "Android Auto" in it && "Open by default" in it && "Clear default preferences" in it })
        assertTrue(e.actions.any { "car's side" in it })
    }

    @Test
    fun theThreeWaysOfNotGettingTheAccessoryAreDistinct() {
        val never = explain(DiagnosisCode.ACCESSORY_NOT_OFFERED)
        val busy = explain(
            DiagnosisCode.ACCESSORY_NOT_OFFERED,
            UsbObservation.AttachIntent(auto, true), UsbObservation.OpenResult(false),
        )
        val wrong = explain(
            DiagnosisCode.ACCESSORY_NOT_OFFERED,
            UsbObservation.Scan(listOf(AccessoryFacts("Acme", "Charger", null)), null),
        )
        val titles = listOf(never.title, busy.title, wrong.title)
        assertEquals(3, titles.toSet().size)
        assertEquals(3, listOf(never.sentence, busy.sentence, wrong.sentence).toSet().size)
        assertTrue(wrong.sentence.contains("Acme"))
    }

    @Test
    fun deniedSilentAndRejectedAreEachTheirOwnStory() {
        val denied = explain(
            DiagnosisCode.PERMISSION_DENIED,
            UsbObservation.PermissionRequested,
            UsbObservation.PermissionAnswered(PermissionOutcome.DENIED)
        )
        val silent = explain(DiagnosisCode.NO_VERSION_REQUEST, UsbObservation.OpenResult(true))
        val rejected = explain(DiagnosisCode.IDENTITY_REJECTED)
        val never = explain(DiagnosisCode.ACCESSORY_NOT_OFFERED)
        assertEquals(listOf("L02", "L03", "L05", "L01"), listOf(denied, silent, rejected, never).map { it.code })
        assertEquals(4, listOf(denied, silent, rejected, never).map { it.title }.toSet().size)
        assertTrue(denied.actions.any { "Allow" in it })
        assertTrue(silent.actions.any { "projection is enabled" in it })
        assertNotEquals(denied.sentence, silent.sentence)
    }

    @Test
    fun aPictureThePhoneCouldNotMakeIsExplainedAsThatAndNamesTheEncoder() {
        val all = dev.quantumbagel.autobahn.car.output.OutputProblem.Kind.entries.map {
            UsbExplainer.outputFailed(dev.quantumbagel.autobahn.car.output.OutputProblem(it, "c2.vendor.avc.encoder", "detail"))
        }
        assertTrue(all.all { it.code == "L09" })
        assertEquals(all.size, all.map { it.sentence }.toSet().size)
        assertTrue(all.all { e -> e.actions.any { "c2.vendor.avc.encoder" in it } })
    }

    @Test
    fun aPromptNobodyAnsweredIsNotTakenForADenial() {
        val denied = explain(DiagnosisCode.PERMISSION_DENIED, UsbObservation.PermissionAnswered(PermissionOutcome.DENIED))
        val unanswered = explain(
            DiagnosisCode.PERMISSION_DENIED,
            UsbObservation.PermissionRequested,
            UsbObservation.PermissionAnswered(PermissionOutcome.TIMED_OUT),
        )
        val notShown = explain(DiagnosisCode.PERMISSION_DENIED, UsbObservation.PermissionAnswered(PermissionOutcome.REQUEST_FAILED))
        assertEquals(listOf("L02", "L02", "L02"), listOf(denied, unanswered, notShown).map { it.code })
        assertEquals(3, listOf(denied, unanswered, notShown).map { it.title }.toSet().size)
        assertTrue(unanswered.sentence, "nobody answered" in unanswered.sentence)
        assertTrue(unanswered.actions.any { "answer the prompt on the phone" in it })
    }

    @Test
    fun listedButNoOpenResultIsNotMistakenForAnotherDefaultHandler() {
        val e = explain(DiagnosisCode.ACCESSORY_NOT_OFFERED, UsbObservation.Scan(listOf(auto), true))
        assertEquals("USB setup didn't finish", e.title)
        assertTrue(e.actions.any { "plug in again" in it })
    }

    @Test
    fun attachStormExplainsManualRecoveryInsteadOfBlamingAnotherApp() {
        val e = explain(DiagnosisCode.ACCESSORY_NOT_OFFERED, UsbObservation.AttachThrottled)
        assertTrue("paused" in e.sentence)
        assertTrue(e.actions.any { "Connect via USB" in it })
    }

    @Test
    fun everyCodeHasAnExplanation() {
        for (c in DiagnosisCode.entries) {
            val e = explain(c)
            assertEquals(c.code, e.code)
            assertTrue(c.name, e.sentence.isNotBlank() && e.title.isNotBlank())
        }
    }
}
