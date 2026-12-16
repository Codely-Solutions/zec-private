package co.electriccoin.zcash.ui.screen.transactionprogress

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.exception.TransactionEncoderException
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtEntry
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.stageResultFrom
import cash.z.ecc.android.sdk.model.SubmitRejection
import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.mapper.failureTitle
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.datasource.ExactInputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ExactOutputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.repository.SubmitProposalState
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.GetProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveTransactionSubmitStateUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmissionProgressStore
import co.electriccoin.zcash.ui.common.usecase.WalletReportAccess
import co.electriccoin.zcash.ui.common.usecase.ViewTransactionDetailAfterSuccessfulProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewTransactionsAfterSuccessfulProposalUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.asPrivacySensitive
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.loadingImageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.design.util.styledStringResource
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressState.Background.ERROR
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressState.Background.PENDING
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressState.Background.SUCCESS
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Suppress("TooManyFunctions")
class TransactionProgressVM(
    observeTransactionProposal: ObserveProposalUseCase,
    observeTransactionSubmitState: ObserveTransactionSubmitStateUseCase,
    private val getTransactionProposal: GetProposalUseCase,
    private val viewTransactionsAfterSuccessfulProposal: ViewTransactionsAfterSuccessfulProposalUseCase,
    private val viewTransactionDetailAfterSuccessfulProposal: ViewTransactionDetailAfterSuccessfulProposalUseCase,
    private val sendEmail: SendEmailUseCase,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val navigationRouter: NavigationRouter,
    private val reportAccess: WalletReportAccess,
    private val submissionProgress: SubmissionProgressStore? = null,
    private val progressArgs: BoundTransactionProgressArgs? = null,
    private val sourceEntryId: String? = null,
    synchronizerProvider: SynchronizerProvider? = null,
) : ViewModel() {
    private var reportDismissed = false
    private val reportPermission = reportAccess.bind(viewModelScope) { !reportDismissed }

    private fun shareReport(send: suspend (() -> Boolean) -> Unit) {
        val originalGrant = reportPermission()
        val allowed = { originalGrant() && canUseOutcome() }
        if (allowed()) viewModelScope.launch { send(allowed) }
    }

    private val submission = if (progressArgs == null) {
        combine(observeTransactionProposal.observeNullable(), observeTransactionSubmitState(), ::Pair)
    } else {
        submissionProgress?.observe(progressArgs.submissionId) ?: flowOf(null to null)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val rejections = synchronizerProvider?.synchronizer?.flatMapLatest { engine ->
        engine?.rejectedTransactions?.onStart { emit(emptyMap()) } ?: flowOf(emptyMap())
    } ?: flowOf(emptyMap())

    val state: StateFlow<TransactionProgressState?> =
        combine(submission, reportAccess.grantChanges(), rejections) { (proposal, submitState), _, rejected ->
            if (proposal == null) {
                return@combine createUnavailableState(submitState)
            }
            when (submitState) {
                null, SubmitProposalState.Submitting -> createSendingState(proposal)
                is SubmitProposalState.Result -> when (val result = submitState.submitResult) {
                    is SubmitResult.Success -> createSuccessState(proposal, result)
                    is SubmitResult.NonResubmittableError -> createNonResubmittableErrorState(proposal, result)
                    is SubmitResult.GrpcFailure -> {
                        val refusals = result.rejectionsIn(rejected)
                        when {
                            refusals.isEmpty() -> createPendingState(proposal, result)
                            refusals.size < result.txIds.distinct().size -> createUnavailableState(submitState).copy(
                                title = stringRes(R.string.rejected_some),
                                subtitle = stringRes(R.string.rejected_check_activity).withStyle()
                            )
                            else -> createUnavailableState(submitState).copy(
                                background = ERROR,
                                title = refusals.distinct().singleOrNull()?.failureTitle()
                                    ?: stringRes(R.string.rejected_multiple),
                                subtitle = stringRes(R.string.rejected_check_activity).withStyle()
                            )
                        }
                    }
                    is SubmitResult.Partial -> createFundsStuckState(result)
                }
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = createUnavailableState(null)
        )

    private fun createUnavailableState(submitState: SubmitProposalState?): TransactionProgressState {
        val result = (submitState as? SubmitProposalState.Result)?.submitResult
        val transactionIds = when (result) {
            is SubmitResult.Success -> result.txIds
            is SubmitResult.GrpcFailure -> result.txIds
            is SubmitResult.Partial -> result.txIds
            else -> emptyList()
        }
        return TransactionProgressState(
            onBack = ::onOpenActivity,
            background = null,
            title = stringRes(R.string.private_progress_unavailable_title),
            subtitle = stringRes(R.string.private_progress_unavailable_message).withStyle(),
            primaryButton = ButtonState(
                text = stringRes(R.string.private_recovery_open_activity),
                onClick = ::onOpenActivity,
            ),
            middleButton = null,
            secondaryButton = null,
            image = imageRes(R.drawable.ic_swap_quote_error),
            transactionIds = transactionIds.privateProgressIds(),
            showAppBar = true,
        )
    }

    private fun onOpenActivity() {
        if (reportDismissed) return
        reportDismissed = true
        stageActivity()
    }

    private fun stageActivity() {
        navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.ReplaceAll(listOf(ActivityHistoryArgs)) }
    }

    private fun createFundsStuckState(result: SubmitResult.Partial): TransactionProgressState {
        val ownsDisplayedWallet = reportAccess.captureWallet()
        return TransactionProgressState(
            onBack = ::onCloseClick,
            background = ERROR,
            title = stringRes(R.string.transaction_failedSend),
            subtitle = stringRes(R.string.send_confirmation_multiple_trx_failure_text).withStyle(),
            middleButton = null,
            secondaryButton =
                ButtonState(
                    text = stringRes(R.string.send_confirmation_multiple_trx_failure_copy_button),
                    onClick = {
                        if (ownsDisplayedWallet() && canUseOutcome() &&
                            navigationRouter.isForegroundAtEntry(sourceEntryId)
                        ) {
                            copyToClipboard(value = result.txIds.joinToString())
                        }
                    },
                    style = ButtonStyle.TERTIARY,
                    icon = R.drawable.ic_copy
                ),
            primaryButton =
                ButtonState(
                    text = stringRes(R.string.errorPage_action_contactSupport),
                    onClick = { shareReport { sendEmail(result, it) } },
                    style = ButtonStyle.PRIMARY
                ),
            image = imageRes(R.drawable.ic_multi_trx_send_failed),
            transactionIds = result.txIds.privateProgressIds(),
            showAppBar = true
        )
    }

    private suspend fun createSendingState(proposal: TransactionProposal?) =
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
                        stringRes("Your ZEC is being migrated to\nIronwood...").withStyle()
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

    private suspend fun createSuccessState(
        proposal: TransactionProposal,
        result: SubmitResult.Success
    ): TransactionProgressState {
        val txId = result.txIds.lastOrNull()
        return TransactionProgressState(
            onBack = ::onCloseClick,
            background = SUCCESS,
            title =
                if (proposal is ShieldTransactionProposal) {
                    stringRes(R.string.send_successShielding)
                } else {
                    stringRes(R.string.send_success)
                },
            subtitle =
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
                        stringRes(co.electriccoin.zcash.ui.design.R.string.migrationSuccess_subtitle).withStyle()
                    }

                    else -> {
                        styledStringResource(
                            R.string.send_successInfo,
                            getAddressAbbreviated(proposal)
                        )
                    }
                },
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
                                onClick = { onViewTransactionDetailClick(txId) }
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
                            onClick = ::onCloseClick,
                            style = ButtonStyle.SECONDARY
                        )
                    }

                    else -> {
                        null
                    }
                },
            primaryButton =
                when (proposal) {
                    is SwapTransactionProposal -> ButtonState(
                        text = stringRes(R.string.swapAndPay_checkStatus),
                        onClick = { openSwapDetails(proposal, txId) },
                        style = ButtonStyle.PRIMARY
                    )

                    is MigrationSweepTransactionProposal -> {
                        ButtonState(
                            text = stringRes(R.string.general_close),
                            onClick = ::onCloseClick,
                            style = ButtonStyle.PRIMARY
                        )
                    }

                    else -> {
                        ButtonState(
                            text = stringRes(R.string.general_close),
                            onClick = ::onCloseClick,
                            style = ButtonStyle.TERTIARY
                        )
                    }
                },
            image = imageRes(listOf(R.drawable.ic_fist_punch, R.drawable.ic_face_star).random())
        )
    }

    @Suppress("CyclomaticComplexMethod")
    private fun createPendingState(
        proposal: TransactionProposal,
        result: SubmitResult.GrpcFailure
    ): TransactionProgressState {
        val txId = result.txIds.lastOrNull()
        return TransactionProgressState(
            onBack = ::onCloseClick,
            background = PENDING,
            transactionIds = result.txIds.privateProgressIds(),
            title =
                when (proposal) {
                    // Same shape as this block's RegularTransactionProposal/default arm — a
                    // send-max sweep has no destination/memo of its own to show.
                    is Zip321TransactionProposal,
                    is RegularTransactionProposal,
                    is MigrationSweepTransactionProposal -> {
                        stringRes(R.string.send_pendingTitle)
                    }

                    is ExactInputSwapTransactionProposal -> {
                        stringRes(R.string.swapAndPay_pendingSwapTitle)
                    }

                    is ExactOutputSwapTransactionProposal -> {
                        stringRes(R.string.swapAndPay_pendingPayTitle)
                    }

                    is ShieldTransactionProposal -> {
                        stringRes(R.string.send_pendingShieldingTitle)
                    }
                },
            subtitle = result.pendingSubtitle(proposal),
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
                                onClick = { onViewTransactionDetailClick(txId) }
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
                            onClick = ::onCloseClick,
                            style = ButtonStyle.SECONDARY
                        )
                    }

                    else -> {
                        null
                    }
                },
            primaryButton =
                when (proposal) {
                    is SwapTransactionProposal -> ButtonState(
                        text = stringRes(R.string.swapAndPay_checkStatus),
                        onClick = { openSwapDetails(proposal, txId) },
                        style = ButtonStyle.PRIMARY
                    )

                    else -> if (result.reason == SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN) {
                        ButtonState(
                            text = stringRes(R.string.private_recovery_open_activity),
                            onClick = ::onOpenActivity,
                        )
                    } else {
                        ButtonState(
                            text = stringRes(R.string.general_close),
                            onClick = ::onCloseClick,
                            style = ButtonStyle.TERTIARY
                        )
                    }
                },
            image = imageRes(listOf(R.drawable.ic_fist_punch, R.drawable.ic_face_star).random())
        )
    }

    private fun createNonResubmittableErrorState(
        proposal: TransactionProposal,
        result: SubmitResult.NonResubmittableError
    ): TransactionProgressState =
        TransactionProgressState(
            onBack = ::onCloseClick,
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
                        shareReport { allowed ->
                            when (result) {
                                is SubmitResult.Error -> sendEmail(result, allowed)
                                is SubmitResult.Failure -> sendEmail(result, allowed)
                            }
                        }
                    },
                    style = ButtonStyle.TERTIARY
                ),
            primaryButton =
                ButtonState(
                    text = stringRes(R.string.general_close),
                    onClick = ::onCloseClick,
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

    private suspend fun getAddressAbbreviated(proposal: TransactionProposal?): StyledStringResource {
        val original = if (progressArgs == null) getTransactionProposal() else proposal
        val address = (original as? SendTransactionProposal)?.destination?.address
        return address?.let { stringResByAddress(it) } ?: stringRes("").withStyle()
    }

    private fun canUseOutcome(): Boolean =
        !reportDismissed && navigationRouter.isAtEntry(sourceEntryId) &&
            (progressArgs == null || submissionProgress?.canShow(progressArgs.submissionId) == true)

    private fun onCloseClick() {
        if (reportDismissed) return
        val ownsOutcome = canUseOutcome()
        reportDismissed = true
        if (ownsOutcome) viewTransactionsAfterSuccessfulProposal(sourceEntryId) else stageActivity()
    }

    private fun onViewTransactionDetailClick(txId: String) {
        if (canUseOutcome()) viewTransactionDetailAfterSuccessfulProposal(txId)
    }

    private fun openSwapDetails(proposal: SwapTransactionProposal, txId: String?) {
        if (canUseOutcome()) viewTransactionDetailAfterSuccessfulProposal(proposal, txId)
    }

    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        submissionProgress?.discard(progressArgs?.submissionId)
        super.onCleared()
    }
}

/**
 * Subtitle shown on the pending screen for a resubmittable [SubmitResult.GrpcFailure]. A timeout
 * gets dedicated copy ("may still have been broadcast"); a non-timeout failure surfaces its
 * description when present. Returns null when there is nothing failure-specific to show, so the
 * caller falls back to the proposal-type default subtitle.
 */
internal fun SubmitResult.GrpcFailure.pendingDescription(): StyledStringResource? =
    when (reason) {
        SubmitResult.GrpcFailure.Reason.TIMEOUT -> {
            stringRes(R.string.send_pendingTimeoutInfo).withStyle()
        }

        SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN -> {
            stringRes(R.string.send_pendingSdkStateInfo).withStyle()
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

internal fun List<String>.privateProgressIds() =
    takeIf { it.isNotEmpty() }?.map { stringRes(it).asPrivacySensitive() }
