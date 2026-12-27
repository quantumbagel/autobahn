// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security review N5: an endpoint may carry a key in its query, and endpoints are stored in plain preferences. The
 * settings page warns; nothing is refused, so an endpoint that works today still works.
 */
class EndpointQueryCredentialTest {
    @Test
    fun aKeyLikeQueryParameterIsNamedForTheWarning() {
        assertEquals("key", EndpointPolicy.queryCredential("https://llm.example.test/v1/chat?key=x"))
        assertEquals("api_key", EndpointPolicy.queryCredential("https://llm.example.test/v1?alt=json&api_key=x"))
        assertEquals("access_token", EndpointPolicy.queryCredential("https://places.example.test/q?access_token=x"))
        assertEquals("sig", EndpointPolicy.queryCredential("https://search.example.test/s?SIG=x"))
    }

    @Test
    fun anOrdinaryQueryOrNoneGivesNoWarningAndNothingIsRefused() {
        assertNull(EndpointPolicy.queryCredential("https://llm.example.test/v1/chat"))
        assertNull(EndpointPolicy.queryCredential("https://llm.example.test/v1/chat?api-version=2026-01-01"))
        assertNull(EndpointPolicy.queryCredential("not a url"))
        assertTrue(EndpointPolicy.check("https://llm.example.test/v1/chat?key=x") is EndpointCheck.Ok)
    }
}
