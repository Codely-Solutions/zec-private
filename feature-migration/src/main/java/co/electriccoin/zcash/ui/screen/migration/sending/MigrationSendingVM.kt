package co.electriccoin.zcash.ui.screen.migration.sending

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferAttemptOutcome
import cash.z.ecc.android.sdk.TransferResult
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.migration.migrationFailureMessage
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.repository.PendingMigrationTorFailureDecisionRepository
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.ScheduleNextMigrationWindowUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.complete.MigrationCompleteArgs
import co.electriccoin.zcash.ui.screen.migration.success.MigrationSuccessArgs
import co.electriccoin.zcash.ui.screen.migration.torfailure.MigrationTorFailureArgs
import co.electriccoin.zcash.work.MigrationDriveOnce
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import co.electriccoin.zcash.ui.design.R as DesignR

class MigrationSendingVM(
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val getMigrationSnapshot: co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase,
    private val scheduleNextMigrationWindow: ScheduleNextMigrationWindowUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val isMigrationTorEnabledStorageProvider: IsMigrationTorEnabledStorageProvider,
    private val pendingMigrationTorFailureDecisionRepository: PendingMigrationTorFailureDecisionRepository,
    private val pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider,
    private val migrationDriveOnce: MigrationDriveOnce,
    private val migrationWrites: MigrationWalletWrites,
) : ViewModel() {
    private val sendLce = mutableLce<Unit>()
    private val failure = MutableStateFlow<SendFailure?>(null)
    private var origin: MigrationWriteOwner? = null

    private sealed interface SendFailure {
        data class Engine(
            val result: TransferResult
        ) : SendFailure

        data object NotReady : SendFailure
    }

    private fun SendFailure.message(): StringResource =
        when (this) {
            is SendFailure.Engine -> migrationFailureMessage(result)
            SendFailure.NotReady -> stringRes(DesignR.string.migrationSending_notReady)
        }

    init {
        pendingMigrationTorFailureDecisionRepository.decision
            .filterNotNull()
            .onEach { useTor ->
                pendingMigrationTorFailureDecisionRepository.clear()
                submit(useTor)
            }.launchIn(viewModelScope)
        // If a Tor-failure decision is already sitting here at construction time (e.g. this VM was
        // recreated while one was pending), the collector above fires on its very first emission
        // and is the more specific, more recent user decision — calling send() here too would race
        // it via sendLce.execute()'s cancel-previous-job semantics (MutableLce.execute), silently
        // cancelling one of two legitimate send attempts. Only kick off the default send when there
        // is nothing pending for the collector to react to.
        if (pendingMigrationTorFailureDecisionRepository.decision.value == null) {
            send()
        }
    }

    val state: StateFlow<LceState<MigrationSendingState>> =
        combine(sendLce.state, failure) { _, f ->
            MigrationSendingState(
                failureSheet =
                    f?.let {
                        MigrationTransferFailureState(
                            message = it.message(),
                            onRetry = {
                                failure.value = null
                                send()
                            },
                            onDismiss = {
                                failure.value = null
                                navigationRouter.back()
                            },
                        )
                    },
                // The escape hatch stays disabled while a send is actively in flight (no failure
                // shown yet) — matches TransactionProgressVM.createSendingState()'s
                // onBack = { /* do nothing */ } while sending, wired to a real back action only once
                // there's a failure sheet the user might need to escape from.
                onBack =
                    if (f == null) {
                        {}
                    } else {
                        ::onBack
                    },
            )
        }.withLce(sendLce, errorStateMapper::mapToState)
            .stateIn(this)

    private fun send() = submit(null)

    private fun submit(torOverride: Boolean?) = sendLce.execute {
        val owner = origin ?: checkNotNull(migrationWrites.captureSelected()) { "Migration wallet is unavailable" }
        origin = owner
        if (migrationWrites.currentAccount(owner) != null) {
            sendOnce(owner, torOverride ?: isMigrationTorEnabledStorageProvider.get())
        }
    }

    fun onBack() = navigationRouter.back()

    private suspend fun sendOnce(owner: MigrationWriteOwner, useTor: Boolean) {
        val outcome = findReadyTransfer(owner, useTor)
        if (migrationWrites.currentAccount(owner) != null) {
            presentSendOutcome(owner, outcome)
        }
    }

    private suspend fun findReadyTransfer(owner: MigrationWriteOwner, useTor: Boolean): TransferAttemptOutcome? {
        val sdk = checkNotNull(getOrchardMigrationSdk.fromHydratedAccounts(owner.accountKey))
        // Let one foreground send hold the same drive lock as background proving and broadcast.
        for (attempt in 0 until SEND_MAX_ATTEMPTS) {
            if (attempt > 0) delay(SEND_RETRY_DELAY_MS)
            if (migrationWrites.currentAccount(owner) == null) break
            val attemptResult = migrationDriveOnce.withExclusiveAccess {
                LockedSendOutcome(sendReadinessLoop(sdk, owner, useTor))
            }
            if (attemptResult != null) return attemptResult.outcome
        }
        return null
    }

    private suspend fun presentSendOutcome(owner: MigrationWriteOwner, outcome: TransferAttemptOutcome?) {
        when (val result = (outcome as? TransferAttemptOutcome.Executed)?.result) {
            null -> {
                clearTorFailure(owner)
                failure.value = SendFailure.NotReady
            }
            is TransferResult.Success -> finishSuccessfulSend(owner, result)
            is TransferResult.NetworkError -> {
                if (result.isTorFailure) navigationRouter.forward(MigrationTorFailureArgs)
                else failure.value = SendFailure.Engine(result)
            }
            else -> failure.value = SendFailure.Engine(result)
        }
    }

    private suspend fun finishSuccessfulSend(owner: MigrationWriteOwner, result: TransferResult.Success) {
        clearTorFailure(owner)
        val canPresent = { migrationWrites.currentAccount(owner) != null }
        scheduleNextMigrationWindow.schedule(owner.accountKey, canPresent)
        if (!canPresent()) return
        // Snapshot counts include broadcasts. Only the engine can confirm settlement.
        val settled = runCatching {
            getMigrationSnapshot(owner.accountKey)?.isComplete == true && canPresent() &&
                getOrchardMigrationSdk.fromHydratedAccounts(owner.accountKey)
                    ?.getMigrationState() == MigrationState.Complete
        }.getOrElse {
            if (it !is Exception || it is kotlinx.coroutines.CancellationException) throw it
            false
        }
        if (canPresent()) {
            val destination = if (settled) MigrationCompleteArgs(accountKey = owner.accountKey)
            else MigrationSuccessArgs(result.txId.txIdString())
            navigationRouter.forward(destination)
        }
    }

    private data class LockedSendOutcome(val outcome: TransferAttemptOutcome?)

    /**
     * The original readiness/retry loop, unchanged — runs entirely inside the caller's
     * [MigrationDriveOnce.withExclusiveAccess] block (2026-08-06 DRIVE_LOCK bypass fix), so a
     * background worker/live-driver step can never interleave with it.
     */
    private suspend fun sendReadinessLoop(
        sdk: OrchardMigrationSdk,
        owner: MigrationWriteOwner,
        useTor: Boolean,
    ): TransferAttemptOutcome? {
        var outcome: TransferAttemptOutcome? = null
        var attempt = 0
        while ((
                outcome == null ||
                    outcome is TransferAttemptOutcome.NothingDue ||
                    outcome is TransferAttemptOutcome.AwaitingProof
            ) &&
            attempt < SEND_MAX_ATTEMPTS
        ) {
            if (attempt > 0) delay(SEND_RETRY_DELAY_MS)
            val caller = currentCoroutineContext()
            withContext(NonCancellable) {
                caller.ensureActive()
                if (migrationWrites.currentAccount(owner) != null) {
                    outcome = sdk.executeNextPendingTransfer(
                        NetworkPrivacyOptions(useTor = useTor), useEstimatedTip = true,
                    )
                    migrationLog("SendingVM: attempt=${attempt + 1} outcome=$outcome")
                }
            }
            if (migrationWrites.currentAccount(owner) == null) break
            attempt++
        }
        return outcome
    }

    private suspend fun clearTorFailure(owner: MigrationWriteOwner) {
        migrationWrites.updateForOwner(owner) {
            pendingMigrationTorFailureStorageProvider.store(false)
            true
        }
    }

    companion object {
        private const val SEND_MAX_ATTEMPTS = 3
        private const val SEND_RETRY_DELAY_MS = 1500L
    }
}
