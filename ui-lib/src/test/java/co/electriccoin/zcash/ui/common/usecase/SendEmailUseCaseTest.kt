package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchType
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.swap.mismatch.SwapQuoteMismatchArgs
import java.io.IOException
import co.electriccoin.zcash.ui.design.util.getString
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import android.content.Intent
import io.mockk.mockk
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertTrue
import kotlin.test.assertFalse

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class SendEmailUseCaseTest {
    @Test
    fun reportsDistinguishLocalFailureFromUnknownSubmissionWithoutRawDetails() {
        val context = RuntimeEnvironment.getApplication()
        val reports = SendEmailUseCase(context, mockk(), mockk(), mockk(), mockk())
        fun body(): String? {
            val chooser = shadowOf(context).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            return chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!.getStringExtra(Intent.EXTRA_TEXT)
        }

        reports(SubmitResult.Failure(emptyList(), -1, "No transactions created"))
        assertEquals("The wallet created no transactions.", body())
        reports(SubmitResult.Failure(listOf("private-id"), 17, "private response"))
        assertEquals("Transaction submission failed.", body())
        val unknown = SubmitResult.GrpcFailure(listOf("private-id"), "private response")
        reports(unknown)
        assertEquals("Transaction submission status is unknown.", body())
        reports(unknown.copy(reason = SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN))
        assertEquals("The wallet SDK could not confirm submission.", body())
        reports(unknown.copy(reason = SubmitResult.GrpcFailure.Reason.TIMEOUT))
        assertEquals(context.getString(R.string.send_pendingTimeoutInfo), body())
    }

    /**
     * A pre-submission failure -- e.g. an [IOException] thrown while downloading Sapling params,
     * before any gRPC call was made -- is reported with its exception type and sanitized frames, never
     * as a fake gRPC status (MOB-1744).
     */
    @Test
    fun preSubmissionFailureKeepsFramesWithoutMessagesOrFileNames() {
        val cause = IOException("private memo", IllegalStateException("private recipient")).apply {
            stackTrace = arrayOf(StackTraceElement("Payment", "prepare", "private-file.kt", 42))
        }

        val detail = submitErrorPreSubmissionDetail(cause)

        assertEquals("IOException", detail.exceptionType)
        assertTrue(detail.description.contains("Payment.prepare:42"))
        assertFalse(detail.description.contains("private"))
    }

    @Test
    fun preSubmissionFailureUsesRealExceptionTypeForDifferentExceptions() {
        val illegalStateDetail = submitErrorPreSubmissionDetail(IllegalStateException("Transaction proposal is null"))

        assertEquals("IllegalStateException", illegalStateDetail.exceptionType)
        assertFalse(illegalStateDetail.description.contains("Transaction proposal is null"))
    }

    /**
     * The swap-type line of a quote-mismatch report follows the design's `CrossPay - ZEC > USDC
     * (Arbitrum)` shape: the mode's product name, then origin > destination with the chain spelled out
     * for everything but ZEC. Asserted on the string the labels compose through [render] against
     * [strings], which pins which value fills which placeholder and in what order.
     */
    @Test
    fun swapMismatchReportNamesTheModeAndBothAssets() {
        assertEquals(
            "CrossPay - ZEC > USDC (Arbitrum)",
            swapQuoteMismatchSwapTypeLabel(args(mode = SwapMode.EXACT_OUTPUT), ::chainName).render()
        )
    }

    @Test
    fun swapMismatchReportUsesTheModeProductNames() {
        val label = { mode: SwapMode ->
            swapQuoteMismatchSwapTypeLabel(args(mode = mode), ::chainName).render()
        }

        assertTrue(label(SwapMode.EXACT_INPUT).startsWith("Swap - "))
        assertTrue(label(SwapMode.EXACT_OUTPUT).startsWith("CrossPay - "))
        assertTrue(label(SwapMode.FLEX_INPUT).startsWith("Swap into ZEC - "))
    }

    @Test
    fun swapMismatchReportSpellsOutTheChainOfTheSoldAssetToo() {
        assertEquals(
            "Swap into ZEC - USDC (Arbitrum) > ZEC",
            swapQuoteMismatchSwapTypeLabel(
                args(
                    mode = SwapMode.FLEX_INPUT,
                    originTokenTicker = "usdc",
                    originChainTicker = "arb",
                    destinationTokenTicker = "zec",
                    destinationChainTicker = "zec"
                ),
                ::chainName
            ).render()
        )
    }

    @Test
    fun swapMismatchReportNamesTheKnownProvider() {
        assertEquals("NEAR", swapQuoteMismatchProviderLabel("near").render())
    }

    @Test
    fun swapMismatchReportUppercasesAnUnknownProviderId() {
        assertEquals("SOMESWAP", swapQuoteMismatchProviderLabel("someswap").render())
    }

    @Test
    fun swapMismatchTypesCarryASupportFacingLabel() {
        assertEquals(
            R.string.swap_mismatch_type_outputAmount,
            SwapQuoteMismatchType.OUTPUT_AMOUNT.reportLabelRes
        )
        assertEquals(
            R.string.swap_mismatch_type_recipientAddress,
            SwapQuoteMismatchType.RECIPIENT_ADDRESS.reportLabelRes
        )
    }

    /**
     * The `shareMismatch` overload's message body, pinning all four placeholders
     * of `swap_mismatch_support_email_body`: provider, swap-type line, mismatch type, and deposit
     * address.
     */
    @Test
    fun swapMismatchReportBodyPinsAllFourPlaceholders() {
        assertEquals(
            "ZEC Private rejected a swap-provider response that did not match the request. " +
                "Review these diagnostic details before sharing.\n\nSwap provider: NEAR\n" +
                "Swap type: CrossPay - ZEC > USDC (Arbitrum)\nMismatch type: Output amount\n" +
                "Deposit address: deposit-address",
            swapQuoteMismatchReportBody(args(mode = SwapMode.EXACT_OUTPUT), ::chainName).render()
        )
    }

    @Test
    fun swapMismatchReportBodyFallsBackToUnknownAddressWhenDepositAddressIsNull() {
        val body =
            swapQuoteMismatchReportBody(
                args(mode = SwapMode.EXACT_OUTPUT).copy(depositAddress = null),
                ::chainName
            ).render()

        assertTrue(body.endsWith("Deposit address: unknown"))
    }

    private fun chainName(chainTicker: String) =
        stringRes(if (chainTicker == "arb") "Arbitrum" else chainTicker)

    private fun StringResource.render() = getString(RuntimeEnvironment.getApplication())

    @Suppress("LongParameterList")
    private fun args(
        mode: SwapMode,
        originTokenTicker: String = "zec",
        originChainTicker: String = "zec",
        destinationTokenTicker: String = "usdc",
        destinationChainTicker: String = "arb"
    ) = SwapQuoteMismatchArgs(
        provider = "near",
        mode = mode,
        originTokenTicker = originTokenTicker,
        originChainTicker = originChainTicker,
        destinationTokenTicker = destinationTokenTicker,
        destinationChainTicker = destinationChainTicker,
        mismatchType = SwapQuoteMismatchType.OUTPUT_AMOUNT,
        depositAddress = "deposit-address"
    )
}
