package co.electriccoin.zcash.ui.common.datasource

import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.near.QuoteRequest
import co.electriccoin.zcash.ui.common.provider.NearApiProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class NearSwapSlippageTest {
    private val provider = mockk<NearApiProvider>()
    private val dataSource = NearSwapDataSource(provider, mockk(), mockk(), mockk(), mockk())

    @Test
    fun rejectsOutOfRangeSlippageBeforeRequestingAQuote() = runBlocking {
        for (percent in listOf(BigDecimal("-0.01"), BigDecimal("30.01"), BigDecimal("0.009"))) {
            assertFailsWith<IllegalArgumentException> { request(percent) }
        }
        coVerify(exactly = 0) { provider.requestQuote(any()) }

        val captured = slot<QuoteRequest>()
        val accepted = IllegalStateException("Synthetic provider stop")
        coEvery { provider.requestQuote(capture(captured)) } throws accepted
        assertSame(accepted, assertFailsWith<IllegalStateException> { request(BigDecimal("30")) })
        assertEquals(3_000, captured.captured.slippageTolerance)

        assertSame(accepted, assertFailsWith<IllegalStateException> { request(BigDecimal("0.010")) })
        assertEquals(1, captured.captured.slippageTolerance)
    }

    private suspend fun request(slippage: BigDecimal) = dataSource.requestQuote(
        swapMode = SwapMode.EXACT_INPUT,
        amount = BigDecimal.ONE,
        refundAddress = "refund",
        originAsset = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc"),
        destinationAddress = "recipient",
        destinationAsset = SwapAssetTestFixture.zecAsset(),
        slippage = slippage,
    )
}
