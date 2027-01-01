package co.electriccoin.zcash.ui.screen.migration.restart

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.component.destructive
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.exitOnLoadFailure
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.RestartMigrationUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.navigateFromVisit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import co.electriccoin.zcash.ui.design.R as DesignR

class MigrationRestartVM(
    private val restartMigration: RestartMigrationUseCase,
    private val getMigrationSnapshot: GetMigrationSnapshotUseCase,
    private val getOrchardBalance: GetOrchardBalanceUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val writes: MigrationWalletWrites,
    private val access: AppAccessSession,
    private val entryId: String,
) : ViewModel() {
    private val owner = writes.captureSelected()
    private enum class Phase { REVIEW, EXPIRED, CANCELLED }

    private val phase = MutableStateFlow(Phase.REVIEW)
    @Volatile private var visit = Any()

    private data class Summary(
        val plan: LiveMigrationSnapshot,
        val remaining: Zatoshi,
    )

    private val loadLce = mutableLce<Unit>()
    private val restartLce = mutableLce<Unit>()
    private val summaryFlow = MutableStateFlow<Summary?>(null)
    private val confirmationDialogFlow = MutableStateFlow<ZashiConfirmationState?>(null)

    init {
        loadLce.execute {
            val key = owner?.accountKey ?: return@execute
            val plan = getMigrationSnapshot(key)
            if (plan == null) {
                phase.value = Phase.EXPIRED
            } else {
                summaryFlow.value = Summary(plan, getOrchardBalance())
            }
        }
    }

    val state: StateFlow<LceState<MigrationRestartState>> =
        combine(summaryFlow, confirmationDialogFlow) { summary, dialog ->
            summary?.let { createState(it, dialog) }
        }.withLce(groupLce(loadLce, restartLce)) { error ->
            errorStateMapper.mapToState(error.exitOnLoadFailure(loadLce, ::leave))
        }
            .combine(owner?.let { writes.observeCurrent(it) } ?: flowOf(false)) { screen, current ->
                if (current && isCurrent()) screen else expiredState()
            }.combine(phase) { screen, status ->
                when (status) {
                    Phase.REVIEW -> screen
                    Phase.EXPIRED -> expiredState()
                    Phase.CANCELLED -> cancelledState()
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), LceState(null))

    private fun isCurrent() = owner != null && writes.currentAccount(owner) != null

    private fun leave() = navigationRouter.navigateFromVisit(entryId, { true }) { NavigationCommand.Back }

    private fun cancelledState() = LceState(
        MigrationRestartState(
            onBack = ::leave,
            body = stringRes(DesignR.string.restartMigration_cancelled),
            summary = null,
            nextButton = ButtonState(text = stringRes(DesignR.string.migration_status_done), onClick = ::leave),
            confirmationDialog = null,
        )
    )

    private fun expiredState(): LceState<MigrationRestartState> {
        val error = LceContent.Error(IllegalStateException("Migration changed"), ::leave, ::leave)
        return LceState(
            content = null,
            isLoading = false,
            error = errorStateMapper.mapToState(
                error,
                message = stringRes(DesignR.string.restartMigration_expired),
                primaryText = stringRes(DesignR.string.general_back),
            ),
        )
    }

    private fun createState(
        summary: Summary,
        dialog: ZashiConfirmationState?,
    ) = MigrationRestartState(
        onBack = ::leave,
        body = stringRes(DesignR.string.restartMigration_body),
        summary = RestartSummary(
            migratedLabel = stringRes(DesignR.string.restartMigration_summaryMigratedLabel),
            migratedValue =
                stringRes(
                    DesignR.string.restartMigration_summaryMigratedValue,
                    summary.plan.completedCount,
                    summary.plan.totalCount,
                ),
            remainingLabel = stringRes(DesignR.string.restartMigration_summaryRemainingLabel),
            remainingValue = stringRes(summary.remaining),
            warning = stringRes(DesignR.string.restartMigration_warning),
            support = stringRes(DesignR.string.restartMigration_support),
        ),
        nextButton =
            ButtonState(
                text = stringRes(DesignR.string.restartMigration_next),
                onClick = { onNextClicked(summary) },
            ),
        confirmationDialog = dialog,
    )

    private fun onNextClicked(summary: Summary) {
        val original = owner?.takeIf { phase.value == Phase.REVIEW && isCurrent() } ?: return
        val grant = access.capture() ?: return
        val currentVisit = visit
        val active = { grant() && visit === currentVisit && isCurrent() }
        val permits = { active() && phase.value == Phase.REVIEW }
        lateinit var dialog: ZashiConfirmationState
        dialog =
            ZashiConfirmationState.destructive(
                title = stringRes(DesignR.string.restartMigration_confirmTitle),
                message =
                    stringRes(
                        DesignR.string.restartMigration_confirmMessage,
                        stringRes(summary.remaining),
                        summary.plan.completedCount,
                    ),
                primaryText = stringRes(DesignR.string.restartMigration_confirmPrimary),
                onPrimary = {
                    if (confirmationDialogFlow.compareAndSet(dialog, null) && permits()) {
                        restartLce.execute {
                            if (restartMigration.restartReviewed(original, summary.plan, permits)) {
                                phase.value = Phase.CANCELLED
                                summaryFlow.value = null
                                if (active()) {
                                    navigationRouter.navigateFromVisit(entryId, active) { NavigationCommand.Back }
                                }
                            } else if (permits()) {
                                phase.value = Phase.EXPIRED
                            }
                        }
                    }
                },
                onBack = { confirmationDialogFlow.compareAndSet(dialog, null) },
            )
        confirmationDialogFlow.value = dialog
    }

    internal fun endVisit() {
        visit = Any()
        confirmationDialogFlow.value = null
    }
}
