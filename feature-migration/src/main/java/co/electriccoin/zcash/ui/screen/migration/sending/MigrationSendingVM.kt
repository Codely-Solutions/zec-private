package co.electriccoin.zcash.ui.screen.migration.sending

import co.electriccoin.zcash.ui.common.usecase.MigrationSubmissionTransport
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.MigrationAdvanceStep
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.TransferAttemptOutcome
import cash.z.ecc.android.sdk.TransferResult
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.migration.migrationFailureMessage
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.migration.retryBroadcastRow
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.repository.MigrationSendAuthorization
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.ScheduleNextMigrationWindowUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.complete.MigrationCompleteArgs
import co.electriccoin.zcash.ui.screen.migration.success.MigrationSuccessArgs
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import co.electriccoin.zcash.ui.screen.migration.torfailure.MigrationTorFailureArgs
import co.electriccoin.zcash.work.MigrationDriveOnce
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import co.electriccoin.zcash.ui.design.R as DesignR

class MigrationSendingVM(
    private val args: MigrationSendingArgs,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val scheduleNextMigrationWindow: ScheduleNextMigrationWindowUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val isMigrationTorEnabledStorageProvider: IsMigrationTorEnabledStorageProvider,
    private val pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider,
    private val migrationDriveOnce: MigrationDriveOnce,
    private val submissionTransport: MigrationSubmissionTransport,
    private val sourceEntryId: String? = null,
    private val accounts: AccountDataSource? = null,
    sendAuthorization: MigrationSendAuthorization = MigrationSendAuthorization(),
) : ViewModel() {
    private val sendLce = mutableLce<Unit>()
    private val failure = MutableStateFlow<SendFailure?>(null)
    private val authorization = sourceEntryId?.let { sendAuthorization.take(args) }
    private val authorizationChanges = authorization?.changes ?: flowOf(Unit)
    private var awaitingNativeOutcome = false
    private val canOperate: (() -> Boolean)? =
        if (sourceEntryId == null) ({ true }) else authorization?.permits

    private data class Submission(
        val outcome: TransferAttemptOutcome?,
        val allMined: Boolean,
        val reviewedTransferConfirmed: Boolean = true,
    ) {
        fun successCommand(args: MigrationSendingArgs, result: TransferResult.Success): NavigationCommand = when {
            !reviewedTransferConfirmed -> NavigationCommand.Back
            allMined -> NavigationCommand.Replace(listOf(MigrationCompleteArgs(accountKeyId = args.accountKeyId)))
            // The SDK does not bind its returned transaction ID to the reviewed transfer.
            args.isRecoveryRetry -> NavigationCommand.Back
            else -> NavigationCommand.Replace(listOf(MigrationSuccessArgs(result.txId.txIdString())))
        }
    }

    private data class RetryTarget(val row: MigrationTransferState, val recovery: MigrationBroadcastRecovery)

    private sealed interface SendFailure {
        fun message(): StringResource =
            when (this) {
                is Engine -> migrationFailureMessage(result)
                NotReady -> stringRes(DesignR.string.migrationSending_notReady)
                AuthorizationLost -> stringRes(DesignR.string.migrationSending_authorizationLost)
            }

        data class Engine(
            val result: TransferResult
        ) : SendFailure

        data object NotReady : SendFailure

        data object AuthorizationLost : SendFailure
    }

    init {
        viewModelScope.launch {
            combine(authorizationChanges, navigationRouter.activeEntry, sendLce.state) { _, _, current ->
                current.error
            }.collect { error ->
                if (error != null && !awaitingNativeOutcome && !error.isCurrent()) {
                    failure.value = SendFailure.AuthorizationLost
                    error.dismiss()
                }
            }
        }
        send()
    }

    private val ownsAction: (ActiveNavigationEntry?) -> Boolean = { entry ->
        sourceEntryId == null || entry?.let {
            it.id == sourceEntryId && it.hostResumed && navigationRouter.isAtActivation(it, continuousForeground = true)
        } == true
    }

    private val returnToProgress: (ActiveNavigationEntry?) -> Unit = { entry ->
        if (ownsAction(entry)) {
            navigationRouter.stageResultFrom(sourceEntryId, { ownsAction(entry) }) {
                NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs(args.accountKeyId)))
            }
        }
    }

    private val retryCurrentFailure: (SendFailure, ActiveNavigationEntry?) -> Unit = { expected, entry ->
        if (ownsAction(entry) && failure.value === expected && canOperate?.invoke() == true) {
            failure.value = null
            send()
        }
    }

    val state: StateFlow<LceState<MigrationSendingState>> =
        combine(sendLce.state, failure, authorizationChanges, navigationRouter.activeEntry) { send, f, _, entry ->
            LceState(
                content = MigrationSendingState(
                    failureSheet = f?.let {
                        MigrationTransferFailureState(
                            message = it.message(),
                            onRetry = if (it != SendFailure.AuthorizationLost && canOperate?.invoke() == true) {
                                { retryCurrentFailure(it, entry) }
                            } else {
                                null
                            },
                            onDismiss = { onBack(entry) },
                        )
                    },
                    onBack = { onBack(entry) },
                    canGoBack = !send.loading,
                ),
                isLoading = send.loading,
                error = send.error?.let { error ->
                    when {
                        awaitingNativeOutcome -> unknownSubmissionState { returnToProgress(entry) }
                        error.isCurrent() -> errorStateMapper.mapToState(
                            error.withPresentationOwner { ownsAction(entry) }
                        )
                        else -> null
                    }
                },
            )
        }.stateIn(this)

    private fun send() = sendLce.execute(permitsRetry = { canOperate?.invoke() == true }) {
        awaitingNativeOutcome = false
        sendOnce()
    }

    fun onBack(entry: ActiveNavigationEntry? = navigationRouter.activeEntry.value) = sendLce.guardLoading {
        if (!ownsAction(entry)) return@guardLoading
        if (awaitingNativeOutcome || failure.value == SendFailure.AuthorizationLost || canOperate?.invoke() != true) {
            returnToProgress(entry)
        } else {
            navigationRouter.stageResultFrom(sourceEntryId, { ownsAction(entry) }) { NavigationCommand.Back }
        }
    }

    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }

    @Suppress("TooGenericExceptionCaught") // Only pre-entry errors from an expired review become authorization loss.
    private suspend fun sendOnce() {
        val permits = canOperate
        if (permits == null || !navigationRouter.awaitAuthorizedEntry(sourceEntryId, permits, authorizationChanges)) {
            failure.value = SendFailure.AuthorizationLost
            return
        }
        val submission = try {
            val sdk = getOrchardMigrationSdk.fromHydratedAccounts(args.accountKeyId)
            if (sdk == null || !permits()) {
                null
            } else {
                val useTor = isMigrationTorEnabledStorageProvider.get(args.accountKeyId)
                if (permits()) sendWhenIdle(useTor) else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (awaitingNativeOutcome || permits()) throw e
            null
        }
        showOutcome(submission, permits)
    }

    private suspend fun showOutcome(submission: Submission?, permits: () -> Boolean) {
        when (val o = submission?.outcome) {
            is TransferAttemptOutcome.Executed -> {
                when (val r = o.result) {
                    is TransferResult.Success -> navigationRouter.stageResultFrom(sourceEntryId) {
                        submission.successCommand(args, r)
                    }

                    // The SDK chooses its pending row at entry. Retry through the saved migration route.
                    is TransferResult.NetworkError -> {
                        if (r.isTorFailure) {
                            navigationRouter.stageResultFrom(sourceEntryId) {
                                NavigationCommand.Forward(listOf(MigrationTorFailureArgs(args.accountKeyId)))
                            }
                        } else {
                            failure.value = SendFailure.Engine(r)
                        }
                    }

                    else -> {
                        failure.value = SendFailure.Engine(r)
                    }
                }
            }

            // NothingDue or AwaitingProof after max attempts: the transfer isn't ready yet — no
            // send was even attempted, so this can't be (another) Tor failure. Clear a pending
            // Tor-failure flag here too (CheckMigrationRecoveryUseCase already checks this before
            // routing here, but a user can also reach this screen by other means): otherwise it
            // would survive to keep re-triggering the app-open Sending redirect for a transfer
            // that was never going to attempt a network send in the first place.
            // The foreground sync + Lane A hook will prove it; the user can retry later.
            else -> {
                failure.value = if (!permits()) {
                    SendFailure.AuthorizationLost
                } else {
                    if (submission != null && !args.isRecoveryRetry) {
                        pendingMigrationTorFailureStorageProvider.store(args.accountKeyId, false)
                    }
                    SendFailure.NotReady
                }
            }
        }
    }

    private suspend fun sendWhenIdle(useTor: Boolean): Submission {
        repeat(SEND_MAX_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(SEND_RETRY_DELAY_MS)
            val execution = migrationDriveOnce.withExclusiveAccess(args.accountKeyId) {
                // The whole readiness loop holds exclusive access, including when no send is due.
                Result.success(sendReadinessLoop(useTor))
            }
            if (execution != null) return execution.getOrThrow()
        }
        return Submission(null, false)
    }

    /**
     * Runs under [MigrationDriveOnce.withExclusiveAccess] so the background driver cannot
     * interleave with a retry or advance its proposed transfer.
     */
    private suspend fun sendReadinessLoop(useTor: Boolean): Submission {
        var outcome: TransferAttemptOutcome? = null
        var allMined = false
        var reviewedTransferConfirmed = true
        var attempt = 0
        var canRetry = true
        while (canRetry && outcome !is TransferAttemptOutcome.Executed && attempt < SEND_MAX_ATTEMPTS) {
            if (attempt > 0) delay(SEND_RETRY_DELAY_MS)
            if (!canEnterSend()) break
            submissionTransport.withCurrentSdk(args.accountKeyId) { currentSdk ->
                val target = if (args.isRecoveryRetry) readRetryTarget(currentSdk) else null
                canRetry = !args.isRecoveryRetry || target != null
                if (!canRetry || !migrationDriveOnce.mayBroadcastFor(args, currentSdk)) {
                    return@withCurrentSdk null
                }
                val caller = currentCoroutineContext()
                caller.ensureActive()
                val submitted = withContext(NonCancellable) {
                    MigrationDriveOnce.withActiveBroadcast(args.accountKeyId) {
                        migrationDriveOnce.rearmCompletionIfActive(currentSdk, args.accountKeyId) {
                            caller.isActive && canEnterSend()
                        }
                        executeReviewedBroadcast(currentSdk, target, useTor) {
                            caller.ensureActive()
                        }
                    }
                }
                submitted?.outcome?.also { result ->
                    allMined = submitted.allMined
                    reviewedTransferConfirmed = submitted.reviewedTransferConfirmed
                    outcome = result
                    logAttempt(attempt + 1, result)
                }
            }
            attempt++
        }
        return Submission(outcome, allMined, reviewedTransferConfirmed)
    }

    private suspend fun executeReviewedBroadcast(
        sdk: OrchardMigrationSdk,
        target: RetryTarget?,
        useTor: Boolean,
        beforeNativeEntry: () -> Unit,
    ): Submission? {
        if (!canEnterSend()) return null
        val previous = target?.recovery
        val recovery = target?.let {
            migrationDriveOnce.armBroadcastRecovery(args.accountKeyId, it.row, it.recovery)
        }
        var entered = false
        return try {
            val quiet = recovery == null || migrationDriveOnce.mayBroadcastCrossing(sdk)
            if (quiet && canEnterSend()) {
                beforeNativeEntry()
                entered = true
                awaitingNativeOutcome = true
                val result = sdk.executeNextPendingTransfer(
                    NetworkPrivacyOptions(useTor = useTor), useEstimatedTip = true,
                )
                awaitingNativeOutcome = false
                if (result !is TransferAttemptOutcome.Executed && recovery != null) {
                    migrationDriveOnce.restoreRecoveryIfUnsubmitted(args.accountKeyId, recovery, previous)
                }
                val transfer = (result as? TransferAttemptOutcome.Executed)?.result
                val confirmed = migrationDriveOnce.verifyAcknowledgedBroadcast(sdk, result, recovery)
                val wakeRetained = scheduleNextMigrationWindow.retainWakeAfterSuccess(args.accountKeyId, transfer)
                migrationDriveOnce.recordCrossingOutcome(
                    args.accountKeyId, result, recovery, recoveryResolved = confirmed && wakeRetained,
                )
                if (transfer is TransferResult.NetworkError && transfer.isTorFailure) {
                    migrationDriveOnce.recordTorFailure(args.accountKeyId, recovery)
                }
                val allMined = confirmed && migrationFollowUp("schedule next transfer") {
                    scheduleNextMigrationWindow(args.accountKeyId, sdk)
                } == true
                Submission(result, allMined, confirmed)
            } else {
                null
            }
        } finally {
            if (!entered && recovery != null) {
                migrationDriveOnce.restoreRecoveryIfUnsubmitted(args.accountKeyId, recovery, previous)
            }
        }
    }

    private fun canEnterSend(): Boolean {
        val selected = accounts?.allAccounts?.value?.firstOrNull { it.isSelected }
            ?.sdkAccount?.accountUuid?.toStorageKeyId()
        val ownerMatches = !args.isRecoveryRetry || selected == args.accountKeyId
        return ownerMatches && canOperate?.invoke() == true && navigationRouter.isForegroundAtEntry(sourceEntryId) &&
            migrationDriveOnce.permitsForeground(args.accountKeyId)
    }

    private suspend fun readRetryTarget(sdk: OrchardMigrationSdk): RetryTarget? {
        val recovery = pendingMigrationTorFailureStorageProvider.readRecovery(args.accountKeyId)
            ?.takeIf { sourceEntryId == null || it.id == authorization?.recoveryId } ?: return null
        val next = migrationDriveOnce.readMigrationDecision(sdk, args.accountKeyId, ::canEnterSend)
            ?.step as? MigrationAdvanceStep.Broadcast
        val row = next?.takeIf { it.transferId == args.retryTransferId }
            ?.let { sdk.getMigrationTransferStates()?.retryBroadcastRow(it.transferId) }
        return row?.takeIf {
            it.scheduledHeight == args.retryScheduledHeight &&
                (it.anchorBoundaryHeight ?: MigrationSendingArgs.UNSET) == args.retryAnchorBoundaryHeight &&
                recovery.permitsRetry(it)
        }?.let { RetryTarget(it, recovery) }
    }

    companion object {
        private const val SEND_MAX_ATTEMPTS = 3
        private const val SEND_RETRY_DELAY_MS = 1500L
    }
}

private suspend fun ScheduleNextMigrationWindowUseCase.retainWakeAfterSuccess(
    accountKeyId: String,
    result: TransferResult?,
): Boolean = result !is TransferResult.Success || migrationFollowUp("preserve a reconciliation wake") {
    reconcileAfterSubmission(accountKeyId)
    true
} == true

private suspend fun MigrationDriveOnce.mayBroadcastFor(args: MigrationSendingArgs, sdk: OrchardMigrationSdk): Boolean =
    !args.isRecoveryRetry || mayBroadcastCrossing(sdk)

private fun logAttempt(attempt: Int, result: TransferAttemptOutcome) {
    val outcomeType = (result as? TransferAttemptOutcome.Executed)?.result ?: result
    migrationLog("SendingVM: attempt=$attempt outcome=${outcomeType.javaClass.simpleName}")
}

private fun LceContent.Error.withPresentationOwner(ownsAction: () -> Boolean): LceContent.Error {
    val isCurrentAction = { ownsAction() && isCurrent() }
    return copy(
        restart = { if (isCurrentAction()) restart() },
        dismiss = { if (isCurrentAction()) dismiss() },
        isCurrent = isCurrentAction,
    )
}

private suspend fun NavigationRouter.awaitAuthorizedEntry(
    entryId: String?,
    permits: () -> Boolean,
    authorizationChanges: Flow<Unit>,
): Boolean {
    if (!permits()) return false
    if (entryId != null && !isForegroundAtEntry(entryId)) {
        combine(activeEntry, authorizationChanges) { entry, _ -> entry }
            .first { !permits() || (it?.id == entryId && it.hostResumed) }
    }
    return permits()
}

@Suppress("TooGenericExceptionCaught") // Ancillary storage, scheduler and SDK read failures leave the broadcast intact.
private suspend fun <T> migrationFollowUp(stage: String, block: suspend () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        migrationLog("Migration follow-up ($stage) unavailable: ${e.javaClass.simpleName}.")
        null
    }
