package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.SwapDataSource
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.near.NearSwapAsset
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SwapCatalogRefreshTest {
    private val zec = SwapAssetTestFixture.zecAsset() as NearSwapAsset
    private val btc = SwapAssetTestFixture.asset() as NearSwapAsset
    private val source = mockk<SwapDataSource> {
        coEvery { requestQuote(any(), any(), any(), any(), any(), any(), any()) } returns FakeSwapQuote(
            zec, btc, SwapMode.EXACT_INPUT, BigDecimal("100"), BigDecimal.ONE, BigDecimal.ONE,
            "deposit", "destination", "refund"
        )
    }
    private val repository = SwapRepositoryImpl(source, mockk(relaxed = true)).apply {
        assets.value = SwapAssetsData(data = listOf(btc), zecAsset = zec)
    }

    @Test
    fun providerCannotRedefineZcashUnitsInAnyQuoteDirection() = runTest {
        repository.scope = backgroundScope
        val malformed = zec.copy(decimals = 9)
        val amount = BigDecimal("0.1")
        val slippage = BigDecimal("2")
        repository.assets.value = SwapAssetsData(data = listOf(btc), zecAsset = malformed)
        repository.requestExactInputQuote(amount, "destination", "refund", btc, slippage)
        runCurrent()
        assertIs<SwapQuoteData.Error>(repository.quote.value)
        repository.requestExactOutputQuote(amount, "destination", "refund", btc, slippage)
        runCurrent()
        assertIs<SwapQuoteData.Error>(repository.quote.value)
        repository.requestFlexInputIntoZec(amount, "refund", "destination", btc, slippage)
        runCurrent()
        assertIs<SwapQuoteData.Error>(repository.quote.value)
        coVerify(exactly = 0) { source.requestQuote(any(), any(), any(), any(), any(), any(), any()) }

        coEvery { source.getSupportedTokens() } returns listOf(btc, malformed)
        repository.requestRefreshAssetsOnce()
        assertFalse(repository.assets.value.hasUsableLivePrices)
        assertIs<SwapAssetsUnavailableException>(repository.assets.value.error)
    }

    @Test
    fun changedUnitsOrAmbiguousCatalogStopTheRequestBeforeContactingTheProvider() = runTest {
        repository.scope = backgroundScope
        val selected = btc
        listOf(
            listOf(selected.copy(decimals = 6)),
            listOf(selected.copy(contractAddress = "different")),
            listOf(selected.copy(blockchain = SwapAssetTestFixture.blockchain("sol"))),
            listOf(selected.copy(tokenTicker = "other")),
            listOf(selected, selected.copy(decimals = 6))
        ).forEach { changed ->
            repository.assets.value = repository.assets.value.copy(data = changed)
            repository.requestExactInputQuote(BigDecimal.ONE, "destination", "refund", btc, BigDecimal("2"))
            runCurrent()
            assertIs<SwapQuoteData.Error>(repository.quote.value)
        }
        coVerify(exactly = 0) { source.requestQuote(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun pendingReviewAcceptsNewPricesButRejectsChangedUnitsOnEitherSide() = runTest {
        repository.scope = backgroundScope
        repository.requestExactInputQuote(BigDecimal.ONE, "destination", "refund", btc, BigDecimal("2"))
        runCurrent()
        val result = assertIs<SwapQuoteData.Success>(repository.quote.value)
        val catalog = repository.assets.value
        val repriced = btc.copy(usdPrice = BigDecimal("90000"))
        repository.assets.value = catalog.copy(data = listOf(repriced))
        assertTrue(repository.isReviewCurrent(result))
        repository.assets.value = catalog.copy(data = listOf(repriced.copy(decimals = 6)))
        assertFalse(repository.isReviewCurrent(result))
        repository.assets.value = catalog.copy(zecAsset = zec.copy(decimals = 6))
        assertFalse(repository.isReviewCurrent(result))
    }
}
