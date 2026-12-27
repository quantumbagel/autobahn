// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import org.junit.Assert.*
import org.junit.Test

class WirelessExplanationTest {
    @Test fun keepCodesAndCertificateAdviceWithoutCableAdviceOrRawDetails() {
        for (code in DiagnosisCode.entries.filter { it.failure && it != DiagnosisCode.PERMISSION_DENIED }) {
            val view = wirelessExplanation(Diagnosis(code, detail = "private detail"))
            assertEquals(code.code, view.code)
            assertFalse(view.toString().contains("private detail"))
            assertFalse(view.toString().contains("USB"))
            assertFalse(view.toString().contains("plug", ignoreCase = true))
        }
        assertTrue("certificate" in wirelessExplanation(Diagnosis(DiagnosisCode.NO_IDENTITY)).actions.single())
        assertTrue("Wi-Fi" in wirelessExplanation(Diagnosis(DiagnosisCode.NO_VERSION_REQUEST)).sentence)
    }
}
