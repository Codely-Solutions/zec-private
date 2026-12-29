package co.electriccoin.zcash.ui.screen.swap.quote

import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class SwapFundingWindowTest {
    @Test
    fun onlyWalletSubmissionsNeedTheSdkMargin() {
        val now = Clock.System.now()
        val quote = FakeSwapQuote(SwapAssetTestFixture.zecAsset(), SwapMode.FLEX_INPUT, deadline = now + 4.minutes)
        assertTrue(SwapQuoteData.Success(quote).canFund())
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
            assertFalse(SwapQuoteData.Success(quote.copy(mode = mode)).canFund())
            assertTrue(SwapQuoteData.Success(quote.copy(mode = mode, deadline = now + 6.minutes)).canFund())
        }
    }
}
