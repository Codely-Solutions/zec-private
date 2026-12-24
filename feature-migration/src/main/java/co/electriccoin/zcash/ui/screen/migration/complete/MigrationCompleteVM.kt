package co.electriccoin.zcash.ui.screen.migration.complete

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.MigrationState
import co.electriccoin.zcash.ui.screen.migration.review.orchardPayment
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.datasource.ApprovedSdkPayment
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.ZashiSpendingKeyDataSource
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.common.model.migration.MIGRATION_RESIDUAL_MIN_ZATOSHI
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.migration.formatMigrationDuration
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.requireSpendable
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.provider.HasLockedOrchardDustStorageProvider
import co.electriccoin.zcash.ui.common.provider.HasSeenMigrationCompleteStorageProvider
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetIronwoodBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.success.MigrationSuccessArgs
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.BoundKeystoneSignArgs
import co.electriccoin.zcash.work.MigrationScheduler
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import co.electriccoin.zcash.ui.design.R as DesignR

class MigrationCompleteVM(
    private val args: MigrationCompleteArgs,
    private val getOrchardBalance: GetOrchardBalanceUseCase,
    private val getIronwoodBalance: GetIronwoodBalanceUseCase,
    private val hasSeenMigrationCompleteStorageProvider: HasSeenMigrationCompleteStorageProvider,
    private val hasLockedOrchardDustStorageProvider: HasLockedOrchardDustStorageProvider,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val zashiSpendingKeyDataSource: ZashiSpendingKeyDataSource,
    private val biometricRepository: BiometricRepository,
    private val proposalDataSource: ProposalDataSource,
    private val keystoneProposalRepository: KeystoneProposalRepository,
    private val migrationScheduler: MigrationScheduler,
    private val migrationNotifier: MigrationNotifier,
    private val migrationWrites: MigrationWalletWrites? = null,
    private val appAccess: AppAccessSession? = null,
    private val entryId: String = "",
) : ViewModel() {
    private data class Summary(
        val totalTransferred: Long,
        val totalCount: Int,
        val firstAt: Long,
        val lastAt: Long,
        val dustZatoshi: Long,
    )

    private data class MigrateAnywayProposal(
        val proposal: Proposal,
        val amountZatoshi: Zatoshi,
        val owner: MigrationWriteOwner,
        val permits: () -> Boolean,
    )

    private val origin = migrationWrites?.captureSelected()?.takeIf { it.accountKey == args.accountKey }

    private fun stillSelected() = origin != null && migrationWrites?.currentAccount(origin) != null

    private val loadLce = mutableLce<Summary>()
    private val migrateAnywayLce = mutableLce<Unit>()

    private val migrateAnywayFailure = MutableStateFlow<SubmitResult?>(null)

    init {
        loadLce.execute {
            val owner = checkNotNull(origin) { "Migration account is unavailable" }
            check(stillSelected())
            // MOB-1750: the residue variant's "In Ironwood" row is the live Ironwood pool
            // balance (GetIronwoodBalanceUseCase, same source GetBalancePoolsUseCase's Balance
            // Breakdown sheet already uses) rather than the migration engine's own campaign-
            // scoped bookkeeping — and the view never shows totalCount/duration for this variant
            // (SummaryCard's residue branch omits those rows), so there's nothing to gain from
            // reading getMigrationSummary() here at all. That engine summary can genuinely have
            // no rows for this account (e.g. after a debug migration restart, or a residue not
            // tied to any in-app-run campaign at all) even though the wallet's real Ironwood
            // balance is very much nonzero — reading it here would show a misleading
            // "0.000 ZEC" next to real prior "Migrated" activity.
            val result = if (args.isResidueOnly) {
                Summary(
                    totalTransferred = getIronwoodBalance().value,
                    totalCount = 0,
                    firstAt = 0L,
                    lastAt = 0L,
                    dustZatoshi = getOrchardBalance().value,
                )
            } else {
                // Read the REAL migration summary (amount migrated, transfer count, duration)
                // from the ENGINE's persisted migration data — the single source of truth that
                // survives completion. The app-side plan is cleared once migration finishes, so
                // it can no longer supply these (it would read 0.000 ZEC / 0 of 0). Null-safe: a
                // missing summary falls back to zeros. "Total transferred" here is deliberately
                // about *this specific completed campaign*, not the account's current Ironwood
                // total (see the residue branch above for that).
                val summary = checkNotNull(getOrchardMigrationSdk(owner.accountKey)).getMigrationSummary()
                Summary(
                    totalTransferred = summary?.totalMigratedZatoshi ?: 0L,
                    totalCount = summary?.transferCount ?: 0,
                    firstAt = summary?.firstMinedEpochSeconds ?: 0L,
                    lastAt = summary?.lastMinedEpochSeconds ?: 0L,
                    dustZatoshi = getOrchardBalance().value,
                )
            }
            check(stillSelected())
            if (!args.isResidueOnly) retireCompletedRun(owner)
            check(stillSelected())
            result
        }
    }

    // Recheck under the drive lock. A restored screen cannot cancel a replacement plan.
    private suspend fun retireCompletedRun(owner: MigrationWriteOwner) {
        migrationWrites?.mutate(
            owner,
            prepare = { sdk -> Unit.takeIf { sdk.getMigrationState() == MigrationState.Complete } },
            commit = { _, _ ->
                migrationScheduler.cancel(owner.accountKey)
                migrationNotifier.cancel(owner.accountKey)
                migrationNotifier.cancelStepDue(owner.accountKey)
            },
        )
    }

    val state: StateFlow<LceState<MigrationCompleteState>> =
        combine(
            loadLce.state,
            hasLockedOrchardDustStorageProvider.observe(),
            migrateAnywayLce.state,
            migrateAnywayFailure,
        ) { lce, isLocked, migrateAnywayState, failure ->
            lce.success?.let { summary ->
                createState(summary, isLocked, migrateAnywayState.loading, failure)
            }
        }.withLce(groupLce(loadLce, migrateAnywayLce), errorStateMapper::mapToState).stateIn(this)

    private fun createState(
        summary: Summary,
        isLocked: Boolean,
        isMigrating: Boolean,
        failure: SubmitResult?,
    ): MigrationCompleteState =
        MigrationCompleteState(
            totalTransferred = stringRes(Zatoshi(summary.totalTransferred)),
            remainingDust = if (summary.dustZatoshi > 0L) stringRes(Zatoshi(summary.dustZatoshi)) else null,
            isDustLocked = isLocked,
            transfersProgress =
                stringRes(
                    DesignR.string.migrationComplete_transfersProgress,
                    summary.totalCount,
                    summary.totalCount
                ),
            // The full campaign span between its first and last MINED transfer -- both timestamps
            // are already on-chain-public, so the pre-broadcast correlation risk the privacy floor
            // guards against (see formatMigrationDuration's kdoc) doesn't apply here; flooring it
            // would only inflate an already-short real duration up to a full hour on mainnet.
            duration =
                stringRes(
                    formatMigrationDuration(summary.lastAt - summary.firstAt, applyPrivacyFloor = false)
                ),
            isMigrating = isMigrating,
            isResidueOnly = args.isResidueOnly,
            onDone = ::onDone,
            onMigrateAnyway = { migrateAnywayLce.guardLoading(::onMigrateAnyway) },
            failureSheet =
                failure?.let {
                    MigrationTransferFailureState(
                        message = migrateAnywaySubmitFailureMessage(it),
                        onRetry = null,
                        onDismiss = {
                            if (it is SubmitResult.GrpcFailure) navigationRouter.replaceAll(ActivityHistoryArgs)
                            else migrateAnywayFailure.value = null
                        },
                        checkActivity = if (it is SubmitResult.GrpcFailure) {
                            { navigationRouter.replaceAll(ActivityHistoryArgs) }
                        } else {
                            null
                        },
                    )
                },
        )

    private fun migrateAnywaySubmitFailureMessage(result: SubmitResult): StringResource =
        when (result) {
            is SubmitResult.GrpcFailure -> stringRes(R.string.private_progress_unavailable_message)
            is SubmitResult.Failure -> stringRes(DesignR.string.migrationComplete_migrateAnywayFailureRejected)
            is SubmitResult.Error -> stringRes(DesignR.string.migrationComplete_migrateAnywayFailureError)
            is SubmitResult.Partial -> stringRes(DesignR.string.migrationComplete_migrateAnywayFailurePartial)
            is SubmitResult.Success -> error("migrateAnywaySubmitFailureMessage called with a Success result")
        }

    private fun onDone() {
        viewModelScope.launch {
            try {
                val owner = origin ?: return@launch
                val writer = migrationWrites ?: return@launch
                val account = writer.currentAccount(owner) ?: return@launch
                val moreRoundsNeeded = account is KeystoneAccount &&
                    getOrchardBalance().value >= MIGRATION_RESIDUAL_MIN_ZATOSHI
                if (!moreRoundsNeeded) {
                    writer.updateForOwner(owner) {
                        hasSeenMigrationCompleteStorageProvider.markSeen(owner.accountKey)
                        true
                    }
                }
            } catch (_: java.io.IOException) {
                // The reminder may reappear. A failed preference write must not prevent leaving.
            } finally {
                navigationRouter.navigateFromVisit(entryId, { true }) { NavigationCommand.BackToRoot }
            }
        }
    }

    // Mirrors MigrationReviewVM.confirmImmediate() — the canonical reference implementation for
    // sweeping a residual balance via the IMMEDIATE-mode send-max Proposal. Unlike Review, there's
    // no separate propose-then-confirm split here: propose and submit both happen in this single
    // user-triggered action, since this screen never shows a review step of its own for it.
    private fun onMigrateAnyway() =
        migrateAnywayLce.execute {
            val grant = appAccess?.capture() ?: return@execute
            val writer = migrationWrites ?: return@execute
            val owner = origin ?: return@execute
            writer.currentAccount(owner)?.requireSpendable() ?: return@execute
            val permit = writer.capturePermit(owner) ?: return@execute
            val stillApproved = { grant() && permit() }
            try {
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
            } catch (_: BiometricsFailureException) {
                return@execute
            } catch (_: BiometricsCancelledException) {
                return@execute
            }
            if (!stillApproved()) return@execute
            val sdk = getOrchardMigrationSdk(owner.accountKey) ?: return@execute
            val available = getOrchardBalance()
            val proposal = sdk.proposeImmediateMigration()
            if (stillApproved()) {
                val pending = MigrateAnywayProposal(proposal, proposal.orchardPayment(available), owner, stillApproved)
                submitMigrateAnyway(pending)
            }
        }

    private suspend fun submitMigrateAnyway(reviewed: MigrateAnywayProposal) {
        val account = migrationWrites?.currentAccount(reviewed.owner)?.takeIf { reviewed.permits() }
            ?: return
        if (account is LedgerAccount) throw AccountOperationUnsupportedException.ledger()
        account.requireSpendable()
        if (account is KeystoneAccount) {
            keystoneProposalRepository.setMigrationSweepProposal(reviewed.proposal, reviewed.amountZatoshi)
            val pending = keystoneProposalRepository.transactionProposal.value as? MigrationSweepTransactionProposal
            if (pending?.proposal !== reviewed.proposal) return
            keystoneProposalRepository.createPCZTFromProposal()
            val current = { reviewed.permits() && keystoneProposalRepository.transactionProposal.value === pending }
            navigationRouter.navigateFromVisit(entryId, current) {
                val approved = keystoneProposalRepository.hardwarePayments.approve(pending, account, null, current)
                NavigationCommand.Forward(listOf(BoundKeystoneSignArgs(approved.id)))
            }
        } else {
            submitSoftwareResidue(reviewed)
        }
    }

    private suspend fun submitSoftwareResidue(reviewed: MigrateAnywayProposal) {
        val signer = zashiSpendingKeyDataSource.paymentSigner()
        val admit = { check(reviewed.permits()) { "The migration wallet changed." } }
        val result = withContext(NonCancellable) {
            proposalDataSource.submitApprovedTransaction(
                ApprovedSdkPayment.Software(reviewed.proposal, signer),
                PaymentSubmissionAdmission(admit, admit),
            )
        }
        when (result) {
            is SubmitResult.Success -> navigationRouter.navigateFromVisit(entryId, reviewed.permits) {
                NavigationCommand.Forward(listOf(MigrationSuccessArgs(result.txIds.lastOrNull())))
            }
            else -> migrateAnywayFailure.value = result
        }
    }
}
