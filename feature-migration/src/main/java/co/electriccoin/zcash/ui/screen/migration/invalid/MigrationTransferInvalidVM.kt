package co.electriccoin.zcash.ui.screen.migration.invalid

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.navigateFromVisit
import cash.z.ecc.android.sdk.AttentionReason
import cash.z.ecc.android.sdk.MigrationRestartOutcome
import cash.z.ecc.android.sdk.MigrationState
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.exitOnLoadFailure
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.migration.MigrationAttentionKind
import co.electriccoin.zcash.ui.common.model.migration.affectedTransferIndices
import co.electriccoin.zcash.ui.common.model.migration.toMigrationRangeText
import co.electriccoin.zcash.ui.common.model.migration.toUiKind
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.common.usecase.matchesReviewedPlan
import co.electriccoin.zcash.ui.screen.migration.setup.MigrationSetupArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.design.R as DesignR
import kotlin.time.Clock

class MigrationTransferInvalidVM(
    private val entryId: String,
    private val chooseTransport: GetMigrationPrivacyOrReviewDestinationUseCase,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val writes: MigrationWalletWrites,
    private val getMigrationSnapshot: GetMigrationSnapshotUseCase,
    private val restartMigrationScheduleRepository: RestartMigrationScheduleRepository,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
) : ViewModel() {
    private val loadLce = mutableLce<Unit>()
    private val restartLce = mutableLce<Unit>()
    private class Replanned(val owner: MigrationWriteOwner, val id: String)
    private var awaitingTransport: Replanned? = null

    private data class RecoveryInfo(
        val owner: MigrationWriteOwner,
        val reason: AttentionReason,
        val snapshot: LiveMigrationSnapshot,
        val affected: List<Int>,
    )

    private val original = writes.captureSelected()
    private val recoveryInfo = MutableStateFlow<RecoveryInfo?>(null)
    private val retired = MutableStateFlow(false)
    private val currentPlan = (original?.let { writes.observeCurrent(it) } ?: flowOf(false))
        .combine(retired) { current, expired -> current && !expired }

    init {
        loadLce.execute {
            val owner = checkNotNull(original)
            checkNotNull(writes.currentAccount(owner))
            val sdk = checkNotNull(getOrchardMigrationSdk(owner.accountKey))
            val state = sdk.getMigrationStateUnreconciled()
            val reason = checkNotNull((state as? MigrationState.RequiresAttention)?.reason)
            val snapshot = checkNotNull(getMigrationSnapshot(owner.accountKey))
            val affected = reason.affectedTransferIndices(snapshot, Clock.System.now())
            check(snapshot.totalCount > 0 && writes.currentAccount(owner) != null)
            when (reason) {
                is AttentionReason.InvalidTransfer ->
                    check(affected.isNotEmpty() || snapshot.preparations.any { it.id == reason.transferId })
                AttentionReason.SyncRequiredBeforeNext -> error("Migration sync required")
                AttentionReason.TransferExpired -> Unit // SDK failure can lack a specific transfer.
            }
            recoveryInfo.value = RecoveryInfo(owner, reason, snapshot, affected)
        }
    }

    val state: StateFlow<LceState<MigrationTransferInvalidState>> =
        recoveryInfo
            .map { info -> info?.let(::buildState) }
            .withLce(groupLce(loadLce, restartLce)) { error ->
                errorStateMapper.mapToState(error.exitOnLoadFailure(loadLce, ::onBack))
            }
            .combine(currentPlan) { screen, current ->
                if (current) screen else changedPlan()
            }
            .stateIn(this)

    private fun changedPlan(): LceState<MigrationTransferInvalidState> {
        val error = LceContent.Error(IllegalStateException("Migration changed"), ::onBack, ::onBack)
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

    private fun buildState(info: RecoveryInfo): MigrationTransferInvalidState {
        return MigrationTransferInvalidState(
            kind = if (info.affected.isEmpty()) MigrationAttentionKind.PLAN_UPDATE else info.reason.toUiKind(),
            completedCount = info.snapshot.completedCount,
            totalCount = info.snapshot.totalCount,
            remainingCount = info.affected.size,
            invalidRange = info.affected.toMigrationRangeText()?.let { stringRes(it) },
            onContinue = { restartLce.guardLoading { onContinue(info) } },
            onBack = ::onBack,
        )
    }

    private fun onContinue(info: RecoveryInfo) =
        restartLce.execute {
            val visit = navigationRouter.origins?.captureVisit(entryId) ?: return@execute
            val owner = info.owner
            val active = { visit.isCurrent() && writes.currentAccount(owner) != null }
            if (retired.value || info !== recoveryInfo.value) return@execute
            // The SDK has already replaced the failed plan. Retry only its route lookup.
            if (awaitingTransport?.owner == owner) return@execute openReplannedSchedule(owner, active)
            val outcome = restart(info, active)
            if (!active() || retired.value) return@execute
            checkNotNull(outcome) { "Could not verify the migration account" }
            // Review the replacement returned by the SDK before signing.
            when (outcome) {
                is MigrationRestartOutcome.Replanned -> openReplannedSchedule(owner, active)

                is MigrationRestartOutcome.CancelledUntilNetworkUpgrade -> {
                    navigationRouter.navigateFromVisit(entryId, active) {
                        NavigationCommand.Replace(listOf(MigrationSetupArgs))
                    }
                }
            }
        }

    private suspend fun restart(info: RecoveryInfo, active: () -> Boolean): MigrationRestartOutcome? =
        writes.mutate(info.owner, prepare = { sdk ->
            val reason = (sdk.getMigrationStateUnreconciled() as? MigrationState.RequiresAttention)?.reason
            val matches = reason == info.reason && sdk.matchesReviewedPlan(info.snapshot)
            if (!matches) retired.value = true
            Unit.takeIf { matches }
        }) { sdk, _ ->
            if (!active()) throw kotlinx.coroutines.CancellationException("Left migration recovery")
            val restarted = sdk.restartCurrentMigrationStep()
            if (restarted is MigrationRestartOutcome.Replanned && writes.currentAccount(info.owner) != null) {
                val id = restartMigrationScheduleRepository.set(info.owner.accountKey, restarted.schedule)
                awaitingTransport = Replanned(info.owner, id)
            }
            restarted
        }

    private suspend fun openReplannedSchedule(owner: MigrationWriteOwner, active: () -> Boolean) {
        val plan = awaitingTransport ?: return
        if (plan.owner != owner || !active()) return
        val next = chooseTransport(MigrationMode.AUTOMATIC, owner.accountKey, plan.id)
        navigationRouter.navigateFromVisit(entryId, { awaitingTransport === plan && active() }) {
            NavigationCommand.Replace(listOf(next))
        }
    }

    private fun onBack() = navigationRouter.navigateFromVisit(entryId, { true }) { NavigationCommand.Back }
}
