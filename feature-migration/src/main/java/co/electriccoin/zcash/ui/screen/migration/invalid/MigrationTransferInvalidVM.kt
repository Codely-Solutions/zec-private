package co.electriccoin.zcash.ui.screen.migration.invalid

import androidx.lifecycle.ViewModel
import cash.z.ecc.android.sdk.AttentionReason
import cash.z.ecc.android.sdk.MigrationRestartOutcome
import cash.z.ecc.android.sdk.MigrationState
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.migration.affectedTransferIndices
import co.electriccoin.zcash.ui.common.model.migration.toMigrationRangeText
import co.electriccoin.zcash.ui.common.model.migration.toUiKind
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.ReviewedMigrationSchedule
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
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
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val recoveryId = UUID.randomUUID().toString()

    override fun onCleared() {
        restartMigrationScheduleRepository.clear(args.accountKeyId, recoveryId)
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
        val snapshot: LiveMigrationSnapshot?
    )

    private val recoveryInfo = MutableStateFlow<RecoveryInfo?>(null)

    init {
        load()
    }

    fun load() {
        loadLce.execute {
            val owner = args.accountKeyId
            if (restartMigrationScheduleRepository.find(owner, recoveryId) != null) return@execute
            recoveryInfo.value = null
            if (selectedOwner() == owner) {
                val state = getOrchardMigrationSdk(owner)?.getMigrationStateUnreconciled()
                if (state is MigrationState.RequiresAttention) {
                    recoveryInfo.value = RecoveryInfo(state.reason, getMigrationSnapshot(owner))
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
        val snapshot = info.snapshot
        val completed = snapshot?.completedCount ?: 0
        val total = snapshot?.totalCount ?: 0
        val reason = info.reason
        val kind = reason.toUiKind()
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
            kind = kind,
            completedCount = completed,
            totalCount = total,
            remainingCount = affectedIndices.size.takeIf { it > 0 } ?: (total - completed),
            invalidRange = stringRes(rangeText),
            onContinue = { onContinue(info) },
            onBack = ::onBack,
        )
    }

    private fun onContinue(info: RecoveryInfo) =
        restartLce.execute {
            val owner = args.accountKeyId
            if (restartMigrationScheduleRepository.find(owner, recoveryId) != null) {
                continueReplan(owner)
                return@execute
            }
            val outcome = migrationDriveOnce.withExclusiveAccess(owner) {
                requireCurrentOwner(owner)
                val sdk = checkNotNull(getOrchardMigrationSdk.fromHydratedAccounts(owner)) {
                    "Migration account is unavailable"
                }
                val state = sdk.getMigrationStateUnreconciled()
                requireCurrentOwner(owner)
                if (state is MigrationState.RequiresAttention && state.reason == info.reason) {
                    currentCoroutineContext().ensureActive()
                    withContext(NonCancellable) {
                        requireCurrentOwner(owner)
                        val restarted = sdk.restartCurrentMigrationStep()
                        migrationDriveOnce.recordRetiredPlan(owner)
                        if (restarted is MigrationRestartOutcome.Replanned) {
                            val reviewed = ReviewedMigrationSchedule(restarted.schedule)
                            restartMigrationScheduleRepository.set(owner, recoveryId, reviewed)
                        }
                        restarted
                    }
                } else {
                    null
                }
            }
            if (outcome == null) {
                recoveryInfo.value = null
                return@execute
            }
            // restartCurrentMigrationStep()'s own doc requires its returned schedule to go through the
            // normal user confirmation flow rather than being discarded — hand it to MigrationReviewVM
            // instead of letting it independently re-propose (see RestartMigrationScheduleRepository's
            // doc for why this is a separate slot from the Keystone sign/scan hand-off).
            when (outcome) {
                is MigrationRestartOutcome.Replanned -> continueReplan(owner)

                is MigrationRestartOutcome.CancelledUntilNetworkUpgrade -> {
                    navigationRouter.stageResultFrom(sourceEntryId) {
                        NavigationCommand.Replace(listOf(MigrationSetupArgs()))
                    }
                }
            }
        }

    private suspend fun continueReplan(owner: String) {
        val destination = chooseTransport(MigrationMode.AUTOMATIC, expectedOwner = owner, recoveryId = recoveryId)
        check(selectedOwner() == owner) { "The migration recovery belongs to a different account" }
        navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.Forward(listOf(destination)) }
    }

    private suspend fun selectedOwner() = getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()

    private fun requireCurrentOwner(owner: String) {
        val current = getSelectedWalletAccount.current()?.sdkAccount?.accountUuid?.toStorageKeyId()
        check(current == owner && migrationDriveOnce.permitsForeground(owner)) {
            "The migration recovery is no longer current"
        }
    }

    fun onBack() = navigationRouter.backFrom(sourceEntryId)
}
