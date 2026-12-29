package co.electriccoin.zcash.ui.common.provider

import android.util.Log
import co.electriccoin.zcash.global.WalletSdkTransportGate
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

interface HttpClientProvider {
    suspend fun create(): HttpClient

    /**
     * Returns a client that always routes over Tor, regardless of the user's Tor preference. Used for
     * documented feature-specific exceptions, such as the CMC conversion feed (MOB-1378).
     */
    suspend fun createTor(): HttpClient

    suspend fun supportsKtorTimeouts(): Boolean = true
}

class HttpClientProviderImpl(
    private val synchronizerProvider: SynchronizerProvider,
    private val isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    private val transportGate: WalletSdkTransportGate = WalletSdkTransportGate(),
) : HttpClientProvider {
    override suspend fun create(): HttpClient =
        if (supportsKtorTimeouts()) {
            createDirect(kotlinx.coroutines.currentCoroutineContext()[QuoteAdmission])
        } else {
            createTor()
        }

    override suspend fun supportsKtorTimeouts(): Boolean {
        transportGate.requireAccess()
        val usesTor = isTorEnabledStorageProvider.get()
        transportGate.requireAccess()
        return usesTor != true
    }

    override suspend fun createTor(): HttpClient {
        transportGate.requireAccess()
        // Waiting for the SDK happens before HTTP timeouts start. Never switch routes on timeout.
        val synchronizer = withTimeoutOrNull(DEFAULT_REQUEST_TIMEOUT_MILLIS) {
            awaitTorSynchronizer()
        } ?: throw IOException("Wallet unavailable for Tor")
        transportGate.requireAccess()
        return synchronizer.getTorHttpClient {
            configureHttpClient(installTimeouts = false)
        }
    }

    private suspend fun awaitTorSynchronizer(): cash.z.ecc.android.sdk.Synchronizer =
        coroutineScope {
            val pending = async { synchronizerProvider.getSynchronizer() }
            val stopped = async { transportGate.restartRequired.first { it } }
            try {
                select {
                    stopped.onAwait { error("Wallet transport requires a restart") }
                    pending.onAwait { it }
                }
            } finally {
                pending.cancel()
                stopped.cancel()
            }
        }

    @Suppress("MagicNumber")
    private fun createDirect(admission: QuoteAdmission?) =
        HttpClient(OkHttp) {
            configureHttpClient(installTimeouts = true)
            engine {
                // MOB-1378: Currency Conversion exchange rates must only ever be fetched over Tor (the
                // in-app copy promises rates are fetched over Tor to protect the user's IP). CMCApiProvider
                // already routes through createTor(), so this clearnet client should never see a CMC
                // request — this interceptor is a backstop that fails loudly if a future caller regresses
                // to create(), rather than silently leaking the user's IP / request timing.
                addNetworkInterceptor(walletNetworkAdmission(transportGate, admission))
                addInterceptor { chain ->
                    if (!transportGate.available) throw IOException("Wallet transport unavailable")
                    if (chain
                            .request()
                            .url.host
                            .isExchangeRateHost()
                    ) {
                        throw ClearnetExchangeRateBlockedError()
                    }
                    chain.proceed(chain.request())
                }
            }
            install(HttpRequestRetry) {
                maxRetries = MAX_RETRIES
                retryIf { request, response ->
                    transportGate.available && request.attributes.quoteAllowed() &&
                        !request.url.toString().isVotingHelperPath() &&
                        !request.url.host.isExchangeRateHost() &&
                        response.status.value in 500..599
                }
                retryOnExceptionIf { request, _ ->
                    transportGate.available && request.attributes.quoteAllowed() &&
                        !request.url.toString().isVotingHelperPath() &&
                        !request.url.host.isExchangeRateHost()
                }
                exponentialDelay()
            }
        }

    private fun <T : HttpClientEngineConfig> HttpClientConfig<T>.configureHttpClient(
        installTimeouts: Boolean
    ) {
        transportGate.requireAccess()
        install(walletAdmission(transportGate::requireAccess))
        install(ContentNegotiation) { json() }
        if (installTimeouts) {
            install(HttpTimeout) {
                requestTimeoutMillis = DEFAULT_REQUEST_TIMEOUT_MILLIS
                socketTimeoutMillis = DEFAULT_REQUEST_TIMEOUT_MILLIS
                connectTimeoutMillis = DEFAULT_CONNECT_TIMEOUT_MILLIS
            }
        }
        install(Logging) {
            logger = KtorLogger()
            // Bodies and URL parameters carry wallet data in debug builds too. Quote lifecycle
            // diagnostics record bounded stage metadata without exposing payloads or URLs.
            level = LogLevel.NONE
            sanitizeHeader { header -> header in SANITIZED_HEADERS }
        }
        expectSuccess = true
    }
}

private class KtorLogger : Logger {
    override fun log(message: String) {
        message.chunked(MAX_LOG_CHUNK).forEach { Log.d("HttpClient", it) }
    }

    private companion object {
        const val MAX_LOG_CHUNK = 3900
    }
}

private fun String.isVotingHelperPath(): Boolean =
    contains("/shielded-vote/v1/shares") ||
        contains("/shielded-vote/v1/share-status/")

// MOB-1378: the CMC quote API is the exchange-rate provider; requests to it must never leave over the
// direct (clearnet) client. Matched on the host (not a substring of the full URL) so a path or query
// that happens to echo the host can't trigger a false match. The host literal lives in CMCApiProvider.
private fun String.isExchangeRateHost(): Boolean = this == CMC_API_HOST

/**
 * MOB-1378: raised by the direct (clearnet) client's backstop interceptor when an exchange-rate request
 * would leave over clearnet. This is an unrecoverable invariant violation — a caller regressing from
 * createTor() to create() for the CMC host — not a network condition to recover from. Extends
 * [AssertionError] (an `Error`, not an `Exception`) so it is NOT swallowed by the `catch (Exception)`
 * fallbacks downstream (e.g. ExchangeRateRepository) and instead crashes the app loudly. OkHttp's async
 * dispatch rethrows non-IOException throwables on its dispatcher thread, so this propagates to the
 * uncaught-exception handler rather than corrupting the call.
 */
class ClearnetExchangeRateBlockedError :
    AssertionError(
        "Exchange rate fetching over clearnet is not allowed while Tor is disabled"
    )

private const val MAX_RETRIES = 4
private const val DEFAULT_REQUEST_TIMEOUT_MILLIS = 120_000L
private const val DEFAULT_CONNECT_TIMEOUT_MILLIS = 15_000L

// Credential-bearing headers redacted from logs even in debug. The shared client also serves the
// CMC quote API (X-CMC_PRO_API_KEY) and the voting helper (X-Helper-Token).
private val SANITIZED_HEADERS = setOf(HttpHeaders.Authorization, "X-CMC_PRO_API_KEY", "X-Helper-Token")
