package co.electriccoin.zcash.ui.common.mapper

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.UnconfirmedPayout
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.stringResByCurrencyNumber
import io.mockk.every
import io.mockk.mockk
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SwapSupportMapperTest {
    @Test
    fun onlyFreshVisibleShortPaymentsShowTheExactComparison() {
        val paid = BigDecimal("0.07799797")
        val required = BigDecimal("0.07799798")
        val report = mockk<SwapQuoteStatus> {
            every { destinationAsset } returns SwapAssetTestFixture.zecAsset()
            every { executedAmountOut } returns paid
        }
        val short = UnconfirmedPayout(report, required)
        val mapper = SwapSupportMapper()
        val message = assertNotNull(mapper.getMessage(short))
        val visible = message.visibleText(balancesAvailable = true) as StyledStringResource.ByResource
        assertEquals(R.string.private_payout_short, visible.resource)
        assertEquals(
            listOf(paid, required).map { stringResByCurrencyNumber(it, "zec", minDecimals = 0) },
            visible.args.map { (it as StyledStringResource.ByStringResource).resource }
        )
        val hidden = message.visibleText(balancesAvailable = false) as StyledStringResource.ByResource
        assertEquals(R.string.private_payout_unconfirmed_detail, hidden.resource)
        assertEquals(0, hidden.args.size)
        assertEquals(hidden, mapper.getMessage(short, refreshFailed = true)?.text)
        assertEquals(hidden, mapper.getMessage(null, savedWarning = true)?.text)
        every { report.executedAmountOut } returns null
        assertEquals(hidden, mapper.getMessage(short)?.text)
    }

    @Test
    fun incompleteStatusDoesNotInventATopUpWhenDepositIsUnknownOrContradictory() {
        for (amount in listOf(null, BigDecimal.ZERO, BigDecimal("0.999999999"), BigDecimal.ONE, BigDecimal.TEN)) {
            val quote = mockk<SwapQuoteStatus> {
                every { status } returns SwapStatus.INCOMPLETE_DEPOSIT
                every { quotedAmountIn } returns BigDecimal.ONE
                every { originAsset } returns SwapAssetTestFixture.zecAsset()
                every { minimumAmountIn } returns BigDecimal.ONE
                every { depositedAmountFormatted } returns amount
            }
            val message = assertNotNull(SwapSupportMapper().getMessage(quote))
            val text = message.text as StyledStringResource.ByResource
            assertEquals(R.string.incomplete_deposit_check_status, text.resource)
            assertEquals(0, text.args.size)
        }
    }

    @Test
    fun incompleteDepositKeepsExactRequiredTokenAmount() {
        val quoteStatus = mockk<SwapQuoteStatus> {
            every { status } returns SwapStatus.INCOMPLETE_DEPOSIT
            every { amountInFormatted } returns BigDecimal.ZERO
            every { quotedAmountIn } returns BigDecimal("0.223")
            every { minimumAmountIn } returns BigDecimal("0.22283949")
            every { depositedAmountFormatted } returns BigDecimal("0.1")
            every { originAsset } returns SwapAssetTestFixture.zecAsset()
        }
        val message = assertNotNull(SwapSupportMapper().getMessage(quoteStatus))
        val text = message.text as StyledStringResource.ByResource
        val hidden = message.visibleText(balancesAvailable = false) as StyledStringResource.ByResource
        assertEquals(R.string.incomplete_deposit_check_status, hidden.resource)
        assertEquals(0, hidden.args.size)
        assertEquals(text, message.visibleText(balancesAvailable = true))
        val stale = assertNotNull(SwapSupportMapper().getMessage(quoteStatus, refreshFailed = true))
        val warning = stale.text as StyledStringResource.ByResource
        assertEquals(R.string.private_deposit_unverified, warning.resource)
        assertEquals(0, warning.args.size)
        assertEquals(2, text.args.size)
        val received = text.args.first() as StyledStringResource.ByStringResource
        assertEquals(
            stringResByCurrencyNumber(BigDecimal("0.1"), "zec", minDecimals = 0, maxDecimals = 8),
            received.resource
        )
        val required = text.args.last() as StyledStringResource.ByStringResource
        assertEquals(
            stringResByCurrencyNumber(BigDecimal("0.12283949"), "zec", minDecimals = 0, maxDecimals = 8),
            required.resource
        )
    }
}
