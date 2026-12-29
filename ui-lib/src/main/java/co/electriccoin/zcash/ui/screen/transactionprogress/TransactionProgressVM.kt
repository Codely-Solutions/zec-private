package co.electriccoin.zcash.ui.screen.transactionprogress

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.exception.TransactionEncoderException
import cash.z.ecc.android.sdk.model.SubmitRejection
import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.ExactInputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ExactOutputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import co.electriccoin.zcash.ui.common.mapper.failureTitle
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.SubmitProposalState
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmissionProgressStore
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.loadingImageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.design.util.styledStringResource
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionDetailArgs
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressState.Background.ERROR
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressState.Background.PENDING
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressState.Background.SUCCESS
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

class TransactionProgressVM(
    private val sendEmail: SendEmailUseCase,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val submissions: SubmissionProgressStore,
    private val args: BoundTransactionProgressArgs,
    private val navigationRouter: NavigationRouter,
    synchronizerProvider: SynchronizerProvider,
    private val access: AppAccessSession,
) : ViewModel() {
    private val displayed = submissions.observe(args.submissionId)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val rejections = synchronizerProvider.synchronizer.flatMapLatest { engine ->
        engine?.rejectedTransactions?.onStart { emit(emptyMap()) } ?: flowOf(emptyMap())
    }

    internal fun state(visit: ScreenVisit, entryId: String): Flow<TransactionProgressState?> =
        combine(displayed, rejections, access.grant) { (proposal, submitState), rejected, grant ->
            val current = { visit.isCurrent() && access.permits(grant) }
            if (!current()) return@combine null
            if (proposal == null) return@combine unavailablePaymentProgress(Exit(entryId, current)::activity)
            when (submitState) {
                null, SubmitProposalState.Submitting -> {
                    createSendingState(proposal)
                }

                is SubmitProposalState.Result -> {
                    val permits = {
                        val id = args.submissionId
                        current() && id != null && submissions.ownsResult(id, submitState.submitResult)
                    }
                    val exit = Exit(entryId, permits)
                    when (submitState.submitResult) {
                        is SubmitResult.Success -> {
                            createSuccessState(proposal, submitState.submitResult, exit)
                        }

                        is SubmitResult.NonResubmittableError -> {
                            createNonResubmittableErrorState(proposal, submitState.submitResult, exit)
                        }

                        is SubmitResult.GrpcFailure -> {
                            val result = submitState.submitResult
                            result.rejectionState(rejected, exit::activity)
                                ?: createPendingState(proposal, result, exit)
                        }

                        is SubmitResult.Partial -> {
                            incompleteSubmission(submitState.submitResult, exit)
                        }
                    }
                }
            }
        }

    private inner class Exit(private val entryId: String, val permits: () -> Boolean) {
        fun activity() = leave(ActivityHistoryArgs)

        fun detail(id: String) = leave(TransactionDetailArgs(id))

        private fun leave(route: Any) {
            if (!permits()) return
            navigationRouter.navigateFromVisit(entryId, permits) {
                submissions.discard(args.submissionId)
                NavigationCommand.ReplaceAll(listOf(route))
            }
        }
    }

    private fun incompleteSubmission(
        result: SubmitResult.Partial,
        exit: Exit,
    ) = incompletePaymentProgress(
        result,
        bound = true,
        close = exit::activity,
        copy = { if (exit.permits()) copyToClipboard(value = result.txIds.joinToString()) },
        report = { viewModelScope.launch { if (exit.permits()) sendEmail(result, exit.permits) } },
    )

    private fun createSendingState(proposal: TransactionProposal?) =
        TransactionProgressState(
            onBack = {
                // do nothing
            },
            subtitle =
                when (proposal) {
                    is ShieldTransactionProposal -> {
                        stringRes(R.string.send_shieldingInfo).withStyle()
                    }

                    is SwapTransactionProposal -> {
                        stringRes(R.string.swapAndPay_sendingInfo).withStyle()
                    }

                    is MigrationSweepTransactionProposal -> {
                        stringRes(R.string.private_migration_submitting).withStyle()
                    }

                    else -> {
                        styledStringResource(
                            R.string.send_sendingInfo,
                            getAddressAbbreviated(proposal)
                        )
                    }
                },
            title =
                if (proposal is ShieldTransactionProposal) {
                    stringRes(R.string.send_confirmation_sending_title_transparent)
                } else {
                    stringRes(R.string.send_confirmation_sending_title)
                },
            middleButton = null,
            primaryButton = null,
            secondaryButton = null,
            background = null,
            image = loadingImageRes()
        )

    private fun createSuccessState(
        proposal: TransactionProposal,
        result: SubmitResult.Success,
        exit: Exit,
    ): TransactionProgressState {
        val txId = result.txIds.lastOrNull()
        return TransactionProgressState(
            onBack = exit::activity,
            background = SUCCESS,
            title = submissionTitle(proposal),
            subtitle = createSuccessSubtitle(proposal),
            middleButton =
                when (proposal) {
                    is ExactInputSwapTransactionProposal,
                    is ExactOutputSwapTransactionProposal -> {
                        null
                    }

                    else -> {
                        if (txId != null) {
                            ButtonState(
                                text = stringRes(R.string.send_viewTransaction),
                                onClick = { exit.detail(txId) }
                            )
                        } else {
                            null
                        }
                    }
                },
            secondaryButton =
                when (proposal) {
                    is ExactInputSwapTransactionProposal,
                    is ExactOutputSwapTransactionProposal -> {
                        ButtonState(
                            text = stringRes(R.string.general_close),
                            onClick = exit::activity,
                            style = ButtonStyle.SECONDARY
                        )
                    }

                    else -> {
                        null
                    }
                },
            primaryButton =
                when (proposal) {
                    is ExactInputSwapTransactionProposal,
                    is ExactOutputSwapTransactionProposal -> {
                        if (txId != null) {
                            ButtonState(
                                text = stringRes(R.string.swapAndPay_checkStatus),
                                onClick = { exit.detail(txId) },
                                style = ButtonStyle.PRIMARY
                            )
                        } else {
                            null
                        }
                    }

                    is MigrationSweepTransactionProposal -> {
                        ButtonState(
                            text = stringRes(R.string.general_close),
                            onClick = exit::activity,
                            style = ButtonStyle.PRIMARY
                        )
                    }

                    else -> {
                        ButtonState(
                            text = stringRes(R.string.general_close),
                            onClick = exit::activity,
                            style = ButtonStyle.TERTIARY
                        )
                    }
                },
            image = imageRes(listOf(R.drawable.ic_fist_punch, R.drawable.ic_face_star).random())
        )
    }

    private fun createPendingState(
        proposal: TransactionProposal,
        result: SubmitResult.GrpcFailure,
        exit: Exit,
    ): TransactionProgressState {
        val title = when (proposal) {
            is ExactInputSwapTransactionProposal -> R.string.swapAndPay_pendingSwapTitle
            is ExactOutputSwapTransactionProposal -> R.string.swapAndPay_pendingPayTitle
            is ShieldTransactionProposal -> R.string.send_pendingShieldingTitle
            else -> R.string.send_pendingTitle
        }
        val detail = result.txIds.lastOrNull()?.takeUnless {
            proposal is SwapTransactionProposal || result.reason == SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN
        }?.let { txId ->
            ButtonState(text = stringRes(R.string.send_viewTransaction), onClick = { exit.detail(txId) })
        }
        return pendingPaymentProgress(stringRes(title), result.pendingSubtitle(proposal), exit::activity, detail)
    }

    private fun createNonResubmittableErrorState(
        proposal: TransactionProposal,
        result: SubmitResult.NonResubmittableError,
        exit: Exit,
    ): TransactionProgressState =
        TransactionProgressState(
            onBack = exit::activity,
            background = ERROR,
            title =
                if (proposal is ShieldTransactionProposal) {
                    stringRes(R.string.send_failureShielding)
                } else {
                    stringRes(R.string.transaction_failedSend)
                },
            subtitle =
                when {
                    // Checked first — anchor errors can occur on any proposal type (swap, shield, regular)
                    // and the sync-guidance message is correct in all cases.
                    result.isAnchorError() -> {
                        stringRes(R.string.send_confirmation_failure_anchor_subtitle)
                    }

                    proposal is ExactInputSwapTransactionProposal -> {
                        stringRes(R.string.swapAndPay_failureSwapInfo)
                    }

                    proposal is ExactOutputSwapTransactionProposal -> {
                        stringRes(R.string.swapAndPay_failureSwapInfo)
                    }

                    proposal is ShieldTransactionProposal -> {
                        stringRes(R.string.send_failureShieldingInfo)
                    }

                    else -> {
                        stringRes(R.string.send_failureInfo)
                    }
                }.withStyle(),
            middleButton = null,
            secondaryButton =
                ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.send_report),
                    onClick = {
                        viewModelScope.launch {
                            if (!exit.permits()) return@launch
                            when (result) {
                                is SubmitResult.Error -> sendEmail(result)
                                is SubmitResult.Failure -> sendEmail(result)
                            }
                        }
                    },
                    style = ButtonStyle.TERTIARY
                ),
            primaryButton =
                ButtonState(
                    text = stringRes(R.string.general_close),
                    onClick = exit::activity,
                    style = ButtonStyle.PRIMARY
                ),
            image =
                imageRes(
                    listOf(
                        R.drawable.ic_skull,
                        R.drawable.ic_cloud_eyes,
                        R.drawable.ic_face_horns
                    ).random()
                )
        )
}

private fun SubmitResult.GrpcFailure.rejectionState(
    rejected: Map<TransactionId, SubmitRejection>,
    openActivity: () -> Unit,
): TransactionProgressState? {
    val refusals = rejectionsIn(rejected)
    return when {
        refusals.isEmpty() -> null
        refusals.size < txIds.distinct().size -> unavailablePaymentProgress(openActivity).copy(
            title = stringRes(R.string.rejected_some),
            subtitle = stringRes(R.string.rejected_check_activity).withStyle()
        )
        else -> unavailablePaymentProgress(openActivity).copy(
            background = ERROR,
            title = refusals.distinct().singleOrNull()?.failureTitle() ?: stringRes(R.string.rejected_multiple),
            subtitle = stringRes(R.string.rejected_check_activity).withStyle()
        )
    }
}

internal fun incompletePaymentProgress(
    result: SubmitResult.Partial,
    bound: Boolean,
    close: () -> Unit,
    copy: () -> Unit,
    report: () -> Unit,
) = TransactionProgressState(
    onBack = close,
    background = ERROR,
    title = stringRes(R.string.private_submission_incomplete),
    subtitle = stringRes(R.string.send_confirmation_multiple_trx_failure_text).withStyle(),
    middleButton = ButtonState(
        text = stringRes(R.string.send_confirmation_multiple_trx_failure_copy_button),
        onClick = copy,
        style = ButtonStyle.TERTIARY,
        icon = R.drawable.ic_copy,
    ),
    secondaryButton = ButtonState(
        text = stringRes(R.string.errorPage_action_contactSupport),
        onClick = report,
        style = ButtonStyle.TERTIARY,
    ),
    primaryButton = ButtonState(
        text = stringRes(if (bound) R.string.private_progress_open_activity else R.string.general_close),
        onClick = close,
    ),
    image = imageRes(R.drawable.ic_multi_trx_send_failed),
    transactionIds = result.txIds.map { stringRes(it) },
    showAppBar = true,
)

internal fun pendingPaymentProgress(
    title: StringResource,
    subtitle: StyledStringResource,
    openActivity: () -> Unit,
    detail: ButtonState? = null,
) = TransactionProgressState(
    onBack = openActivity,
    background = PENDING,
    title = title,
    subtitle = subtitle,
    middleButton = detail,
    secondaryButton = null,
    primaryButton = openActivityButton(openActivity),
    image = imageRes(listOf(R.drawable.ic_fist_punch, R.drawable.ic_face_star).random())
)

private fun openActivityButton(openActivity: () -> Unit) =
    ButtonState(text = stringRes(R.string.private_progress_open_activity), onClick = openActivity)

internal fun unavailablePaymentProgress(openActivity: () -> Unit) = TransactionProgressState(
    onBack = openActivity,
    background = null,
    title = stringRes(R.string.private_progress_unavailable_title),
    subtitle = stringRes(R.string.private_progress_unavailable_message).withStyle(),
    middleButton = null,
    secondaryButton = null,
    primaryButton = openActivityButton(openActivity),
    image = imageRes(R.drawable.ic_swap_quote_error),
    transactionIds = emptyList(),
    showAppBar = true,
)


/**
 * Subtitle shown on the pending screen for a resubmittable [SubmitResult.GrpcFailure]. A timeout
 * gets dedicated copy ("may still have been broadcast"); a non-timeout failure surfaces its
 * description when present. Returns null when there is nothing failure-specific to show, so the
 * caller falls back to the proposal-type default subtitle.
 */
internal fun SubmitResult.GrpcFailure.pendingDescription(): StyledStringResource? =
    when (reason) {
        SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN -> {
            stringRes(R.string.private_progress_unavailable_message).withStyle()
        }

        SubmitResult.GrpcFailure.Reason.TIMEOUT -> {
            stringRes(R.string.send_pendingTimeoutInfo).withStyle()
        }

        null -> {
            description
                ?.takeIf { it.isNotBlank() }
                ?.let { stringRes(it).withStyle() }
        }
    }

internal fun SubmitResult.GrpcFailure.pendingSubtitle(proposal: TransactionProposal): StyledStringResource =
    pendingDescription() ?: stringRes(
        when (proposal) {
            is Zip321TransactionProposal,
            is RegularTransactionProposal,
            is MigrationSweepTransactionProposal -> R.string.send_pendingInfo
            is ExactInputSwapTransactionProposal -> R.string.swapAndPay_pendingSwapInfo
            is ExactOutputSwapTransactionProposal -> R.string.swapAndPay_pendingPayInfo
            is ShieldTransactionProposal -> R.string.send_pendingShieldingInfo
        }
    ).withStyle()

// MOB-385 / MOB-1616: TransactionEncoderException.AnchorNotFoundException is the SDK's typed
// signal for this failure (zodl-inc/zodl-android-wallet-sdk#26) — thrown directly from
// createProposedTransactions, and nested as the cause of PcztException.CreatePcztFromProposalException
// from createPcztFromProposal, hence the cause-chain walk.
private fun SubmitResult.NonResubmittableError.isAnchorError(): Boolean {
    var throwable: Throwable? = (this as? SubmitResult.Error)?.cause
    while (throwable != null) {
        if (throwable is TransactionEncoderException.AnchorNotFoundException) {
            return true
        }
        throwable = throwable.cause
    }
    return false
}

internal fun SubmitResult.GrpcFailure.rejectionsIn(
    verdicts: Map<TransactionId, SubmitRejection>
): List<SubmitRejection> {
    val ids = txIds.toSet()
    return verdicts.filterKeys { it.txIdString() in ids }.values.toList()
}

internal fun submissionTitle(proposal: TransactionProposal) = when (proposal) {
    is ShieldTransactionProposal, is MigrationSweepTransactionProposal -> stringRes(R.string.private_transfer_submitted)
    else -> stringRes(R.string.send_success)
}

internal fun createSuccessSubtitle(proposal: TransactionProposal): StyledStringResource =
    when (proposal) {
        is ShieldTransactionProposal -> {
            stringRes(R.string.send_successShieldingInfo).withStyle()
        }

        is ExactInputSwapTransactionProposal -> {
            stringRes(R.string.swapAndPay_successSwapInfo).withStyle()
        }

        is ExactOutputSwapTransactionProposal -> {
            stringRes(R.string.swapAndPay_successPayInfo).withStyle()
        }

        is MigrationSweepTransactionProposal -> {
            stringRes(R.string.private_migration_submitted).withStyle()
        }

        else -> {
            styledStringResource(
                R.string.send_successInfo,
                getAddressAbbreviated(proposal)
            )
        }
    }

private fun getAddressAbbreviated(proposal: TransactionProposal?): StyledStringResource {
    val address = (proposal as? SendTransactionProposal)?.destination?.address
    return address?.let { stringResByAddress(it) } ?: stringRes("").withStyle()
}
