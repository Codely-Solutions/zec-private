package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OptInExchangeRateUseCaseTest {
    private val router = mockk<NavigationRouter>(relaxed = true)
    private val error = mockk<ShowErrorUseCase>(relaxed = true)
    private val prefs = mockk<PreferenceProvider>()
    private val transport = WalletTransportAccess()
    private val useCase = OptInExchangeRateUseCase(
        router,
        mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns prefs },
        error,
        transport,
    )

    @Test
    fun conversionCannotReplaceTheEngineDuringSubmission() = runTest {
        transport.whileOperating { useCase(true, FiatCurrency.USD) }
        coVerify(exactly = 0) { prefs.putStringsWithRollbackIfAllowed(any(), any()) }
        verify(exactly = 1) { error(stringRes(R.string.tor_protection_wallet_busy)) }
        verify(exactly = 0) { router.back() }
        coEvery { prefs.putStringsWithRollbackIfAllowed(any(), any()) } returns true
        useCase(true, FiatCurrency.USD)
        verify(exactly = 1) { router.back() }
    }

    @Test
    fun oneCommitPerChoiceAndSkipPreservesCurrency() = runTest {
        for (enabled in listOf(true, false)) {
            for (fiat in listOf(FiatCurrency("EUR"), null)) {
                val expected = buildMap {
                    put(PreferenceKey("EXCHANGE_RATE_OPTED_IN"), null)
                    put(PreferenceKey("EXCHANGE_RATE_OPTED_IN_2"), enabled.toString())
                    if (fiat != null) put(PreferenceKey("preferred_fiat_currency"), "EUR")
                }
                coEvery { prefs.putStringsWithRollbackIfAllowed(expected, any()) } coAnswers {
                    assertTrue(secondArg<() -> Boolean>()())
                    true
                }
                useCase(enabled, fiat)
                coVerify(exactly = 1) { prefs.putStringsWithRollbackIfAllowed(expected, any()) }
            }
        }
        verify(exactly = 4) { router.back() }
        verify(exactly = 0) { error(any()) }
    }

    @Test
    fun failedCommitStaysOnScreenUntilRetrySucceeds() = runTest {
        coEvery { prefs.putStringsWithRollbackIfAllowed(any(), any()) } throws IOException() andThen true
        useCase(true, FiatCurrency.USD)
        verify(exactly = 0) { router.back() }
        verify(exactly = 1) { error(stringRes(R.string.currency_conversion_save_failed)) }
        useCase(true, FiatCurrency.USD)
        verify(exactly = 1) { router.back() }
    }

    @Test
    fun leavingInvalidatesWaitingCommitAndSuppressesLateNavigation() = runTest {
        val started = CompletableDeferred<() -> Boolean>()
        coEvery { prefs.putStringsWithRollbackIfAllowed(any(), any()) } coAnswers {
            started.complete(secondArg())
            kotlinx.coroutines.awaitCancellation()
        }
        val job = launch { useCase(false) }
        val allowed = started.await()
        job.cancelAndJoin()
        assertFalse(allowed())
        verify(exactly = 0) { router.back() }
        verify(exactly = 0) { error(any()) }
    }
}
