package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import android.content.Intent
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.SelectedAccountUUIDProvider
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.NEAR_SWAP_PROVIDER
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.model.ZEC_TICKER
import co.electriccoin.zcash.ui.common.provider.BlockchainProvider
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.support.model.SupportInfoType
import co.electriccoin.zcash.ui.screen.swap.mismatch.SwapQuoteMismatchArgs
import co.electriccoin.zcash.ui.util.EmailUtil

@Suppress("TooManyFunctions")
class SendEmailUseCase(
    private val context: Context,
    private val getSupport: GetSupportUseCase,
    private val blockchainProvider: BlockchainProvider,
    private val access: AppAccessSession,
    private val selection: SelectedAccountUUIDProvider,
) {
    private fun reportPermission(): (() -> Boolean)? {
        val unlocked = access.capture()
        val revision = selection.revision
        if (unlocked == null || selection.selectionWritePending) return null
        return { unlocked() && revision == selection.revision }
    }

    internal fun sendBlankSupport(isAllowed: () -> Boolean): Boolean =
        sendSupportEmail(context.getString(R.string.app_name), "", isAllowed)

    /**
     * Sends a generic email with custom recipient, subject and message.
     */
    operator fun invoke(
        address: StringResource,
        subject: StringResource,
        message: StringResource
    ) {
        val recipientAddress = address.getString(context)
        val messageSubject = subject.getString(context)
        val messageBody = message.getString(context)
        sendSupportEmail(
            subject = messageSubject,
            messageBody =
                buildString {
                    appendLine("To: $recipientAddress")
                    appendLine()
                    appendLine(messageBody)
                }
        )
    }

    /**
     * Share diagnostic frame names without exception messages or nested provider responses.
     */
    suspend operator fun invoke(exception: Exception, isAllowed: () -> Boolean = { true }): Boolean =
        shareDiagnostics(isAllowed) { exception.reportFrames() }

    suspend operator fun invoke(
        synchronizerError: SynchronizerError,
        isAllowed: () -> Boolean = { true },
    ): Boolean = shareDiagnostics(isAllowed) {
        synchronizerError.cause?.reportFrames() ?: synchronizerError.javaClass.simpleName
    }

    private suspend fun shareDiagnostics(isAllowed: () -> Boolean, body: () -> String): Boolean {
        val permitted = if (isAllowed()) reportPermission() else null
        if (permitted == null) return false
        return runCatchingRecoverable {
            val info = getSupport().toSupportString(SupportInfoType.entries.toSet())
            currentCoroutineContext().ensureActive()
            sendSupportEmail(
                isAllowed = { permitted() && isAllowed() },
                subject = context.getString(R.string.app_name),
                messageBody = EmailUtil.formatMessage(body = body(), supportInfo = info),
            )
        }.getOrDefault(false)
    }

    // A missing submission can occur during shielding as well as a payment.
    suspend operator fun invoke(submitResult: SubmitResult.Partial, isAllowed: () -> Boolean): Boolean {
        currentCoroutineContext().ensureActive()
        return sendSupportEmail(
            isAllowed = isAllowed,
            subject = context.getString(R.string.app_name),
            messageBody = buildString {
                appendLine(context.getString(R.string.send_confirmation_multiple_report_text))
                appendLine(context.getString(R.string.send_confirmation_multiple_report_statuses))
                append(submitResult.statuses.joinToString())
            }
        )
    }

    // Empty creation results have a local sentinel code, not a server status.
    operator fun invoke(submitResult: SubmitResult.Failure): Boolean {
        return shareSubmissionReport(
            if (submitResult.txIds.isEmpty()) R.string.report_no_transactions else R.string.report_submission_failed
        )
    }

    operator fun invoke(submitResult: SubmitResult.GrpcFailure): Boolean {
        return shareSubmissionReport(
            when (submitResult.reason) {
                SubmitResult.GrpcFailure.Reason.TIMEOUT -> R.string.send_pendingTimeoutInfo
                SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN -> R.string.report_sdk_uncertain
                null -> R.string.report_submission_unknown
            }
        )
    }

    private fun shareSubmissionReport(message: Int): Boolean {
        return sendSupportEmail(context.getString(R.string.app_name), context.getString(message))
    }

    /** A local creation error has no server response code. */
    operator fun invoke(submitResult: SubmitResult.Error): Boolean {
        val detail = submitErrorPreSubmissionDetail(submitResult.cause)
        return sendSupportEmail(
            subject = context.getString(R.string.app_name),
            messageBody =
                EmailUtil.formatMessage(
                    body = "Error before transaction submission (no gRPC call was made)",
                    supportInfo =
                        context.getString(
                            R.string.send_confirmation_report_status_presubmission_failure,
                            detail.exceptionType,
                            detail.description,
                        )
                )
        )
    }

    // A swap report identifies a deposit. Keep device and wallet diagnostics out of this handoff.
    internal suspend fun shareSwap(saved: TransactionSwapMetadata, isAllowed: () -> Boolean): Boolean {
        if (!isAllowed()) return false
        currentCoroutineContext().ensureActive()
        return sendSupportEmail(
            isAllowed = isAllowed,
            subject = context.getString(R.string.transaction_detail_support_email_subject),
            messageBody = context.getString(
                R.string.transaction_detail_support_email_body,
                saved.depositAddress,
                saved.origin.value(),
                saved.destination.value(),
            ),
        )
    }

    internal suspend fun shareMismatch(args: SwapQuoteMismatchArgs, current: () -> Boolean): Boolean {
        val permitted = reportPermission()?.takeIf { current() } ?: return false
        currentCoroutineContext().ensureActive()
        return sendSupportEmail(
            isAllowed = { current() && permitted() },
            subject = context.getString(R.string.swap_mismatch_support_email_subject),
            messageBody = swapQuoteMismatchReportBody(args) { chainTicker ->
                blockchainProvider.getBlockchain(chainTicker).chainName
            }.getString(context),
        )
    }

    /**
     * Export diagnostics through a user-selected share target; no upstream recipient.
     */
    private fun sendSupportEmail(
        subject: String,
        messageBody: String,
        isAllowed: () -> Boolean = { true },
    ): Boolean {
        val shareIntent = Intent.createChooser(
            EmailUtil.newTextShareIntent(subject = subject, messageBody = messageBody),
            null
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return isAllowed() && runCatching { context.startActivity(shareIntent) }.isSuccess
    }

    private fun SimpleSwapAsset.value() = "$tokenTicker - " + chainName.getString(context)
}

/**
 * The exception type and sanitized frames behind a [SubmitResult.Error] -- a failure that happened
 * before any gRPC call was made. Kept separate from the gRPC-status reporting above so a
 * pre-submission failure is never rendered with a fake gRPC status (MOB-1744).
 */
internal data class SubmitErrorPreSubmissionDetail(
    val exceptionType: String,
    val description: String
)

private const val PRE_SUBMISSION_STACK_TRACE_LIMIT = 250

internal fun submitErrorPreSubmissionDetail(cause: Exception): SubmitErrorPreSubmissionDetail =
    SubmitErrorPreSubmissionDetail(
        exceptionType = cause::class.java.simpleName.ifEmpty { cause::class.java.name },
        description = cause.reportFrames().take(PRE_SUBMISSION_STACK_TRACE_LIMIT)
    )

/**
 * The support-facing name of a swap provider, e.g. the `near` [co.electriccoin.zcash.ui.common.model.SwapQuote]
 * provider id renders as `NEAR`. A provider we carry no copy for falls back to its uppercased id.
 */
internal fun swapQuoteMismatchProviderLabel(provider: String): StringResource =
    when (provider.lowercase()) {
        NEAR_SWAP_PROVIDER -> stringRes(R.string.swap_mismatch_provider_near)
        else -> stringRes(provider.uppercase())
    }

/**
 * The support-facing body of a rejected-swap-quote report email, pinning the four placeholders of
 * `swap_mismatch_support_email_body`: the provider, the swap-type line, the failed check, and the
 * deposit address (or its "unknown" fallback when the quote never reached one).
 */
internal fun swapQuoteMismatchReportBody(
    args: SwapQuoteMismatchArgs,
    chainName: (String) -> StringResource
): StringResource =
    stringRes(
        R.string.swap_mismatch_support_email_body,
        swapQuoteMismatchProviderLabel(args.provider),
        swapQuoteMismatchSwapTypeLabel(args, chainName),
        stringRes(args.mismatchType.reportLabelRes),
        args.depositAddress
            ?.let { stringRes(it) }
            ?: stringRes(R.string.swap_mismatch_quoteId_unknown)
    )

/**
 * The support-facing swap-type line of a mismatch report, e.g. `CrossPay - ZEC > USDC (Arbitrum)`.
 * [chainName] resolves a chain ticker to its display name, and the chain is omitted for ZEC, which has
 * only one.
 */
internal fun swapQuoteMismatchSwapTypeLabel(
    args: SwapQuoteMismatchArgs,
    chainName: (String) -> StringResource
): StringResource =
    stringRes(
        R.string.swap_mismatch_swapType_format,
        stringRes(
            when (args.mode) {
                SwapMode.EXACT_INPUT -> R.string.swap_mismatch_mode_swap
                SwapMode.EXACT_OUTPUT -> R.string.swap_mismatch_mode_crosspay
                SwapMode.FLEX_INPUT -> R.string.swap_mismatch_mode_swapIntoZec
            }
        ),
        swapQuoteMismatchAssetLabel(args.originTokenTicker, args.originChainTicker, chainName),
        swapQuoteMismatchAssetLabel(args.destinationTokenTicker, args.destinationChainTicker, chainName)
    )

private fun swapQuoteMismatchAssetLabel(
    tokenTicker: String,
    chainTicker: String,
    chainName: (String) -> StringResource
): StringResource =
    if (tokenTicker.equals(ZEC_TICKER, ignoreCase = true) && chainTicker.equals(ZEC_TICKER, ignoreCase = true)) {
        stringRes(tokenTicker.uppercase())
    } else {
        stringRes(R.string.swap_mismatch_asset_format, stringRes(tokenTicker.uppercase()), chainName(chainTicker))
    }

private const val DIAGNOSTIC_FRAMES = 12
private const val DIAGNOSTIC_FRAME_LENGTH = 160

internal fun Throwable.reportFrames(): String = buildString {
    appendLine(this@reportFrames.javaClass.name.take(DIAGNOSTIC_FRAME_LENGTH))
    stackTrace.take(DIAGNOSTIC_FRAMES).forEach { frame ->
        appendLine("${frame.className}.${frame.methodName}:${frame.lineNumber}".take(DIAGNOSTIC_FRAME_LENGTH))
    }
}
