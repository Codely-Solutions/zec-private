package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.DynamicSwapAddress
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.usecase.SwapQuoteStatusData
import io.mockk.every
import io.mockk.mockk
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ExactPaymentSettlementTest {
    @Test
    fun swapsRequireTheExecutedMinimumForTheOriginalRecipient() {
        for (direction in listOf(SwapMode.FLEX_INPUT, SwapMode.EXACT_INPUT)) {
            val saved = mockk<TransactionSwapMetadata> {
                every { mode } returns direction
                every { approvedRecipientHash } returns paymentRecipientHash("receiver")
                every { approvedOutput } returns BigDecimal("0.97")
            }
            val report = mockk<SwapQuoteStatus> {
                every { mode } returns direction
                every { destinationAsset } returns SwapAssetTestFixture.zecAsset()
                every { destinationAddress } returns DynamicSwapAddress("receiver")
                every { status } returns SwapStatus.SUCCESS
                every { executedAmountOut } returns null
                every { refundedFormatted } returns null
            }
            assertEquals(SwapStatus.PROCESSING, saved.verifySettlement(report).status)
            every { report.refundedFormatted } returns BigDecimal.ZERO
            assertEquals(SwapStatus.PROCESSING, saved.verifySettlement(report).status)
            every { report.executedAmountOut } returns BigDecimal("0.96999999")
            val short = saved.verifySettlement(report)
            assertEquals(SwapStatus.PROCESSING, short.status)
            val mapper = co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper()
            assertTrue(mapper.canRefreshReport(short))
            assertNotNull(mapper.getMessage(short))
            assertNotNull(mapper.getButton(short) {})
            assertNotNull(mapper.savedButton(SwapStatus.PENDING, short, false) {})
            every { report.executedAmountOut } returns BigDecimal("0.9700")
            assertEquals(SwapStatus.SUCCESS, saved.verifySettlement(report).status)
            every { report.mode } returns SwapMode.EXACT_OUTPUT
            assertFailsWith<IllegalArgumentException> { saved.verifySettlement(report) }
            every { report.mode } returns direction
            every { report.destinationAddress } returns DynamicSwapAddress("other")
            assertFailsWith<IllegalArgumentException> { saved.verifySettlement(report) }
            every { report.status } returns SwapStatus.REFUNDED
            assertEquals(SwapStatus.REFUNDED, saved.verifySettlement(report).status)
        }
    }

    @Test
    fun exactPaymentRequiresExecutionAtTheOriginalTarget() {
        val saved = mockk<TransactionSwapMetadata>()
        every { saved.mode } returns SwapMode.EXACT_OUTPUT
        every { saved.approvedRecipientHash } returns paymentRecipientHash("destination")
        every { saved.approvedOutput } returns BigDecimal("2")
        val report = mockk<SwapQuoteStatus> {
            every { destinationAddress } returns DynamicSwapAddress("destination")
            every { mode } returns SwapMode.EXACT_OUTPUT
            every { status } returns SwapStatus.SUCCESS
            every { destinationAsset } returns SwapAssetTestFixture.zecAsset()
            every { quotedAmountOut } returns BigDecimal("2.00")
            every { refundedFormatted } returns null
            every { executedAmountOut } returns BigDecimal("1.5")
        }
        assertEquals(SwapStatus.PROCESSING, saved.verifySettlement(report).status)
        every { report.refundedFormatted } returns BigDecimal("0.1")
        val recent = java.time.Instant.now()
        every { report.statusUpdatedAt } returns recent
        val partial = saved.verifySettlement(report)
        assertEquals(recent, partial.statusUpdatedAt)
        assertNotNull(co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper().getMessage(partial))
        assertEquals(SwapStatus.PROCESSING, partial.status)
        assertEquals(BigDecimal("0.1"), partial.refundedFormatted)
        every { report.quotedAmountOut } returns BigDecimal("1.5")
        assertFailsWith<IllegalArgumentException> { saved.verifySettlement(report) }
        every { report.quotedAmountOut } returns BigDecimal("2")
        every { report.executedAmountOut } returns null
        assertEquals(SwapStatus.PROCESSING, saved.verifySettlement(report).status)
        every { report.refundedFormatted } returns null
        assertEquals(SwapStatus.PROCESSING, saved.verifySettlement(report).status)
        every { report.executedAmountOut } returns BigDecimal("2.00")
        assertEquals(SwapStatus.SUCCESS, saved.verifySettlement(report).status)
        every { report.destinationAddress } returns DynamicSwapAddress("elsewhere")
        assertFailsWith<IllegalArgumentException> { saved.verifySettlement(report) }
        every { report.status } returns SwapStatus.PROCESSING
        assertFailsWith<IllegalArgumentException> { saved.verifySettlement(report) }
        every { report.destinationAddress } returns DynamicSwapAddress("destination")
        saved.verifySettlement(report)
        every { report.mode } returns SwapMode.EXACT_INPUT
        assertFailsWith<IllegalArgumentException> { saved.verifySettlement(report) }
        every { report.status } returns SwapStatus.SUCCESS
        assertFailsWith<IllegalArgumentException> { saved.verifySettlement(report) }
        every { report.destinationAddress } returns DynamicSwapAddress("elsewhere")
        every { report.status } returns SwapStatus.REFUNDED
        every { report.refundedFormatted } returns BigDecimal.ONE
        every { report.originAsset } returns mockk()
        every { report.destinationAsset } returns mockk()
        val refund = SwapQuoteStatusData(status = saved.verifySettlement(report), savedMetadata = saved)
        assertEquals(BigDecimal.ONE, refund.refund)
        assertEquals(null, refund.recipientAddress)
        every { report.destinationAddress } returns DynamicSwapAddress("destination")
        assertEquals("destination", refund.recipientAddress)
    }

    @Test
    fun legacyPaymentMustMeetTheReportedTargetEvenWithoutSavedMode() {
        val saved = mockk<TransactionSwapMetadata> {
            every { mode } returns SwapMode.EXACT_INPUT
            every { approvedRecipientHash } returns null
            every { approvedOutput } returns null
        }
        val report = mockk<SwapQuoteStatus> {
            every { mode } returns SwapMode.EXACT_OUTPUT
            every { status } returns SwapStatus.SUCCESS
            every { quotedAmountOut } returns BigDecimal("2")
            every { executedAmountOut } returns BigDecimal("1.5")
            every { refundedFormatted } returns null
        }
        assertEquals(SwapStatus.PROCESSING, saved.verifySettlement(report).status)
        every { report.executedAmountOut } returns BigDecimal("2")
        saved.verifySettlement(report)
        every { report.mode } returns SwapMode.FLEX_INPUT
        assertFailsWith<IllegalArgumentException> { saved.verifySettlement(report) }
    }
}
