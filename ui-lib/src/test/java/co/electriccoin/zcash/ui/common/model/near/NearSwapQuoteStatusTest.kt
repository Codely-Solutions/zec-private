package co.electriccoin.zcash.ui.common.model.near

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.common.model.positiveRefund
import co.electriccoin.zcash.ui.common.model.DynamicSwapAddress
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringResByDynamicCurrencyNumber
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.screen.transactiondetail.CommonTransactionDetailMapper
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import co.electriccoin.zcash.ui.common.model.SwapStatus as ModelSwapStatus

/** Provider settlement state remains authoritative after the funding cutoff. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NearSwapQuoteStatusTest {
    @Test
    fun providerExpiryRemainsTerminal() {
        val swap = nearSwapQuoteStatus(SwapStatus.EXPIRED, Clock.System.now() - 1.hours)
        assertEquals(ModelSwapStatus.EXPIRED, swap.status)
    }
    @Test
    fun statusStaysPendingAfterDepositDeadline() {
        val swap =
            nearSwapQuoteStatus(
                serverStatus = SwapStatus.PENDING_DEPOSIT,
                deadline = Clock.System.now() - 1.hours
            )
        assertEquals(ModelSwapStatus.PENDING, swap.status)
    }

    @Test
    fun statusStaysPendingNearDepositDeadline() {
        val swap =
            nearSwapQuoteStatus(
                serverStatus = SwapStatus.PENDING_DEPOSIT,
                deadline = Clock.System.now() + 3.minutes
            )
        assertEquals(ModelSwapStatus.PENDING, swap.status)
    }

    @Test
    fun statusIsPendingWhenPendingDepositAndDeadlineFarInFuture() {
        val swap =
            nearSwapQuoteStatus(
                serverStatus = SwapStatus.PENDING_DEPOSIT,
                deadline = Clock.System.now() + 1.hours
            )
        assertEquals(ModelSwapStatus.PENDING, swap.status)
    }

    @Test
    fun statusPreservedWhenSuccessEvenIfDeadlinePassed() {
        val swap =
            nearSwapQuoteStatus(
                serverStatus = SwapStatus.SUCCESS,
                deadline = Clock.System.now() - 1.hours
            )
        assertEquals(ModelSwapStatus.SUCCESS, swap.status)
    }

    @Test
    fun statusPreservedWhenFailedEvenIfDeadlinePassed() {
        val swap =
            nearSwapQuoteStatus(
                serverStatus = SwapStatus.FAILED,
                deadline = Clock.System.now() - 1.hours
            )
        assertEquals(ModelSwapStatus.FAILED, swap.status)
    }

    @Test
    fun statusPreservedWhenRefundedEvenIfDeadlinePassed() {
        val swap =
            nearSwapQuoteStatus(
                serverStatus = SwapStatus.REFUNDED,
                deadline = Clock.System.now() - 1.hours
            )
        assertEquals(ModelSwapStatus.REFUNDED, swap.status)
    }

    @Test
    fun executedOutputUsesRawBaseUnitsWhenFormattedFieldIsMissing() {
        val original = nearSwapQuoteStatus(SwapStatus.SUCCESS, Clock.System.now() + 1.hours)
        val swap = original.copy(
            response = original.response.copy(swapDetails = SwapDetails(amountOut = BigDecimal("2300001")))
        )
        assertEquals(BigDecimal("2.300001"), swap.executedAmountOut)
        assertEquals(BigDecimal("2.300001"), swap.amountOutFormatted)
        assertEquals(BigDecimal("2"), swap.quotedAmountOut)
    }

    @Test
    fun missingExecutionRemainsExplicitEvenWhenStatusIsSuccessful() {
        val swap = nearSwapQuoteStatus(SwapStatus.SUCCESS, Clock.System.now() + 1.hours)
        assertEquals(null, swap.executedAmountOut)
        assertEquals(BigDecimal("2"), swap.amountOutFormatted)
        assertEquals(BigDecimal("2.000000"), swap.quote.minimumAmountOut)
    }

    @Test
    fun actualPositiveRefundIsVisibleForSuccessAndFullyRefundedStatus() {
        listOf(SwapStatus.SUCCESS, SwapStatus.REFUNDED).forEach { status ->
            val original = nearSwapQuoteStatus(status, Clock.System.now() + 1.hours)
            val swap = original.copy(response = original.response.copy(
                swapDetails = SwapDetails(refundedAmount = BigDecimal("123456"))
            ))
            assertEquals(BigDecimal("0.00123456"), swap.positiveRefund)
        }
    }

    @Test
    fun missingOrZeroRefundDoesNotInferOneFromDeposit() {
        val original = nearSwapQuoteStatus(SwapStatus.SUCCESS, Clock.System.now() + 1.hours)
        assertEquals(null, original.positiveRefund)
        listOf(null, BigDecimal.ZERO).forEach { refund ->
            val swap = original.copy(response = original.response.copy(
                swapDetails = SwapDetails(
                    refundedAmountFormatted = refund,
                    depositedAmountFormatted = BigDecimal("2"),
                    amountInFormatted = BigDecimal("1")
                )
            ))
            assertEquals(null, swap.positiveRefund)
        }
    }

    @Test
    fun keepsEachReportedTransactionInItsOwnLeg() {
        val original = nearSwapQuoteStatus(SwapStatus.SUCCESS, Clock.System.now() + 1.hours)
        val swap = original.copy(response = original.response.copy(swapDetails = SwapDetails(
            originChainTxHashes = listOf(TransactionChainHash("deposit-a"), TransactionChainHash("deposit-b")),
            destinationChainTxHashes = listOf(TransactionChainHash("payment-a"))
        )))
        assertEquals(listOf("deposit-a", "deposit-b"), swap.originTransactionIds)
        assertEquals(listOf("payment-a"), swap.destinationTransactionIds)
    }

    @Test
    fun zeroSettlementKeptSeparateFromTheQuoteAndPositiveRefund() {
        val zero = BigDecimal.ZERO
        val reportedZeros = listOf(
            SwapDetails(amountIn = zero, amountOut = zero),
            SwapDetails(amountInFormatted = zero, amountOutFormatted = zero),
            SwapDetails(amountIn = zero, amountInFormatted = zero, amountOut = zero, amountOutFormatted = zero),
        )
        for (details in reportedZeros) {
            val original = nearSwapQuoteStatus(SwapStatus.REFUNDED, EPOCH + 1.hours)
            val swap = original.copy(response = original.response.copy(
                swapDetails = details.copy(
                    depositedAmount = BigDecimal("100000000"),
                    refundedAmount = BigDecimal("123456"),
                )
            ))
            assertEquals(ModelSwapStatus.REFUNDED, swap.status)
            assertEquals(0, swap.executedAmountIn?.signum())
            assertEquals(0, swap.executedAmountOut?.signum())
            assertEquals(BigDecimal("1"), swap.quotedAmountIn)
            assertEquals(BigDecimal("0.00123456"), swap.positiveRefund)
            val header = CommonTransactionDetailMapper().createTransactionDetailQuoteHeaderState(
                swap, swap.originAsset, swap.destinationAsset,
            )
            val from = assertNotNull(header.from)
            val to = assertNotNull(header.to)
            assertEquals(stringResByNumber(assertNotNull(swap.executedAmountIn)), from.amount)
            assertEquals(stringResByNumber(assertNotNull(swap.executedAmountOut)), to.amount)
            val zeroUsd = stringResByDynamicCurrencyNumber(zero, FiatCurrency.USD.symbol)
            assertEquals(zeroUsd, from.fiatAmount)
            assertEquals(zeroUsd, to.fiatAmount)
        }
    }

    @Test
    fun observedInputAndOutputRequireTheirOwnFiatValues() {
        val original = nearSwapQuoteStatus(SwapStatus.SUCCESS, EPOCH + 1.hours)
        val observed = original.copy(response = original.response.copy(
            swapDetails = SwapDetails(amountIn = BigDecimal("50000000"), amountOut = BigDecimal("1500000"))
        ))
        val mapper = CommonTransactionDetailMapper()
        val header = mapper.createTransactionDetailQuoteHeaderState(
            observed, observed.originAsset, observed.destinationAsset,
        )
        assertEquals(BigDecimal("0.50000000"), observed.amountInFormatted)
        assertEquals(BigDecimal("1.500000"), observed.amountOutFormatted)
        assertNull(assertNotNull(header.from).fiatAmount)
        assertNull(assertNotNull(header.to).fiatAmount)
        assertEquals(BigDecimal("10"), original.amountInUsd)
        assertEquals(BigDecimal("10"), original.amountOutUsd)
    }

    @Test
    fun negativeReportedFiatIsHiddenIndependentlyOfTokenAmountsAndTheOtherLeg() {
        val original = nearSwapQuoteStatus(SwapStatus.SUCCESS, EPOCH + 1.hours)
        val negative = BigDecimal("-1")
        val positive = BigDecimal("12.34")
        val mapper = CommonTransactionDetailMapper()
        for ((inputUsd, outputUsd) in listOf(negative to positive, positive to negative)) {
            val details = SwapDetails(
                amountIn = BigDecimal("50000000"),
                amountOut = BigDecimal("1500000"),
                amountInUsd = inputUsd,
                amountOutUsd = outputUsd,
            )
            val swap = original.copy(response = original.response.copy(swapDetails = details))
            val header = mapper.createTransactionDetailQuoteHeaderState(swap, swap.originAsset, swap.destinationAsset)
            val from = assertNotNull(header.from)
            val to = assertNotNull(header.to)
            val visibleFiat = stringResByDynamicCurrencyNumber(positive, FiatCurrency.USD.symbol)
            assertEquals(stringResByNumber(BigDecimal("0.50000000")), from.amount)
            assertEquals(stringResByNumber(BigDecimal("1.500000")), to.amount)
            assertEquals(visibleFiat.takeIf { inputUsd == positive }, from.fiatAmount)
            assertEquals(visibleFiat.takeIf { outputUsd == positive }, to.fiatAmount)
        }
    }

    @Test
    fun negativeObservedInputStillFailsValidation() {
        val original = nearSwapQuoteStatus(SwapStatus.PROCESSING, EPOCH + 1.hours)
        val negative = BigDecimal("-1")
        listOf(SwapDetails(amountIn = negative), SwapDetails(amountInFormatted = negative)).forEach { details ->
            assertFailsWith<IllegalArgumentException> {
                original.copy(response = original.response.copy(swapDetails = details))
            }
        }
    }

    @Test
    fun anOldQuoteCanHaveARecentProcessingUpdate() {
        val quote = nearSwapQuoteStatus(SwapStatus.PROCESSING, EPOCH + 1.hours)
        val mapper = co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper()
        fun report(value: String) = quote.copy(response = quote.response.copy(updatedAt = value))
        val recent = report(java.time.Instant.now().minusSeconds(30).toString())
        assertNotNull(recent.statusUpdatedAt)
        assertNull(mapper.getMessage(recent))
        val old = report("1970-01-01T02:00:00+01:00")
        assertEquals(java.time.Instant.ofEpochSecond(3600), old.statusUpdatedAt)
        assertNotNull(mapper.getMessage(old))
        assertNull(mapper.getMessage(old, refreshFailed = true))
        for (invalid in listOf("", "invalid", "1969-12-31T23:59:00Z", "2999-01-01T00:00:00Z")) {
            val swap = report(invalid)
            assertNull(swap.statusUpdatedAt)
            assertNull(mapper.getMessage(swap))
            assertEquals(ModelSwapStatus.PROCESSING, swap.status)
        }
    }

    private fun nearSwapQuoteStatus(serverStatus: SwapStatus, deadline: Instant) =
        NearSwapQuoteStatus(
            response =
                SwapStatusResponseDto(
                    quoteResponse = quoteResponse(deadline = deadline),
                    status = serverStatus,
                    updatedAt = ""
                ),
            origin = asset(assetId = ORIGIN_ID, token = "TKA", chain = "chaina", decimals = 8),
            destination = asset(assetId = DEST_ID, token = "TKB", chain = "chainb", decimals = 6),
            depositAddress = DynamicSwapAddress(DEPOSIT_ADDRESS),
            destinationAddress = DynamicSwapAddress(RECIPIENT_ADDRESS),
            refundAddress = DynamicSwapAddress(REFUND_ADDRESS),
        )

    private fun quoteResponse(deadline: Instant): QuoteResponseDto =
        QuoteResponseDto(
            timestamp = EPOCH,
            quoteRequest =
                QuoteRequest(
                    dry = false,
                    swapType = SwapType.EXACT_INPUT,
                    slippageTolerance = 100,
                    originAsset = ORIGIN_ID,
                    destinationAsset = DEST_ID,
                    amount = BigDecimal("100000000"),
                    refundTo = REFUND_ADDRESS,
                    recipient = RECIPIENT_ADDRESS,
                    deadline = deadline,
                    appFees = emptyList()
                ),
            quote =
                QuoteDetails(
                    depositAddress = DEPOSIT_ADDRESS,
                    amountIn = BigDecimal("100000000"),
                    amountInFormatted = BigDecimal("1"),
                    amountInUsd = BigDecimal("10"),
                    minAmountIn = BigDecimal("100000000"),
                    amountOut = BigDecimal("2000000"),
                    amountOutFormatted = BigDecimal("2"),
                    amountOutUsd = BigDecimal("10"),
                    minAmountOut = BigDecimal("2000000"),
                    deadline = deadline
                )
        )

    private fun asset(assetId: String, token: String, chain: String, decimals: Int): SwapAsset =
        NearSwapAsset(
            tokenTicker = token,
            tokenName = StringResource.ByString(token),
            tokenIcon = imageRes(token),
            usdPrice = null,
            assetId = assetId,
            decimals = decimals,
            blockchain =
                SwapBlockchain(
                    chainTicker = chain,
                    chainName = StringResource.ByString(chain),
                    chainIcon = imageRes(chain)
                )
        )

    private companion object {
        const val ORIGIN_ID = "tka.chaina"
        const val DEST_ID = "tkb.chainb"
        const val DEPOSIT_ADDRESS = "deposit-address"
        const val RECIPIENT_ADDRESS = "recipient-address"
        const val REFUND_ADDRESS = "refund-address"
        val EPOCH: Instant = Instant.fromEpochSeconds(0)
    }
}
