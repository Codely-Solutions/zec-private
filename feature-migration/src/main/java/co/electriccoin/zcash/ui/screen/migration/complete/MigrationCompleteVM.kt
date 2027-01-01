package co.electriccoin.zcash.ui.screen.migration.complete

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.exitOnLoadFailure
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.common.model.migration.MIGRATION_RESIDUAL_MIN_ZATOSHI
import co.electriccoin.zcash.ui.common.model.migration.formatMigrationDuration
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.requireSpendable
import co.electriccoin.zcash.ui.common.model.LceContent
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.provider.HasLockedOrchardDustStorageProvider
import co.electriccoin.zcash.ui.common.provider.HasSeenMigrationCompleteStorageProvider
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetIronwoodBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.work.MigrationScheduler
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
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
    private val destination: GetMigrationPrivacyOrReviewDestinationUseCase,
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

    private val origin = migrationWrites?.captureSelected()?.takeIf { it.accountKey == args.accountKey }

    private fun stillSelected() = origin != null && migrationWrites?.currentAccount(origin) != null

    private val loadLce = mutableLce<Summary>()
    private val reviewLce = mutableLce<Unit>()

    init {
        loadLce.execute {
            val owner = checkNotNull(origin) { "Migration account is unavailable" }
            check(stillSelected())
            // Residue can exist without a campaign. Use live pool balances for this variant.
            val result = if (args.isResidueOnly) {
                Summary(
                    totalTransferred = getIronwoodBalance().value,
                    totalCount = 0,
                    firstAt = 0L,
                    lastAt = 0L,
                    dustZatoshi = getOrchardBalance().value,
                )
            } else {
                // Completed campaigns use persisted totals, even after the schedule is cleared.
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
            origin?.let { hasLockedOrchardDustStorageProvider.observe(it.accountKey) } ?: flowOf(false),
            reviewLce.state,
        ) { lce, isLocked, review ->
            lce.success?.let { summary ->
                createState(summary, isLocked, review.loading)
            }
        }.withLce(groupLce(loadLce, reviewLce)) { error ->
            errorStateMapper.mapToState(error.exitOnLoadFailure(loadLce) {
                navigationRouter.navigateFromVisit(entryId, { true }) { NavigationCommand.BackToRoot }
            })
        }
            .combine(origin?.let { migrationWrites?.observeCurrent(it) } ?: flowOf(false)) { screen, current ->
                if (current && stillSelected()) screen else expiredSummary()
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), LceState(null))

    private fun expiredSummary(): LceState<MigrationCompleteState> {
        val leave = { navigationRouter.navigateFromVisit(entryId, { true }) { NavigationCommand.BackToRoot } }
        val error = LceContent.Error(IllegalStateException("Migration account changed"), leave, leave)
        return LceState(
            content = null,
            isLoading = false,
            error = errorStateMapper.mapToState(
                error,
                message = stringRes(DesignR.string.migrationComplete_expired),
                primaryText = stringRes(DesignR.string.migrationReview_home),
            ),
        )
    }

    private fun createState(
        summary: Summary,
        isLocked: Boolean,
        isOpeningReview: Boolean,
    ): MigrationCompleteState =
        MigrationCompleteState(
            totalTransferred = stringRes(Zatoshi(summary.totalTransferred)),
            remainingDust = if (summary.dustZatoshi > 0L) stringRes(Zatoshi(summary.dustZatoshi)) else null,
            hasLockRecord = isLocked,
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
            isOpeningReview = isOpeningReview,
            isResidueOnly = args.isResidueOnly,
            onDone = ::onDone,
            onReviewRemainder = { reviewLce.guardLoading(::onReviewRemainder) },
        )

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

    // Reuse the immediate privacy and fee review. Only the reviewed proposal can reach signing.
    private fun onReviewRemainder() =
        reviewLce.execute {
            val grant = appAccess?.capture() ?: return@execute
            val writer = migrationWrites ?: return@execute
            val owner = origin ?: return@execute
            val account = writer.currentAccount(owner) ?: return@execute
            if (account is LedgerAccount) throw AccountOperationUnsupportedException.ledger()
            account.requireSpendable()
            val permit = writer.capturePermit(owner) ?: return@execute
            val route = destination(MigrationMode.IMMEDIATE, owner.accountKey)
            navigationRouter.navigateFromVisit(entryId, { grant() && permit() }) {
                NavigationCommand.Forward(listOf(route))
            }
        }
}
