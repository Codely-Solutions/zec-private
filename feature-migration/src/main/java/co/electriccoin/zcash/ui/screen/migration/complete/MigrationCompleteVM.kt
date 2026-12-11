package co.electriccoin.zcash.ui.screen.migration.complete

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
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
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.LockOrchardBalanceUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.lockexplainer.MigrationLockExplainerArgs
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
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val lockOrchardBalance: LockOrchardBalanceUseCase,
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

    private val loadLce = mutableLce<Summary>()
    private val migrateAnywayLce = mutableLce<Unit>()

    // Locking runs inline on this screen (the "Lock balance" button) rather than in the explainer
    // sheet, so its loading/error state is kept OUT of groupLce below — a lock in progress shows a
    // spinner on the button, it must never blank the whole success screen behind a full-screen
    // loader, and a lock error simply re-enables the button for a retry.
    private val lockLce = mutableLce<Unit>()
    private val migrateAnywayFailure = MutableStateFlow<SubmitResult?>(null)

    init {
        loadLce.execute {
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
            if (args.isResidueOnly) {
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
                val summary = getOrchardMigrationSdk().getMigrationSummary()
                Summary(
                    totalTransferred = summary?.totalMigratedZatoshi ?: 0L,
                    totalCount = summary?.transferCount ?: 0,
                    firstAt = summary?.firstMinedEpochSeconds ?: 0L,
                    lastAt = summary?.lastMinedEpochSeconds ?: 0L,
                    dustZatoshi = getOrchardBalance().value,
                )
            }
        }
        // Cancel the background chain and clear any leftover notification as soon as THIS screen
        // is shown, not deferred until the user taps "Got it" (the previous behavior — onDone()
        // still cancels the scheduler too, harmlessly idempotent, but the notifier calls only ever
        // lived there before this change). Reaching this screen at all means the migration is
        // genuinely over — the whole window between "the completion screen renders" and "the user
        // dismisses it" is a stretch where a stray step-due alarm or a leftover progress
        // notification would be showing wrong information right underneath a screen already
        // telling the user they're done. viewModelScope.launch (not tied to loadLce) so a slow or
        // failed summary read never delays this — cleanup and content load are independent.
        viewModelScope.launch {
            withContext(NonCancellable) {
                val accountKeyId = getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()
                migrationScheduler.cancel(accountKeyId)
                migrationNotifier.cancel(accountKeyId)
                migrationNotifier.cancelStepDue(accountKeyId)
            }
        }
    }

    val state: StateFlow<LceState<MigrationCompleteState>> =
        combine(
            loadLce.state,
            hasLockedOrchardDustStorageProvider.observe(),
            migrateAnywayLce.state,
            lockLce.state,
            migrateAnywayFailure,
        ) { lce, isLocked, migrateAnywayState, lockState, failure ->
            lce.success?.let { summary ->
                createState(summary, isLocked, migrateAnywayState.loading, lockState.loading, failure)
            }
        }.withLce(groupLce(loadLce, migrateAnywayLce), errorStateMapper::mapToState).stateIn(this)

    private fun createState(
        summary: Summary,
        isLocked: Boolean,
        isMigrating: Boolean,
        isLocking: Boolean,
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
            isLocking = isLocking,
            isResidueOnly = args.isResidueOnly,
            onDone = ::onDone,
            onMigrateAnyway = { migrateAnywayLce.guardLoading(::onMigrateAnyway) },
            onLockBalance = { lockLce.guardLoading(::onLockBalance) },
            onHelp = ::onHelp,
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
                // Keystone-only auto-continuation (hot-wallet multi-run is deferred): if residual
                // Orchard balance is still at or above the engine's real migratable minimum (not
                // just non-zero — a multi-round campaign's per-round MigrationState.Complete doesn't
                // distinguish "genuinely done" from "this round's transfers are mined, more residual
                // needs another round"), clear the plan instead of marking "seen" —
                // GetHomeMessageUseCase's migrationMessageFor() then naturally re-evaluates to
                // REQUIRED (plan == null) even though the SDK's own MigrationState is still Complete
                // (it only advances once the next round is actually committed).
                // MIGRATION_RESIDUAL_MIN_ZATOSHI (not the smaller MIGRATION_DUST_THRESHOLD_ZATOSHI)
                // is the correct gate here: it's the same constant migrationMessageFor() uses to
                // decide "Migrate now" vs. the residue/lock flow. A residual between the two
                // thresholds is un-migratable (proposeMigrationTransfers returns NothingToMigrate),
                // so gating on the smaller dust threshold used to make this flag true for a residual
                // the engine could never actually turn into another round — leaving the completion
                // screen unmarked "seen" while the home banner had already moved on to the residue
                // flow for the same balance.
                // Guarded (2026-08-07 Fable review): this sat in a try/finally with no catch — the
                // finally block (navigate back) would still run on an exception partway through this
                // block, but the exception then propagated past it uncaught, crashing the app right
                // after navigating.
                val moreRoundsNeeded =
                    getSelectedWalletAccount() is KeystoneAccount &&
                        getOrchardBalance().value >= MIGRATION_RESIDUAL_MIN_ZATOSHI
                // The background chain and any leftover notification are already cancelled in
                // init{} (as soon as this screen was shown, not deferred until now) — a subsequent
                // Keystone round re-arms a fresh chain at its own commit either way.
                if (!moreRoundsNeeded) {
                    // Marks the *banner's* seen-flag too, not a separate one — a user who's already
                    // been shown (and dismissed) this dedicated celebration screen doesn't also need
                    // the home banner nagging them afterwards; they're the same acknowledgment.
                    hasSeenMigrationCompleteStorageProvider.store(true)
                }
            } finally {
                // Guaranteed regardless of the above outcome (or an exception partway through it) —
                // navigation away from this screen must never be silently skipped.
                navigationRouter.backToRoot()
            }
        }
    }

    // "Lock balance" locks the residual Orchard balance directly (real lock in Rust —
    // MigrationSdk.lockRemainingOrchardBalance → lockRemainingOrchardBalanceNative), then flips the
    // persisted flag that re-renders this screen into its "Orchard balance locked" state. No
    // navigation: the user stays on this screen and confirms the result inline.
    private fun onLockBalance() =
        lockLce.execute {
            lockOrchardBalance()
        }

    // The "?" in the top bar opens the lock explainer purely as information about what locking does.
    private fun onHelp() = navigationRouter.forward(MigrationLockExplainerArgs)

    // Mirrors MigrationReviewVM.confirmImmediate() — the canonical reference implementation for
    // sweeping a residual balance via the IMMEDIATE-mode send-max Proposal. Unlike Review, there's
    // no separate propose-then-confirm split here: propose and submit both happen in this single
    // user-triggered action, since this screen never shows a review step of its own for it.
    private fun onMigrateAnyway() =
        migrateAnywayLce.execute {
            val grant = appAccess?.capture() ?: return@execute
            val writer = migrationWrites ?: return@execute
            val owner = writer.captureSelected() ?: return@execute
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
            val sdk = getOrchardMigrationSdk()
            val amount = getOrchardBalance()
            val proposal = sdk.proposeImmediateMigration()
            if (stillApproved()) {
                val pending = MigrateAnywayProposal(proposal, amount, owner, stillApproved)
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
        val spendingKey = zashiSpendingKeyDataSource.getZashiSpendingKey()
        val admit = { check(reviewed.permits()) { "The migration wallet changed." } }
        val result = withContext(NonCancellable) {
            proposalDataSource.submitApprovedTransaction(
                ApprovedSdkPayment.Software(reviewed.proposal, spendingKey),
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
