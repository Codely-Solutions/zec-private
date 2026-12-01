package co.electriccoin.zcash.ui.screen.migration.restart

import androidx.lifecycle.ViewModel
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.component.WalletConfirmation
import co.electriccoin.zcash.ui.common.component.destructive
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.RestartMigrationUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import co.electriccoin.zcash.ui.design.R as DesignR

/**
 * The user-facing "Restart Migration" flow: shows the current migrated/remaining summary loaded
 * from the engine (mirroring [co.electriccoin.zcash.ui.screen.migration.invalid.MigrationTransferInvalidVM]
 * and [co.electriccoin.zcash.ui.screen.migration.setup.MigrationSetupVM]'s summary-loading shape),
 * then gates the actual [RestartMigrationUseCase] behind a destructive confirmation sheet since it
 * discards the in-flight plan.
 */
class MigrationRestartVM(
    private val args: MigrationRestartArgs,
    private val restartMigration: RestartMigrationUseCase,
    private val getMigrationSnapshot: GetMigrationSnapshotUseCase,
    private val getOrchardBalance: GetOrchardBalanceUseCase,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    appAccess: AppAccessSession,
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
    )

    private val loadLce = mutableLce<Unit>()
    private val restartLce = mutableLce<Unit>().also { it.retireErrorsWhen(appAccess.grantChanges()) }
    private val summaryFlow = MutableStateFlow<Summary?>(null)
    private val confirmation = WalletConfirmation(appAccess)

    init {
        loadLce.execute {
            val uuid = getSelectedWalletAccount().sdkAccount.accountUuid
            val owner = uuid.toStorageKeyId()
            check(args.accountKeyId == null || args.accountKeyId == owner) {
                "The migration restart belongs to a different account"
            }
            val snapshot = getMigrationSnapshot(owner)
            summaryFlow.value =
                Summary(
                    owner = owner,
                    completed = snapshot?.completedCount ?: 0,
                    total = snapshot?.totalCount ?: 0,
                    remaining = getOrchardBalance(uuid),
                )
        }
    }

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
        if (restartLce.state.value.loading) return
        confirmation.show(
            onConfirmed = { permits -> onConfirmRestart(summary.owner, permits) },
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

    private fun onConfirmRestart(owner: String, permits: () -> Boolean) {
        if (restartLce.state.value.loading) return
        restartLce.execute(permitsRetry = permits) {
            if (!permits()) return@execute
            check(getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId() == owner) {
                "The migration restart belongs to a different account"
            }
            if (restartMigration(owner, permits)) {
                navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.Back }
            }
        }
    }
}
