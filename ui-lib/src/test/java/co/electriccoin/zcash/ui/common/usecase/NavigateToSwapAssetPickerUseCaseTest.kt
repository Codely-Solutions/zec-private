package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerArgs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [NavigateToSwapAssetPickerUseCase] returns the picked asset to the caller (dismissal resolves to
 * null), forwards the chain-ticker filter, and ignores results from a different request.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NavigateToSwapAssetPickerUseCaseTest {
    private val navigation = PickerNavigationFixture()
    private val useCase = NavigateToSwapAssetPickerUseCase(navigation.router)

    @Test
    fun selectionResolvesToPickedAssetAndForwardsFilter() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase(onlyChainTicker = "eth") }

            val args = navigation.forwarded.single() as SwapAssetPickerArgs
            assertEquals("eth", args.onlyChainTicker)

            val asset = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth")
            useCase.onSelected(asset, args)

            assertEquals(asset, result.await())
            assertEquals(1, navigation.backCount)
        }

    @Test
    fun cancellationResolvesToNull() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase(onlyChainTicker = null) }

            val args = navigation.forwarded.single() as SwapAssetPickerArgs
            useCase.onSelectionCancelled(args)

            assertNull(result.await())
            assertEquals(1, navigation.backCount)
        }

    @Test
    fun ignoresResultFromADifferentRequest() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase(onlyChainTicker = null) }
            val args = navigation.forwarded.single() as SwapAssetPickerArgs

            useCase.onSelected(SwapAssetTestFixture.asset(tokenTicker = "sol"), args.copy(requestId = "stale"))
            assertTrue(result.isActive)
            assertEquals(0, navigation.backCount)

            val asset = SwapAssetTestFixture.asset(tokenTicker = "btc")
            useCase.onSelected(asset, args)
            assertEquals(asset, result.await())
        }

    @Test
    fun aRefusedBackLeavesTheSelectionPendingUntilRetry() = runTest(UnconfinedTestDispatcher()) {
        val result = async { useCase() }
        val args = navigation.forwarded.single() as SwapAssetPickerArgs
        val asset = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth")

        navigation.permitBack = false
        useCase.onSelected(asset, args)
        assertTrue(result.isActive)
        assertEquals(0, navigation.backCount)

        navigation.permitBack = true
        useCase.onSelected(asset, args)
        assertEquals(asset, result.await())
        useCase.onSelectionCancelled(args)
        assertEquals(1, navigation.backCount)
    }
}
