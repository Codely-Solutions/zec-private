package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.screen.exchangerate.picker.CurrencyConversionPickerArgs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The picker opens with the caller's current currency and returns the next choice after Back commits.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NavigateToSelectFiatCurrencyUseCaseTest {
    @Test
    fun selectionResolvesToPickedCurrencyAndForwardsCurrentSelection() =
        runTest(UnconfinedTestDispatcher()) {
            val router = PickerNavigationFixture()
            val useCase = NavigateToSelectFiatCurrencyUseCase(router.router)

            val result = async { useCase(FiatCurrency.USD) }

            val args = router.forwarded.single() as CurrencyConversionPickerArgs
            assertEquals("USD", args.selectedCode)

            useCase.onSelected(FiatCurrency("EUR"), args)

            assertEquals(FiatCurrency("EUR"), result.await())
            assertEquals(1, router.backCount)
        }

    @Test
    fun cancellationResolvesToNull() =
        runTest(UnconfinedTestDispatcher()) {
            val router = PickerNavigationFixture()
            val useCase = NavigateToSelectFiatCurrencyUseCase(router.router)

            val result = async { useCase(FiatCurrency("EUR")) }

            val args = router.forwarded.single() as CurrencyConversionPickerArgs
            assertEquals("EUR", args.selectedCode)

            useCase.onSelectionCancelled(args)

            assertNull(result.await())
            assertEquals(1, router.backCount)
        }

    @Test
    fun defaultsToUsdWhenThereIsNoCurrentSelection() =
        runTest(UnconfinedTestDispatcher()) {
            val router = PickerNavigationFixture()
            val useCase = NavigateToSelectFiatCurrencyUseCase(router.router)

            // A missing preference must still open the picker with USD highlighted, not nothing.
            val result = async { useCase(null) }

            val args = router.forwarded.single() as CurrencyConversionPickerArgs
            assertEquals("USD", args.selectedCode)

            // invoke() stays suspended waiting for a pick; cancel it so the test body can finish.
            result.cancel()
        }
}
