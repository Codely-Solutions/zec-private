package co.electriccoin.zcash.ui.screen.migration.restart

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.retainsVisit
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.walletScreenActionChanges
import co.electriccoin.zcash.ui.common.component.WalletConfirmation
import co.electriccoin.zcash.ui.common.component.destructive
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.RestartMigrationUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.design.R as DesignR

/**
 * The user-facing "Restart Migration" flow: shows the current migrated/remaining summary loaded
 * from the engine (mirroring [co.electriccoin.zcash.ui.screen.migration.invalid.MigrationTransferInvalidVM]
 * and [co.electriccoin.zcash.ui.screen.migration.setup.MigrationSetupVM]'s summary-loading shape),
 * then gates the actual [RestartMigrationUseCase] behind a destructive confirmation sheet since it
 * discards the in-flight plan.
 */
class MigrationRestartVM(
    args: MigrationRestartArgs,
    private val restartMigration: RestartMigrationUseCase,
    private val getMigrationSnapshot: GetMigrationSnapshotUseCase,
    private val getOrchardBalance: GetOrchardBalanceUseCase,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val appAccess: AppAccessSession,
    private val walletWriteAccess: WalletWriteAccess,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }
    private data class Summary(
        val owner: String,
        val completed: Int,
        val total: Int,
        val remaining: Zatoshi,
        val reviewedRows: List<MigrationTransferState>?,
    )

    private val loadLce = mutableLce<Unit>()
    private val restartLce = mutableLce<Unit>().also { it.retireErrorsWhen(appAccess.grantChanges()) }
    private val summaryFlow = MutableStateFlow<Summary?>(null)
    private val confirmation = WalletConfirmation(appAccess)
    private val wallet = walletWriteAccess.token()
    private var summaryOwner = args.accountKeyId
    private var activeLoad: Any? = null
    private var canRepeatLoad: (() -> Boolean)? = null
    private val abandonedLoad = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    init {
        if (sourceEntryId == null) {
            loadSummary()
        } else {
            viewModelScope.launch {
                merge(
                    navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess),
                    getSelectedWalletAccount.observe().map { Unit },
                    abandonedLoad,
                ).collect {
                    if (summaryFlow.value == null && canRepeatLoad?.invoke() != true) {
                        activeLoad = null
                        loadLce.cancel()
                        if (ownsSummaryAccount()) loadSummary()
                    }
                }
            }
        }
    }

    private fun loadSummary() {
        val ownsVisit = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess) ?: return
        summaryOwner = summaryOwner ?: selectedOwner()
        val load = Any()
        activeLoad = load
        val currentWallet = { ownsVisit() && walletWriteAccess.permits(wallet) }
        val canRead = { activeLoad === load && currentWallet() && ownsSummaryAccount() }
        canRepeatLoad = canRead
        loadLce.execute(permitsRetry = canRead) {
            if (!canRead()) return@execute
            summaryFlow.value = null
            val uuid = getSelectedWalletAccount().sdkAccount.accountUuid
            val selected = uuid.toStorageKeyId()
            check(summaryOwner == null || summaryOwner == selected) {
                "The migration restart belongs to a different account"
            }
            summaryOwner = selected
            if (!canPublishLoad(load, canRead)) return@execute
            val review = getMigrationSnapshot.review(selected)
            if (!canPublishLoad(load, canRead)) return@execute
            val remaining = getOrchardBalance(uuid)
            if (!canPublishLoad(load, canRead)) return@execute
            summaryFlow.value =
                Summary(
                    owner = selected,
                    completed = review?.snapshot?.completedCount ?: 0,
                    total = review?.snapshot?.totalCount ?: 0,
                    remaining = remaining,
                    reviewedRows = review?.rows,
                )
        }
    }

    private fun canPublishLoad(load: Any, canRead: () -> Boolean): Boolean {
        if (canRead()) return true
        if (activeLoad === load) {
            activeLoad = null
            abandonedLoad.tryEmit(Unit)
        }
        return false
    }

    private fun selectedOwner() =
        getSelectedWalletAccount.current()?.sdkAccount?.accountUuid?.toStorageKeyId()

    private fun ownsSummaryAccount() = summaryOwner == null || selectedOwner() == summaryOwner

    val state: StateFlow<LceState<MigrationRestartState>> =
        combine(summaryFlow, confirmation.state, restartLce.state) { summary, dialog, restart ->
            summary?.let { createState(it, dialog, restart.loading) }
        }.withLce(groupLce(loadLce, restartLce), errorStateMapper::mapToState)
            .stateIn(this)

    private fun createState(
        summary: Summary,
        dialog: ZashiConfirmationState?,
        isRestarting: Boolean,
    ) = MigrationRestartState(
        onBack = { navigationRouter.backFrom(sourceEntryId) },
        body = stringRes(DesignR.string.restartMigration_body),
        migratedLabel = stringRes(DesignR.string.restartMigration_summaryMigratedLabel),
        migratedValue =
            stringRes(DesignR.string.restartMigration_summaryMigratedValue, summary.completed, summary.total),
        remainingLabel = stringRes(DesignR.string.restartMigration_summaryRemainingLabel),
        remainingValue = stringRes(summary.remaining),
        warning = stringRes(DesignR.string.restartMigration_warning),
        support = stringRes(DesignR.string.restartMigration_support),
        nextButton =
            ButtonState(
                text = stringRes(DesignR.string.restartMigration_next),
                isEnabled = !isRestarting,
                isLoading = isRestarting,
                onClick = { onNextClicked(summary) },
            ),
        confirmationDialog = dialog,
    )

    private fun onNextClicked(summary: Summary) {
        if (!walletWriteAccess.permits(wallet)) return
        if (restartLce.state.value.loading || summaryFlow.value !== summary ||
            !navigationRouter.isForegroundAtEntry(sourceEntryId)
        ) return
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        confirmation.show(
            onConfirmed = { permits ->
                onConfirmRestart(summary, origin, permits)
            },
        ) { confirm, dismiss ->
            ZashiConfirmationState.destructive(
                title = stringRes(DesignR.string.restartMigration_confirmTitle),
                message =
                    stringRes(
                        DesignR.string.restartMigration_confirmMessage,
                        stringRes(summary.remaining),
                        summary.completed,
                    ),
                primaryText = stringRes(DesignR.string.restartMigration_confirmPrimary),
                onPrimary = confirm,
                onBack = dismiss,
            )
        }
    }

    private fun onConfirmRestart(
        summary: Summary,
        origin: ActiveNavigationEntry?,
        permits: () -> Boolean,
    ) {
        val owner = summary.owner
        val stillAuthorized = {
            permits() && walletWriteAccess.permits(wallet) && summaryFlow.value === summary &&
                selectedOwner() == owner
        }
        val canEnter = {
            stillAuthorized() && navigationRouter.isAtActivation(origin, continuousForeground = true)
        }
        val canDeliver = { stillAuthorized() && origin?.let(navigationRouter::retainsVisit) != false }
        if (restartLce.state.value.loading) return
        val attempt = RestartMigrationUseCase.Attempt()
        restartLce.execute(permitsRetry = canEnter) {
            if (!canEnter()) return@execute
            if (restartMigration.restartReviewed(owner, summary.reviewedRows, attempt, canEnter)) {
                navigationRouter.stageResultFrom(sourceEntryId, canDeliver) { NavigationCommand.Back }
            } else if (canEnter()) {
                loadSummary()
            }
        }
    }
}
