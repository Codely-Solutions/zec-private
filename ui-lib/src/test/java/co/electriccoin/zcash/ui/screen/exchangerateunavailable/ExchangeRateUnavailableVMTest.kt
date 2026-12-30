package co.electriccoin.zcash.ui.screen.exchangerateunavailable

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.OptInExchangeRateUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateError
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByFiatDisplayName
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The exchange-rate-unavailable sheet (MOB-1124): its copy names the currency that failed,
 * "Switch to USD" opts in with USD as the preferred fiat, and "Continue in ZEC"/back simply dismiss
 * without changing anything.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ExchangeRateUnavailableVMTest {
    @Test
    fun titleAndSubtitleNameTheFailedCurrency() {
        val vm = vm(expectedCurrency = FiatCurrency("JPY"))

        val state = vm.state.value

        // Title uses the currency code, subtitle uses the localized display name.
        assertEquals(stringRes(R.string.send_currencyUnavailable_title, "JPY"), state.title)
        assertEquals(
            stringRes(
                R.string.send_currencyUnavailable_desc,
                stringResByFiatDisplayName(FiatCurrency("JPY"))
            ),
            state.subtitle
        )
    }

    @Test
    fun fallsBackToUsdCopyWhenStateIsNotData() {
        val vm = vm(repositoryState = ExchangeRateState.OptIn)

        assertEquals(stringRes(R.string.send_currencyUnavailable_title, "USD"), vm.state.value.title)
    }

    @Test
    fun switchToUsdOptsInWithUsd() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val state = vm().state.value
                state.switchToUsdButton.onClick()
                state.switchToUsdButton.onClick()
                advanceUntilIdle()

                coVerify(exactly = 1) { save(true, FiatCurrency.USD) }
                verify(exactly = 1) { router.back() }
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun continueInZecDismissesWithoutChangingAnything() {
        vm().state.value.continueInZecButton.onClick()
        assertDismissOnly()
    }

    @Test
    fun backDismissesWithoutChangingAnything() {
        vm().state.value.onBack()
        assertDismissOnly()
    }

    private fun assertDismissOnly() {
        verify(exactly = 1) { router.back() }
        coVerify(exactly = 0) { save(any(), any()) }
    }

    private val router = mockk<NavigationRouter>(relaxed = true)
    private val save = mockk<OptInExchangeRateUseCase> {
        coEvery { this@mockk(true, FiatCurrency.USD) } coAnswers { router.back() }
    }

    private fun vm(
        expectedCurrency: FiatCurrency = FiatCurrency("JPY"),
        repositoryState: ExchangeRateState = dataState(expectedCurrency),
    ) = ExchangeRateUnavailableVM(
        navigationRouter = router,
        optInExchangeRate = save,
        exchangeRateRepository = FakeExchangeRateRepository(repositoryState)
    )
}

private fun dataState(expectedCurrency: FiatCurrency) =
    ExchangeRateState.Data(
        error = ExchangeRateError.CMC_SERVER_CONNECTION_ERROR,
        expectedCurrency = expectedCurrency,
        onRefresh = {}
    )

private class FakeExchangeRateRepository(
    state: ExchangeRateState
) : ExchangeRateRepository {
    override val state: StateFlow<ExchangeRateState> = MutableStateFlow(state).asStateFlow()

    override fun refreshExchangeRateUsd() = Unit
}
