package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.SwapDataSource
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.provider.SwapAssetCacheProvider
import co.electriccoin.zcash.ui.common.provider.SwapRequestAdmission
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class SwapReviewReadinessTest {
    private val zec = SwapAssetTestFixture.zecAsset()
    private val btc = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc")

    private fun quote() = FakeSwapQuote(
        originAsset = zec, destinationAsset = btc, mode = SwapMode.EXACT_INPUT,
        amountIn = BigDecimal("100"), amountInFormatted = BigDecimal.ONE, amountOutFormatted = BigDecimal.ONE,
        depositAddress = "deposit", destinationAddress = "destination", refundAddress = "refund",
    )

    private suspend fun preparedRepository(scope: TestScope): SwapRepositoryImpl {
        val source = mockk<SwapDataSource> {
            coEvery { getSupportedTokens() } returns listOf(zec, btc)
            coEvery { requestQuote(any(), any(), any(), any(), any(), any(), any()) } returns quote()
        }
        val cache = mockk<SwapAssetCacheProvider>(relaxed = true) { coEvery { get() } returns emptyList() }
        return SwapRepositoryImpl(source, cache).also {
            it.scope = scope.backgroundScope
            it.requestRefreshAssetsOnce()
        }
    }

    @Test
    fun providerSuccessNeedsPreparationAndItsNavigationCanOnlyBeConsumedOnce() = runTest {
        val repository = preparedRepository(this)
        repository.requestExactInputQuote(BigDecimal.ONE, "destination", "refund", btc, BigDecimal("2"))
        runCurrent()
        val current = assertIs<SwapQuoteData.Success>(repository.quote.value)
        assertNull(repository.consumeReview())
        kotlin.test.assertTrue(repository.markReviewReady(current))
        assertEquals(current, repository.consumeReview(current))
        assertFalse(repository.markReviewReady(current))
        assertNull(repository.consumeReview())
    }

    @Test
    fun clearedOrSupersededRequestsCannotPublishOrConsumeOldReviewReadiness() = runTest {
        val repository = SwapRepositoryImpl(mockk(), mockk())
        repository.assets.value = SwapAssetsData(data = listOf(btc), zecAsset = zec)
        val old = SwapQuoteData.Success(quote())
        val replacement = SwapQuoteData.Success(quote())
        repository.quote.value = old
        kotlin.test.assertTrue(repository.markReviewReady(old))
        repository.quote.value = replacement
        assertNull(repository.consumeReview(old))
        assertFalse(repository.markReviewReady(old))
        kotlin.test.assertTrue(repository.markReviewReady(replacement))
        assertNull(repository.consumeReview(old))
        assertEquals(replacement, repository.consumeReview(replacement))
        repository.clearQuote()
        assertFalse(repository.markReviewReady(replacement))
        assertNull(repository.consumeReview())
    }

    @Test
    fun readyQuoteIsRecheckedWhenConsumed() = runTest {
        val repository = preparedRepository(this)
        repository.requestExactInputQuote(BigDecimal.ONE, "destination", "refund", btc, BigDecimal("2"))
        runCurrent()
        val current = assertIs<SwapQuoteData.Success>(repository.quote.value)
        kotlin.test.assertTrue(repository.markReviewReady(current))
        repository.assets.value = SwapAssetsData(data = emptyList(), zecAsset = zec)

        assertNull(repository.consumeReview(current))
        assertNull(repository.quote.value)
    }

    @Test
    fun canceledOwnersRetireOnlyTheirUnconsumedPublications() = runTest {
        val repository = preparedRepository(this)
        suspend fun publish(owner: Job): SwapQuoteData.Success {
            withContext(SwapRequestAdmission(quoteParent = owner)) {
                repository.requestExactInputQuote(BigDecimal.ONE, "destination", "refund", btc, BigDecimal("2"))
            }
            runCurrent()
            return assertIs<SwapQuoteData.Success>(repository.quote.value)
        }

        val abandoned = Job()
        publish(abandoned)
        assertNull(repository.consumeReview())
        abandoned.cancel()
        assertNull(repository.quote.value)

        val displaced = Job()
        publish(displaced)
        val current = Job()
        val replacement = publish(current)
        displaced.cancel()
        assertEquals(replacement, repository.quote.value)
        kotlin.test.assertTrue(repository.markReviewReady(replacement))
        assertEquals(replacement, repository.consumeReview(replacement))
        current.cancel()
        assertEquals(replacement, repository.quote.value)
    }

}
