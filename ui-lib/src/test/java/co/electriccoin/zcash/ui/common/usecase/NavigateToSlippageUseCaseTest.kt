package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.screen.swap.slippage.SwapSlippageArgs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [NavigateToSlippageUseCase] returns the picked slippage to the caller (a dismissal resolves to
 * null), opens the screen seeded with the current slippage, and ignores results from a different
 * request via the requestId filter.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NavigateToSlippageUseCaseTest {
    private val navigation = PickerNavigationFixture()
    private val useCase = NavigateToSlippageUseCase(navigation.router)

    @Test
    fun selectionResolvesToPickedSlippageAndForwardsCurrentValue() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase(BigDecimal("2"), fiatAmount = null, mode = SwapMode.EXACT_INPUT) }

            val args = navigation.forwarded.single() as SwapSlippageArgs
            assertEquals("2", args.currentSlippage)
            assertEquals(SwapMode.EXACT_INPUT, args.mode)

            useCase.onSelected(BigDecimal("5"), args)

            assertEquals(BigDecimal("5"), result.await())
            assertEquals(1, navigation.backCount)
        }

    @Test
    fun cancellationResolvesToNull() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase(BigDecimal("2"), fiatAmount = null, mode = SwapMode.EXACT_OUTPUT) }

            val args = navigation.forwarded.single() as SwapSlippageArgs
            useCase.onSelectionCancelled(args)

            assertNull(result.await())
            assertEquals(1, navigation.backCount)
        }

    @Test
    fun ignoresResultFromADifferentRequest() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase(BigDecimal("2"), fiatAmount = null, mode = SwapMode.FLEX_INPUT) }
            val args = navigation.forwarded.single() as SwapSlippageArgs

            // A result tagged with a stale requestId must not resolve this call.
            useCase.onSelected(BigDecimal("9"), args.copy(requestId = "stale"))
            assertTrue(result.isActive)

            useCase.onSelected(BigDecimal("3"), args)
            assertEquals(BigDecimal("3"), result.await())
        }
}
