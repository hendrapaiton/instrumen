package id.instrumen.core.datastore

import id.instrumen.core.datastore.security.CredentialMetadataLookup
import id.instrumen.core.datastore.security.CredentialProvider
import id.instrumen.core.datastore.security.CredentialRef
import id.instrumen.core.datastore.security.CredentialSecretStore
import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.model.CredentialKind
import id.instrumen.core.model.CredentialStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialProviderTest {

    private class FakeStore : CredentialSecretStore {
        val entries = mutableMapOf<String, String>()
        var loadCount = 0

        override fun save(
            storageKey: String,
            credentialId: String,
            profileId: String,
            secret: String
        ) {
            entries[entryKey(storageKey, credentialId, profileId)] = secret
        }

        override fun load(
            storageKey: String,
            credentialId: String,
            profileId: String
        ): String? {
            loadCount++
            return entries[entryKey(storageKey, credentialId, profileId)]
        }

        override fun delete(storageKey: String) {
            entries.keys.removeAll { it.startsWith("$storageKey|") }
        }

        override fun listEntryFiles(): List<String> = entries.keys.toList()

        override fun deleteEntryFile(fileName: String): Boolean {
            val prefix = fileName.removeSuffix(".bin")
            val existed = entries.keys.any { it.startsWith("$prefix|") }
            entries.keys.removeAll { it.startsWith("$prefix|") }
            return existed
        }

        override fun deleteAllEntries() {
            entries.clear()
        }

        private fun entryKey(
            storageKey: String,
            credentialId: String,
            profileId: String
        ): String = "$storageKey|$credentialId|$profileId"
    }

    private fun ref(status: CredentialStatus = CredentialStatus.ACTIVE) = CredentialRef(
        id = "cred-1",
        profileId = "prof-1",
        storageKey = "cred-1",
        kind = CredentialKind.API_KEY,
        status = status
    )

    private fun provider(
        store: FakeStore,
        ref: CredentialRef?
    ): CredentialProvider = CredentialProvider(
        store = store,
        lookup = CredentialMetadataLookup { _, _ -> ref }
    )

    @Test
    fun returnsRedactedActiveSecret() = runTest {
        val store = FakeStore().apply { save("cred-1", "cred-1", "prof-1", "llm_test_secretvalue") }
        val result = provider(store, ref()).tokenFor("prof-1", CredentialKind.API_KEY)
        val secret = (result as AppResult.Success).value
        assertEquals("llm_test_secretvalue", secret.reveal())
        assertEquals("***", secret.toString())
        assertFalse(secret.toString().contains("llm_test_secretvalue"))
    }

    @Test
    fun rejectsNonActiveCredential() = runTest {
        val store = FakeStore().apply { save("cred-1", "cred-1", "prof-1", "llm_test_secretvalue") }
        val result = provider(store, ref(CredentialStatus.INVALID)).tokenFor("prof-1", CredentialKind.API_KEY)
        val error = (result as AppResult.Failure).error
        assertEquals(AppError.Kind.CREDENTIALS, error.kind)
        assertEquals("credential_not_active", error.errorCode)
    }

    @Test
    fun rejectsMissingMetadataAndMissingSecret() = runTest {
        val missing = provider(FakeStore(), null).tokenFor("prof-1", CredentialKind.API_KEY)
        assertEquals("missing_credential", (missing as AppResult.Failure).error.errorCode)

        val noSecret = provider(FakeStore(), ref()).tokenFor("prof-1", CredentialKind.API_KEY)
        assertEquals("decrypt_failed", (noSecret as AppResult.Failure).error.errorCode)
    }

    @Test
    fun cachesSecretUntilInvalidated() = runTest {
        val store = FakeStore().apply { save("cred-1", "cred-1", "prof-1", "llm_test_secretvalue") }
        val provider = provider(store, ref())
        provider.tokenFor("prof-1", CredentialKind.API_KEY)
        provider.tokenFor("prof-1", CredentialKind.API_KEY)
        assertEquals(1, store.loadCount)

        provider.invalidate("cred-1")
        provider.tokenFor("prof-1", CredentialKind.API_KEY)
        assertEquals(2, store.loadCount)
        assertTrue(provider.cachedToken("cred-1") != null)
    }
}
