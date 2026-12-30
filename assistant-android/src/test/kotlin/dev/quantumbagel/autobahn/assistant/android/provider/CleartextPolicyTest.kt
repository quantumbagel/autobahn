// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * F-13: plain http is possible only in debug builds and only to this device's loopback names, and the endpoint policy
 * says exactly what the network security config permits. On the JVM the cleartext policy itself does not apply (it is
 * Android's), so this reads the config the debug build ships and checks the policy against it; a device check is in
 * the README.
 */
class CleartextPolicyTest {
    @Test
    fun `release refuses every plain http address, debug allows only localhost and 127_0_0_1`() {
        for (url in listOf("http://localhost/v1", "http://127.0.0.1:8080/v1/chat/completions")) {
            assertTrue(url, EndpointPolicy.check(url, loopbackHttp = true) is EndpointCheck.Ok)
            assertEquals(url, EndpointCheck.Invalid(EndpointProblem.NOT_HTTPS), EndpointPolicy.check(url, loopbackHttp = false))
        }
        assertEquals(EndpointCheck.Invalid(EndpointProblem.NOT_HTTPS), EndpointPolicy.check("http://10.0.2.2/v1", loopbackHttp = true))
        assertTrue(EndpointPolicy.check("https://llm.example.test/v1", loopbackHttp = false) is EndpointCheck.Ok)
        assertTrue("these tests run the debug variant", BuildPolicy.LOOPBACK_HTTP)
    }

    /** Without a network such a server is still asked; every other one is out of reach. */
    @Test
    fun `only a loopback address is on this phone`() {
        for (url in listOf("http://localhost:8080/v1", "http://127.0.0.1/v1", "https://[::1]/v1")) assertTrue(url, EndpointPolicy.onThisPhone(url))
        for (url in listOf("https://192.168.1.20/v1", "https://127.0.0.1.example.test/v1", "")) assertFalse(url, EndpointPolicy.onThisPhone(url))
    }

    @Test
    fun `the debug network security config permits cleartext to exactly the policy's names`() {
        val config = File("src/debug/res/xml/assistant_network_security_config.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(config)
        val base = doc.getElementsByTagName("base-config").item(0)
        assertEquals("false", base.attributes.getNamedItem("cleartextTrafficPermitted").nodeValue)
        val domains = doc.getElementsByTagName("domain")
        val names = (0 until domains.length).map { domains.item(it).textContent.trim() }.toSet()
        assertEquals(setOf("localhost", "127.0.0.1"), names)
        assertTrue(File("src/debug/AndroidManifest.xml").readText().contains("@xml/assistant_network_security_config"))
        assertFalse("release has no cleartext config", File("src/release/res/xml/assistant_network_security_config.xml").exists())
        assertFalse(File("src/release/AndroidManifest.xml").exists())
    }
}
