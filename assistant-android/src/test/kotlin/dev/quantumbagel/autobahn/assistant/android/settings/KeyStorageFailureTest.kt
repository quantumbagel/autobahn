// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.TEST_KEY
import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTestResult
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.SecretCipher
import dev.quantumbagel.autobahn.assistant.android.provider.SecretProblem
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** F-21: a Keystore failure while saving a key is shown on the settings page as a typed problem, not lost. */
class KeyStorageFailureTest {
    /** The Keystore refuses (a locked or broken key store): encrypting throws. */
    private class BrokenKeystore : SecretCipher by FakeCipher() {
        override fun encrypt(plain: ByteArray): ByteArray = throw IllegalStateException("keystore unavailable")
    }

    @Test
    fun `a key that cannot be stored shows a storage problem and nothing is stored`() = runTest {
        val vaults = CredentialField.entries.associateWith { f ->
            CredentialVault(MemoryStorage(), if (f == CredentialField.PROVIDER_KEY) BrokenKeystore() else FakeCipher())
        }
        val controller = SettingsController(
            store = AssistantSettingsStore(InMemoryKeyValueStore()),
            vaults = vaults,
            memory = LongTermMemory(InMemoryPreferenceStore(), Clock { 0 }),
            access = object : SpecialAccessControls {
                override fun mediaAccess() = SpecialAccessState()
                override fun setMediaAccessComponent(on: Boolean) = Unit
                override fun assistedControl() = SpecialAccessState()
                override fun setAssistedControlComponent(on: Boolean) = Unit
                override fun restrictedSettingsLikely() = false
            },
            screens = object : SystemScreens {
                override fun notificationAccess() = Unit
                override fun accessibility() = Unit
                override fun appInfo() = Unit
            },
            scope = backgroundScope,
            tester = { ConnectionTestResult.NotConfigured },
            apps = { emptyList() },
            permissions = { null },
        )
        controller.onIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY))
        assertEquals(CredentialField.PROVIDER_KEY to SecretProblem.STORAGE, controller.state.value.credentialProblem)
        assertEquals(VaultState.Empty, controller.state.value.credentials[CredentialField.PROVIDER_KEY])
    }
}
