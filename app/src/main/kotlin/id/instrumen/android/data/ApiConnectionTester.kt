package id.instrumen.android.data

import id.instrumen.core.model.AppError
import id.instrumen.core.model.AppResult
import id.instrumen.core.network.ApiClientFactory
import id.instrumen.core.network.AuthTokenProvider
import id.instrumen.core.network.runApi
import id.instrumen.features.domain.ConnectionHealth
import id.instrumen.features.domain.ConnectionTester
import id.instrumen.features.domain.KeyTestResult

/**
 * Uji jaringan terhadap server nyata lewat stack P1 (`01` §2.1, §6.1–6.4).
 * Uji key memakai token yang baru ditempel TANPA menyimpannya; klien
 * ephemeral tersebut di-invalidasi dari cache factory setelah selesai.
 */
class ApiConnectionTester(
    private val factory: ApiClientFactory
) : ConnectionTester {

    override suspend fun testConnection(chatBaseUrl: String): AppResult<ConnectionHealth> =
        when (
            val created = factory.clientFor(
                baseUrl = chatBaseUrl,
                credentialId = null,
                authMode = "api_key",
                tokenProvider = AuthTokenProvider { null }
            )
        ) {
            is AppResult.Failure -> created
            is AppResult.Success -> probeHealth(created.value)
        }

    private suspend fun probeHealth(
        clients: id.instrumen.core.network.ApiClientSet
    ): AppResult<ConnectionHealth> =
        when (val health = runApi { clients.health.healthz() }) {
            is AppResult.Failure -> health
            is AppResult.Success -> probeReady(clients)
        }

    private suspend fun probeReady(
        clients: id.instrumen.core.network.ApiClientSet
    ): AppResult<ConnectionHealth> =
        when (val ready = runApi { clients.health.readyz() }) {
            is AppResult.Success -> AppResult.Success(
                ConnectionHealth(reachable = true, ready = ready.value.ready, readyModel = ready.value.model)
            )
            is AppResult.Failure -> AppResult.Success(ConnectionHealth(reachable = true, ready = false))
        }

    override suspend fun testKey(
        chatBaseUrl: String,
        token: String
    ): AppResult<KeyTestResult> {
        val credentialId = "ephemeral-" + token.hashCode()
        val clients = when (
            val created = factory.clientFor(
                baseUrl = chatBaseUrl,
                credentialId = credentialId,
                authMode = "api_key",
                tokenProvider = AuthTokenProvider { token }
            )
        ) {
            is AppResult.Success -> created.value
            is AppResult.Failure -> return created
        }
        try {
            return when (val result = runApi { clients.models.list() }) {
                is AppResult.Success -> AppResult.Success(KeyTestResult.OK)
                is AppResult.Failure ->
                    if (result.error.kind == AppError.Kind.FORBIDDEN) {
                        AppResult.Success(KeyTestResult.CHAT_ONLY_SCOPE)
                    } else {
                        result
                    }
            }
        } finally {
            factory.invalidate(chatBaseUrl, credentialId, "api_key")
        }
    }
}
