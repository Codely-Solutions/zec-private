package co.electriccoin.zcash.ui.screen.migration.invalid

import androidx.lifecycle.ViewModel
import cash.z.ecc.android.sdk.AttentionReason
import cash.z.ecc.android.sdk.MigrationRestartOutcome
import cash.z.ecc.android.sdk.MigrationState
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.migration.MigrationAttentionKind
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.migration.affectedTransferIndices
import co.electriccoin.zcash.ui.common.model.migration.toMigrationRangeText
import co.electriccoin.zcash.ui.common.model.migration.toUiKind
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.ReviewedMigrationSchedule
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationPlanReview
import co.electriccoin.zcash.ui.common.usecase.MigrationReplanAccess
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.setup.MigrationSetupArgs
import co.electriccoin.zcash.work.MigrationDriveOnce
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import java.util.UUID
import kotlin.time.Clock

class MigrationTransferInvalidVM(
    private val args: MigrationTransferInvalidArgs,
    private val migrationDriveOnce: MigrationDriveOnce,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val getMigrationSnapshot: GetMigrationSnapshotUseCase,
    private val restartMigrationScheduleRepository: RestartMigrationScheduleRepository,
    private val chooseTransport: GetMigrationPrivacyOrReviewDestinationUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val appAccess: AppAccessSession,
    private val walletWriteAccess: WalletWriteAccess,
    private val replanAccess: MigrationReplanAccess,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val recoveryId = UUID.randomUUID().toString()
    private val handoff = Any()
    private var disposed = false
    private var pendingRetirement: PendingRetirement? = null

    private data class PendingRetirement(val walletToken: Long, val outcome: MigrationRestartOutcome)

    override fun onCleared() {
        synchronized(handoff) {
            disposed = true
            pendingRetirement = null
            restartMigrationScheduleRepository.clear(args.accountKeyId, recoveryId)
        }
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }
    private val loadLce = mutableLce<Unit>()
    private val restartLce = mutableLce<Unit>()

    // Populated once at load from the SDK's actual MigrationState.RequiresAttention.reason — the
    // real distinction between spec §6.2 (InvalidTransfer) and §6.3 (TransferExpired), replacing
    // the old hasInvalidTransfers()-only boolean that could never tell the two apart. The live
    // snapshot is read alongside it (same load pass) so affectedTransferIndices() correlates by
    // the transfer's stable engine id.
    private data class RecoveryInfo(
        val reason: AttentionReason,
        val kind: MigrationAttentionKind,
        val review: MigrationPlanReview?
    )

    private val recoveryInfo = MutableStateFlow<RecoveryInfo?>(null)

    init {
        load()
    }

    fun load() {
        val origin = navigationRouter.activeEntry.value?.takeIf { it.id == sourceEntryId }
        val grant = appAccess.captureCurrentGrant()
        val wallet = walletWriteAccess.token()
        val canRouteFromLoad = {
            (sourceEntryId == null || origin != null) && grant() && walletWriteAccess.permits(wallet) &&
                navigationRouter.isAtActivation(origin)
        }
        loadLce.execute {
            val owner = args.accountKeyId
            if (restartMigrationScheduleRepository.find(owner, recoveryId) != null ||
                synchronized(handoff) { pendingRetirement?.walletToken == wallet }
            ) return@execute
            recoveryInfo.value = null
            if (selectedOwner() == owner) {
                val sdk = getOrchardMigrationSdk(owner) ?: return@execute
                when (val state = sdk.getMigrationStateUnreconciled()) {
                    is MigrationState.RequiresAttention -> {
                        val kind = state.reason.toUiKind() ?: return@execute
                        recoveryInfo.value = RecoveryInfo(state.reason, kind, getMigrationSnapshot.review(sdk))
                    }
                    MigrationState.ReadyToPropose -> {
                        val permitsReplan = migrationDriveOnce.finishRetiredPlanRecovery(owner, canRouteFromLoad) {
                            replanAccess.capture(owner)
                        } ?: return@execute
                        navigationRouter.stageResultFrom(sourceEntryId, permitsReplan) {
                            NavigationCommand.Replace(listOf(MigrationSetupArgs(owner)))
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    val state: StateFlow<LceState<MigrationTransferInvalidState>> =
        recoveryInfo
            .map { info -> info?.let(::buildState) }
            .withLce(groupLce(loadLce, restartLce), errorStateMapper::mapToState)
            .stateIn(this)

    private fun buildState(info: RecoveryInfo): MigrationTransferInvalidState {
        val snapshot = info.review?.snapshot
        val completed = snapshot?.completedCount ?: 0
        val total = snapshot?.totalCount ?: 0
        val reason = info.reason
        val affectedIndices =
            if (snapshot != null) {
                reason.affectedTransferIndices(snapshot, Clock.System.now())
            } else {
                emptyList()
            }
        // Falls back to the old "everything after the last completed transfer" guess only when the
        // real affected set couldn't be determined (reason not yet loaded) — never silently blank.
        val rangeText =
            affectedIndices.toMigrationRangeText() ?: run {
                val firstInvalid = completed + 1
                if (total > firstInvalid) "$firstInvalid–$total" else "$firstInvalid"
            }
        return MigrationTransferInvalidState(
            kind = info.kind,
            completedCount = completed,
            totalCount = total,
            remainingCount = affectedIndices.size.takeIf { it > 0 } ?: (total - completed),
            invalidRange = stringRes(rangeText),
            onContinue = { onContinue(info, affectedIndices) },
            onBack = ::onBack,
        )
    }

    private fun onContinue(info: RecoveryInfo, affectedIndices: List<Int>) {
        if (restartLce.state.value.loading) return
        if (recoveryInfo.value !== info || !navigationRouter.isForegroundAtEntry(sourceEntryId)) return
        val owner = args.accountKeyId
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        val grant = appAccess.captureCurrentGrant()
        val wallet = walletWriteAccess.token()
        val canDeliver = {
            grant() && walletWriteAccess.permits(wallet) && migrationDriveOnce.permitsForeground(owner) &&
                navigationRouter.isAtActivation(origin) && currentOwner == owner
        }
        val canEnter = {
            synchronized(handoff) { !disposed } && canDeliver() &&
                navigationRouter.isAtActivation(origin, continuousForeground = true)
        }
        restartLce.execute(permitsRetry = canEnter) {
            if (!canEnter()) return@execute
            if (restartMigrationScheduleRepository.find(owner, recoveryId) != null) {
                continueReplan(owner, canDeliver)
                return@execute
            }
            val outcome = restartReviewedStep(owner, info, affectedIndices, wallet, canEnter, canDeliver)
            showRestartResult(owner, outcome, canEnter, canDeliver)
        }
    }

    private suspend fun showRestartResult(
        owner: String,
        outcome: MigrationRestartOutcome?,
        canEnter: () -> Boolean,
        canDeliver: () -> Boolean,
    ) {
        when (outcome) {
            null -> {
                if (synchronized(handoff) { pendingRetirement?.walletToken == walletWriteAccess.token() }) return
                recoveryInfo.value = null
                if (canEnter()) load()
            }
            // The SDK's replacement schedule must pass the usual confirmation.
            is MigrationRestartOutcome.Replanned -> if (
                restartMigrationScheduleRepository.find(owner, recoveryId) != null
            ) {
                continueReplan(owner, canDeliver)
            }
            is MigrationRestartOutcome.CancelledUntilNetworkUpgrade -> {
                navigationRouter.stageResultFrom(sourceEntryId, canDeliver) {
                    NavigationCommand.Replace(listOf(MigrationSetupArgs()))
                }
            }
        }
    }

    private suspend fun restartReviewedStep(
        owner: String,
        info: RecoveryInfo,
        affectedIndices: List<Int>,
        walletToken: Long,
        canEnter: () -> Boolean,
        canDeliver: () -> Boolean,
    ): MigrationRestartOutcome? {
        val retired = synchronized(handoff) { pendingRetirement?.takeIf { it.walletToken == walletToken } }
        if (retired != null) {
            return migrationDriveOnce.withIdleDrive {
                if (!canEnter()) return@withIdleDrive null
                withContext(NonCancellable) { finishRetirement(owner, retired.outcome, canDeliver) }
            }
        }
        return migrationDriveOnce.withExclusiveAccess(owner) {
            if (!canEnter()) return@withExclusiveAccess null
            val sdk = getOrchardMigrationSdk.fromHydratedAccounts(owner) ?: return@withExclusiveAccess null
            val state = sdk.getMigrationStateUnreconciled()
            if (state !is MigrationState.RequiresAttention || state.reason != info.reason) {
                return@withExclusiveAccess null
            }
            val current = getMigrationSnapshot.review(sdk) ?: return@withExclusiveAccess null
            val currentAffected = state.reason.affectedTransferIndices(current.snapshot, Clock.System.now())
            if (current.rows != info.review?.rows || currentAffected != affectedIndices) {
                return@withExclusiveAccess null
            }
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                if (!canEnter()) return@withContext null
                MigrationDriveOnce.retireRecoveryPlan(owner)
                val restarted = sdk.restartCurrentMigrationStep()
                synchronized(handoff) {
                    if (!disposed && canDeliver()) pendingRetirement = PendingRetirement(walletToken, restarted)
                }
                finishRetirement(owner, restarted, canDeliver)
            }
        }
    }

    private suspend fun finishRetirement(
        owner: String,
        outcome: MigrationRestartOutcome,
        canDeliver: () -> Boolean,
    ): MigrationRestartOutcome {
        migrationDriveOnce.recordRetiredPlan(owner, requireDurableClear = true)
        synchronized(handoff) {
            pendingRetirement = null
            if (outcome is MigrationRestartOutcome.Replanned && !disposed && canDeliver()) {
                restartMigrationScheduleRepository.set(owner, recoveryId, ReviewedMigrationSchedule(outcome.schedule))
            }
        }
        return outcome
    }

    private suspend fun continueReplan(owner: String, permits: () -> Boolean) {
        if (!permits()) return
        val destination = chooseTransport(MigrationMode.AUTOMATIC, expectedOwner = owner, recoveryId = recoveryId)
        check(selectedOwner() == owner) { "The migration recovery belongs to a different account" }
        navigationRouter.stageResultFrom(sourceEntryId, permits) { NavigationCommand.Forward(listOf(destination)) }
    }

    private suspend fun selectedOwner() = getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()

    private val currentOwner get() = getSelectedWalletAccount.current()?.sdkAccount?.accountUuid?.toStorageKeyId()

    fun onBack() = navigationRouter.backFrom(sourceEntryId)
}

private suspend fun MigrationDriveOnce.finishRetiredPlanRecovery(
    owner: String,
    canRoute: () -> Boolean,
    captureReplan: suspend () -> (() -> Boolean)?,
): (() -> Boolean)? = withIdleDrive {
    if (!canRoute()) return@withIdleDrive null
    val permitsReplan = captureReplan() ?: return@withIdleDrive null
    val permits = { canRoute() && permitsReplan() }
    if (!permits()) return@withIdleDrive null
    recordRetiredPlan(owner, requireDurableClear = true)
    permits
}
