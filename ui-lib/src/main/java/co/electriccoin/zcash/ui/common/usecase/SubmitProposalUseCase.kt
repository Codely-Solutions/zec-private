package co.electriccoin.zcash.ui.common.usecase

import androidx.annotation.RestrictTo
import androidx.annotation.VisibleForTesting
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.TransactionPool
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.common.repository.MigrationSweepRepository
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.BoundKeystoneSignArgs
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.SignKeystoneTransactionArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressArgs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

class SubmitProposalUseCase(
    private val navigationRouter: NavigationRouter,
    private val accountDataSource: AccountDataSource,
    private val zashiProposalRepository: ZashiProposalRepository,
    private val keystoneProposalRepository: KeystoneProposalRepository,
    private val ledgerProposalPipeline: LedgerProposalPipeline,
    private val ledgerNavigator: LedgerNavigator,
    private val biometricRepository: BiometricRepository,
    private val swapRepository: SwapRepository,
    private val metadataRepository: MetadataRepository,
    private val processSwapTransaction: ProcessSwapTransactionUseCase,
    private val prefillSend: PrefillSendUseCase,
    private val navigateToError: NavigateToErrorUseCase,
    private val reviews: ReviewedPaymentStore? = null,
    private val preparation: PreparePaymentReviewUseCase? = null,
    private val reviewedPayments: QueueReviewedPaymentUseCase? = null,
    private val appAccess: AppAccessSession? = null,
) {
    private val submissionMutex = Mutex()
    private var submittedReviewId: String? = null
    private var lastApprovedSwapReference: String? = null
    @set:RestrictTo(RestrictTo.Scope.TESTS)
    @VisibleForTesting
    internal var scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /**
     * Submit Zashi proposal and navigate to Transaction Progress screen, navigate to Keystone PCZT flow, or open
     * the Ledger sign sheet over the confirmation screen. An account that cannot spend gets the
     * unsupported-operation error instead, before any proposal is read.
     */
    suspend operator fun invoke() {
        if (!submissionMutex.tryLock()) return
        try {
            authenticate()
            val account = accountDataSource.getSelectedAccount()
            if (!account.isSpendable) {
                navigateToError(
                    ErrorArgs.General(
                        AccountOperationUnsupportedException.viewOnly()
                    )
                )
                return
            }
            val proposal = loadProposal(account)
            if (proposal is SwapTransactionProposal) prepareSwapTracking(proposal)
            when (account) {
                is KeystoneAccount -> {
                    navigationRouter.replace(SignKeystoneTransactionArgs)
                }

                is LedgerAccount -> {
                    ledgerNavigator.forwardToSign()
                }

                is ViewOnlyAccount -> {
                    throw AccountOperationUnsupportedException.viewOnly()
                }

                is ZodlAccount -> {
                    swapRepository.clear()
                    submitZashiProposal(proposal)
                    navigationRouter.replace(TransactionProgressArgs)
                }
            }
        } catch (_: BiometricsFailureException) {
            // do nothing
        } catch (_: BiometricsCancelledException) {
            // do nothing
        } catch (e: IllegalStateException) {
            navigateToError(ErrorArgs.General(e))
        } finally {
            submissionMutex.unlock()
        }
    }

    internal suspend fun submitReviewed(
        expected: ReviewedPayment,
        entryId: String,
        visit: ScreenVisit,
        confirmPublicInputs: suspend () -> Boolean,
    ) {
        val permitted = {
            reviews?.permits(expected) == true &&
                preparation?.isPublished(expected.owner.account, expected.proposal) == true
        }
        val canApprove = {
            permitted() && (expected.quote?.let { swapRepository.quote.value === it && it.canFund() } != false)
        }
        if (!visit.isCurrent() || !canApprove() || !submissionMutex.tryLock()) return
        try {
            val accepted = expected.acceptsInputs(confirmPublicInputs)
            if (!accepted || !visit.isCurrent() || !canApprove()) return
            authenticate()
            navigationRouter.navigateFromVisit(entryId, canApprove) {
                approveReviewedPayment(expected, permitted)
            }
        } catch (_: BiometricsFailureException) {
            // Keep the current review open.
        } catch (_: BiometricsCancelledException) {
            // Keep the current review open.
        } finally {
            submissionMutex.unlock()
        }
    }

    private fun approveReviewedPayment(expected: ReviewedPayment, permitted: () -> Boolean): NavigationCommand? =
        when (expected.owner.account) {
            is ZodlAccount -> {
                queueSoftware(expected, permitted)
            }
            is KeystoneAccount -> {
                val approval = keystoneProposalRepository.hardwarePayments.approve(
                    expected.proposal, expected.owner.account, expected.quote, permitted
                ).also { it.discardPrefill = expected::discardPrefill }
                NavigationCommand.Replace(listOf(BoundKeystoneSignArgs(approval.id)))
            }
            is LedgerAccount -> {
                val approval = ledgerProposalPipeline.hardwarePayments.approve(
                    expected.proposal, expected.owner.account, expected.quote, permitted
                ).also { it.discardPrefill = expected::discardPrefill }
                NavigationCommand.Forward(listOf(ledgerNavigator.approvedSignRoute(approval.id)))
            }
            is ViewOnlyAccount -> null
        }

    private fun queueSoftware(expected: ReviewedPayment, permitted: () -> Boolean): NavigationCommand? =
        if (submittedReviewId == expected.id) {
            null
        } else {
            reviewedPayments?.queue(expected.proposal, expected.owner.account, expected.quote, permitted) { admission ->
                zashiProposalRepository.submitApproved(expected.proposal, admission)
            }?.let { progress ->
                expected.discardPrefill()
                submittedReviewId = expected.id
                NavigationCommand.Replace(listOf(progress))
            }
        }

    suspend fun submitMigrationSweep(
        proposal: Proposal,
        amount: Zatoshi,
        account: WalletAccount,
        entryId: String,
        inReview: () -> Boolean,
        ownsReview: () -> Boolean,
    ) {
        val grant = appAccess?.capture()?.takeIf { ownsReview() } ?: return
        val selection = accountDataSource.confirmSelection(account) ?: return
        val permitted = { grant() && ownsReview() && selection.canOperate() }
        if (inReview() && permitted() && submissionMutex.tryLock()) {
            try {
                authenticate()
                if (inReview() && permitted()) {
                    prepareMigrationSweep(proposal, amount, account, entryId, inReview, permitted)
                }
            } catch (_: BiometricsFailureException) {
                // Keep the current review open.
            } catch (_: BiometricsCancelledException) {
                // Keep the current review open.
            } finally {
                submissionMutex.unlock()
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun prepareMigrationSweep(
        proposal: Proposal,
        amount: Zatoshi,
        account: WalletAccount,
        entryId: String,
        inReview: () -> Boolean,
        permitted: () -> Boolean,
    ) {
        val repository: MigrationSweepRepository = when (account) {
            is ZodlAccount -> zashiProposalRepository
            is KeystoneAccount -> keystoneProposalRepository
            is LedgerAccount -> throw AccountOperationUnsupportedException.ledger()
            is ViewOnlyAccount -> throw AccountOperationUnsupportedException.viewOnly()
        }
        repository.setMigrationSweepProposal(proposal, amount)
        val expected = repository.transactionProposal.value
        if (expected !is MigrationSweepTransactionProposal || expected.proposal !== proposal) return
        val current = { permitted() && repository.transactionProposal.value === expected }
        val active = { inReview() && current() }
        var handedOff = false
        try {
            if (!active()) return
            if (account is KeystoneAccount) keystoneProposalRepository.createPCZTFromProposal()
            navigationRouter.deliverFromVisit(entryId, active) {
                val route = if (account is KeystoneAccount) {
                    val approval = keystoneProposalRepository.hardwarePayments.approve(expected, account, null, current)
                    NavigationCommand.Forward(listOf(BoundKeystoneSignArgs(approval.id)))
                } else {
                    reviewedPayments?.queue(expected, account, null, current) { admission ->
                        zashiProposalRepository.submitApproved(expected, admission)
                    }?.let { NavigationCommand.Replace(listOf(it)) }
                }
                handedOff = route != null
                route
            }
        } finally {
            if (!handedOff) repository.clear(expected)
        }
    }

    private suspend fun authenticate() {
        biometricRepository.requestBiometrics(
            request =
                BiometricRequest(
                    message =
                        stringRes(
                            R.string.authentication_system_ui_subtitle,
                            stringRes(R.string.authentication_use_case_send_funds)
                        )
                )
        )
    }

    private suspend fun loadProposal(account: WalletAccount): TransactionProposal =
        when (account) {
            is KeystoneAccount -> keystoneProposalRepository.getTransactionProposal()
            is LedgerAccount -> ledgerProposalPipeline.getTransactionProposal()
            is ViewOnlyAccount -> throw AccountOperationUnsupportedException.viewOnly()
            is ZodlAccount -> zashiProposalRepository.getTransactionProposal()
        }

    private suspend fun prepareSwapTracking(proposal: SwapTransactionProposal) {
        val reference = proposal.destination.address
        check(reference != lastApprovedSwapReference && metadataRepository.getSwapMetadata(reference) == null) {
            "This swap is already tracked. Check its status before funding."
        }
        processSwapTransaction.persistBeforeFunding(proposal)
        lastApprovedSwapReference = reference
        val selectedSwapAsset = proposal.quote.destinationAsset
        metadataRepository.addSwapAssetToHistory(
            tokenTicker = selectedSwapAsset.tokenTicker,
            chainTicker = selectedSwapAsset.chainTicker
        )
    }

    private fun submitZashiProposal(proposal: TransactionProposal) {
        scope.launch {
            try {
                val result = zashiProposalRepository.submit()
                if (proposal is SwapTransactionProposal) {
                    processSwapTransaction(proposal, result)
                }
            } catch (_: Exception) {
                // do nothing
            } finally {
                prefillSend.clear()
            }
        }
    }
}

// Software proposals report PQ coins under TRANSPARENT. Shielding and migration use separate flows.
private suspend fun ReviewedPayment.acceptsInputs(confirm: suspend () -> Boolean): Boolean {
    if (owner.account !is ZodlAccount) return true
    return proposal.proposal.amountDrawnFrom(TransactionPool.TRANSPARENT).value == 0L || confirm()
}
