package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.SwapDataSource
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import io.mockk.coEvery
import io.mockk.coVerify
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
