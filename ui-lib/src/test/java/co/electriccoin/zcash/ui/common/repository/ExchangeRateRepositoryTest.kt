package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.android.sdk.model.ObserveFiatCurrencyResult
import co.electriccoin.zcash.ui.common.datasource.ExchangeRateDataSource
import co.electriccoin.zcash.ui.common.provider.IsExchangeRateEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PreferredFiatProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Clock
import co.electriccoin.zcash.ui.common.datasource.ExchangeRateUnavailable
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateError
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.ContentConvertException
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Covers the synchronizer-route fallback decision and the failure classification used by
 * [ExchangeRateRepositoryImpl] when the CMC exchange-rate lookup fails or is unavailable (MOB-1124).
 */
class ExchangeRateRepositoryTest {
    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun anExplicitRefreshCanRecoverAfterTheFirstSdkLookupFails() = runTest {
        val enabled = MutableStateFlow<Boolean?>(null)
        val recovered = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD)
        val sdk = mockk<Synchronizer>(relaxed = true)
        val source = mockk<ExchangeRateDataSource> {
            coEvery { getExchangeRate(any()) } throws ExchangeRateUnavailable()
            every { observeSynchronizerRoute() } returnsMany listOf(
                flowOf(ObserveFiatCurrencyResult(isLoading = false)),
                flowOf(ObserveFiatCurrencyResult(isLoading = false, currencyConversion = recovered)),
            )
        }
        val repository = ExchangeRateRepositoryImpl(
            mockk<IsExchangeRateEnabledStorageProvider> { every { observe() } returns enabled },
            mockk<PreferredFiatProvider> { every { observe() } returns flowOf(FiatCurrency.USD) },
            source,
            mockk<SynchronizerProvider> { coEvery { getSynchronizer() } returns sdk },
            scope = backgroundScope,
        )
        val seen = mutableListOf<ExchangeRateState.Data>()
        backgroundScope.launch { repository.state.filterIsInstance<ExchangeRateState.Data>().collect { seen += it } }
        runCurrent()
        assertTrue(seen.isEmpty())
        enabled.value = true
        withTimeout(5000L) {
            val rates = repository.state.filterIsInstance<ExchangeRateState.Data>()
            val missing = rates.first { !it.isLoading }
            assertTrue(seen.first().isLoading)
            assertFalse(seen.first().isRefreshEnabled)
            assertNull(missing.currencyConversion)
            assertTrue(missing.isRefreshEnabled)
            missing.onRefresh()
            rates.first { it.currencyConversion == recovered && !it.isRefreshEnabled }
            coVerify(exactly = 2) { source.getExchangeRate(FiatCurrency.USD) }
        }
    }

    @Test
    fun fallsBackWhenCmcUnavailableAndFiatIsUsd() {
        assertTrue(
            shouldFallBackToSynchronizerRoute(isCmcAvailable = false, fiat = FiatCurrency.USD)
        )
    }

    @Test
    fun fallsBackWhenCmcUnavailableAndFiatIsNonUsd() {
        // CMC is the only rate source when unavailable, so the USD-only synchronizer route is used
        // regardless of the preferred fiat (e.g. a stale non-USD preference from a prior build).
        assertTrue(
            shouldFallBackToSynchronizerRoute(isCmcAvailable = false, fiat = FiatCurrency("EUR"))
        )
    }

    @Test
    fun fallsBackWhenCmcAvailableAndFiatIsUsd() {
        assertTrue(
            shouldFallBackToSynchronizerRoute(isCmcAvailable = true, fiat = FiatCurrency.USD)
        )
    }

    @Test
    fun doesNotFallBackWhenCmcAvailableAndFiatIsNonUsd() {
        // The synchronizer route only provides a USD rate, so it cannot serve a non-USD fiat.
        assertFalse(
            shouldFallBackToSynchronizerRoute(isCmcAvailable = true, fiat = FiatCurrency("EUR"))
        )
    }

    // region classifyExchangeRateError

    @Test
    fun classifiesMissingQuoteAsRateUnavailable() {
        assertEquals(
            ExchangeRateError.CMC_EXCHANGE_RATE_UNAVAILABLE,
            classifyExchangeRateError(ExchangeRateUnavailable(message = "Exchange rate not found in response"))
        )
    }

    @Test
    fun classifiesServerErrorAsServerConnectionError() =
        runTest {
            assertEquals(
                ExchangeRateError.CMC_SERVER_CONNECTION_ERROR,
                classifyExchangeRateError(httpFailure(HttpStatusCode.InternalServerError))
            )
        }

    @Test
    fun classifiesUnauthorizedAsServerConnectionError() =
        runTest {
            assertEquals(
                ExchangeRateError.CMC_SERVER_CONNECTION_ERROR,
                classifyExchangeRateError(httpFailure(HttpStatusCode.Unauthorized))
            )
        }

    @Test
    fun classifiesNotFoundAsServerConnectionError() =
        runTest {
            assertEquals(
                ExchangeRateError.CMC_SERVER_CONNECTION_ERROR,
                classifyExchangeRateError(httpFailure(HttpStatusCode.NotFound))
            )
        }

    @Test
    fun classifiesDnsFailureAsServerConnectionError() {
        assertEquals(
            ExchangeRateError.CMC_SERVER_CONNECTION_ERROR,
            classifyExchangeRateError(UnknownHostException("pro-api.coinmarketcap.com"))
        )
    }

    @Test
    fun classifiesMalformedResponseAsServerConnectionError() {
        // ktor's JsonConvertException is a ContentConvertException subtype, so this branch covers it.
        assertEquals(
            ExchangeRateError.CMC_SERVER_CONNECTION_ERROR,
            classifyExchangeRateError(ContentConvertException("Unexpected JSON payload"))
        )
    }

    @Test
    fun classifiesTimeoutAsTransient() {
        assertNull(classifyExchangeRateError(SocketTimeoutException("read timed out")))
    }

    @Test
    fun classifiesGenericConnectivityFailureAsTransient() {
        assertNull(classifyExchangeRateError(IOException("Connection reset")))
    }

    @Test
    fun classifiesUnknownFailureAsTransient() {
        assertNull(classifyExchangeRateError(RuntimeException("unexpected")))
    }

    /**
     * Drives a real [HttpClient] with `expectSuccess = true` against a [MockEngine] returning
     * [status], so the resulting exception is a genuine ktor `ResponseException` subtype
     * (ServerResponseException for 5xx, ClientRequestException for 4xx) rather than a hand-rolled
     * stand-in.
     */
    private suspend fun httpFailure(status: HttpStatusCode): Throwable =
        HttpClient(MockEngine { respond(content = "error", status = status) }) {
            expectSuccess = true
        }.use { client ->
            runCatching { client.get("https://example.test/") }.exceptionOrNull()
        } ?: error("Expected an HTTP failure for $status")

    // endregion
}
