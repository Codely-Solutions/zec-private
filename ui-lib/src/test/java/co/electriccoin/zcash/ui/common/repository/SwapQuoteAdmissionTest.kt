package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.SwapDataSource
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SwapQuoteAdmissionTest {
    private val testScope = CoroutineScope(UnconfinedTestDispatcher())
    private val btc = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc")
    private val source = mockk<SwapDataSource> {
        coEvery { getSupportedTokens() } returns listOf(SwapAssetTestFixture.zecAsset(), btc)
        coEvery { requestQuote(any(), any(), any(), any(), any(), any(), any()) } throws
            IllegalStateException("provider unavailable")
    }
    private val repository = SwapRepositoryImpl(source, mockk(relaxed = true)).apply { scope = testScope }

    @AfterTest
    fun tearDown() = testScope.cancel()

    private fun assertDenied(mode: SwapMode) {
        val error = assertIs<SwapQuoteData.Error>(repository.quote.value)
        assertEquals(mode, error.mode)
        assertFalse(repository.isReviewCurrent(error))
    }

    @Test
    fun missingPricesStopRequestsAndPendingReviewsInAllModes() = runTest {
        val amount = BigDecimal.ONE
        val unpriced = listOf(
            SwapAssetTestFixture.assetsData(zecAsset = SwapAssetTestFixture.asset("zec", "zec", usdPrice = null)),
            SwapAssetTestFixture.assetsData(data = listOf(SwapAssetTestFixture.asset(usdPrice = BigDecimal.ZERO)))
        )
        for (catalog in unpriced) {
            repository.assets.value = catalog
            repository.requestExactInputQuote(amount, "destination", "refund", btc, amount) { true }
            assertUnavailable(SwapMode.EXACT_INPUT)
            repository.requestExactOutputQuote(amount, "destination", "refund", btc, amount) { true }
            assertUnavailable(SwapMode.EXACT_OUTPUT)
            repository.requestFlexInputIntoZec(amount, "refund", "destination", btc, amount, null)
            assertUnavailable(SwapMode.FLEX_INPUT)
            for (direction in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT, SwapMode.FLEX_INPUT)) {
                repository.assets.value = SwapAssetTestFixture.assetsData()
                val zec = SwapAssetTestFixture.zecAsset()
                val incoming = direction == SwapMode.FLEX_INPUT
                val result = SwapQuoteData.Success(mockk {
                    every { mode } returns direction
                    every { originAsset } returns (if (incoming) btc else zec)
                    every { destinationAsset } returns (if (incoming) zec else btc)
                })
                repository.quote.value = result
                assertTrue(repository.markReviewReady(result))
                repository.assets.value = catalog
                assertNull(repository.consumeReview(result))
                assertFalse(repository.markReviewReady(result))
            }
        }
        coVerify(exactly = 0) { source.requestQuote(any(), any(), any(), any(), any(), any(), any()) }
    }

    private fun assertUnavailable(mode: SwapMode) {
        val error = assertIs<SwapQuoteData.Error>(repository.quote.value)
        assertEquals(mode, error.mode)
        assertIs<SwapAssetsUnavailableException>(error.exception)
    }

    @Test
    fun revokedWalletStopsAllQuoteModesAndDoesNotLeaveLoading() = runTest {
        repository.requestRefreshAssetsOnce()
        val amount = BigDecimal.ONE
        repository.requestExactInputQuote(amount, "destination", "refund", btc, amount) { false }
        assertDenied(SwapMode.EXACT_INPUT)
        repository.requestExactOutputQuote(amount, "destination", "refund", btc, amount) { false }
        assertDenied(SwapMode.EXACT_OUTPUT)
        val revoked = IncomingOwner(mockk()) { false }
        repository.requestFlexInputIntoZec(amount, "refund", "destination", btc, amount, revoked)
        assertDenied(SwapMode.FLEX_INPUT)
        coVerify(exactly = 0) { source.requestQuote(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun reviewPermissionExpiresAfterTheResponse() = runTest {
        repository.requestRefreshAssetsOnce()
        var current = true
        repository.requestExactInputQuote(BigDecimal.ONE, "destination", "refund", btc, BigDecimal.ONE) { current }
        val result = assertNotNull(repository.quote.value)
        assertTrue(repository.markReviewReady(result))
        current = false
        assertNull(repository.consumeReview(result))
        assertFalse(repository.isReviewCurrent(result))
    }
}
