package co.electriccoin.zcash.ui.screen.migration.scheduled

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.MigrationBlocker
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.TransferResult
import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.MigrationPlanUnavailable
import co.electriccoin.zcash.ui.common.usecase.requireReviewedMigration
import co.electriccoin.zcash.ui.queueFromVisit
import kotlinx.coroutines.flow.combine
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.exitOnLoadFailure
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.migration.formatMigrationDuration
import co.electriccoin.zcash.ui.common.model.migration.migrationFailureMessage
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.provider.IsBackgroundExecutionAvailableProvider
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.FinalizeMigrationScheduleUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationSnapshotUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.design.R as DesignR

@Suppress("LongParameterList")
class MigrationScheduledVM(
    private val access: AppAccessSession,
    private val getMigrationSnapshot: GetMigrationSnapshotUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val isBackgroundExecutionAvailableProvider: IsBackgroundExecutionAvailableProvider,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val migrationWrites: MigrationWalletWrites,
    private val pendingSchedule: PendingMigrationScheduleRepository,
    private val pendingKeystonePczts: PendingKeystoneMigrationPcztsRepository,
    private val finalizeMigrationSchedule: FinalizeMigrationScheduleUseCase,
    private val isMigrationTorEnabledStorageProvider: IsMigrationTorEnabledStorageProvider,
) : ViewModel() {
    private val loadLce = mutableLce<LiveMigrationSnapshot>()
    private var origin: MigrationWriteOwner? = null
    private var originalPlan: MigrationSchedule? = null
    private var originalBatch: PendingKeystoneMigrationPczts? = null

    // True while a completed Keystone batch's accumulated signatures are still being applied,
    // stored, and finalized — the last leg of that flow (Tor submit, schedule storage) has no
    // other feedback surface once the QR scanning UI is gone, so this screen renders it instead.
    // Defaults true so the snapshot flow below never races the init{} check below it.
    val isFinalizing = MutableStateFlow(true)
    internal val failureSheet = MutableStateFlow<MigrationTransferFailureState?>(null)
    internal val failures = ScheduleFailureVisits(failureSheet, navigationRouter, viewModelScope)

    init {
        viewModelScope.launch { finalizeIfPendingKeystoneBatch() }
        // Fires exactly once — isFinalizing only ever transitions true -> false, never back.
        viewModelScope.launch {
            isFinalizing.first { !it }
            loadLce.execute { readSummary() }
        }
    }

    private suspend fun readSummary(): LiveMigrationSnapshot {
        val owner = checkNotNull(origin)
        check(migrationWrites.currentAccount(owner) != null)
        val summary = try {
            withTimeoutOrNull(SUMMARY_WAIT) { getMigrationSnapshot(owner.accountKey) }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw IllegalStateException("Migration summary interrupted", cancelled)
        }
        check(migrationWrites.currentAccount(owner) != null)
        checkNotNull(summary)
        if (summary.needsSignature) throw SignatureRequired()
        return summary
    }

    @Suppress("TooGenericExceptionCaught") // SDK finalization failures are retryable while the caller is active.
    private suspend fun finalizeIfPendingKeystoneBatch() {
        try {
            val accountKeyId = origin?.accountKey ?: checkNotNull(withTimeoutOrNull(SUMMARY_WAIT) {
                getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()
            })
            val owner = origin ?: checkNotNull(migrationWrites.captureSelected()?.takeIf {
                it.accountKey == accountKeyId
            }) { "Migration wallet changed" }
            if (origin == null) {
                origin = owner
                originalPlan = pendingSchedule.peek(accountKeyId)
                originalBatch = pendingKeystonePczts.get(accountKeyId)
            }
            val schedule = originalPlan
            val pending = originalBatch
            if (schedule == null || pending == null) {
                isFinalizing.value = false
                return
            }
            if (!ownsBatch(owner, schedule, pending)) {
                showExpired()
                return
            }
            val anchorEngine = finalizeMigrationSchedule.awaitAnchorEngine()
            val failure = checkNotNull(migrationWrites.mutate(owner) { sdk ->
                commitSignedBatch(sdk, schedule, pending, owner, anchorEngine)
            }) { "Migration wallet changed" }
            failure.result?.let {
                val retry = it is TransferResult.NetworkError && it.retryable
                showFinalizationError(
                    migrationFailureMessage(it, offerRetry = retry),
                    retryable = retry,
                    uncertainSplit = it is TransferResult.NetworkError && !retry,
                )
            }
        } catch (_: MigrationPlanUnavailable) {
            currentCoroutineContext().ensureActive()
            showExpired()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // An unguarded failure here (e.g. a transient "database is locked" from the migration
            // engine mutex) would otherwise crash the app right after the user completes a
            // physical Keystone signing ceremony, with the signed batch already applied. Surface
            // it as a retryable failure instead — isFinalizing deliberately stays true, so the
            // screen keeps showing its loading state underneath the sheet rather than racing the
            // snapshot flow against a schedule that was never finalized.
            migrationLog("MigrationScheduled: finalization failed (${e.javaClass.simpleName})")
            showFinalizationError(stringRes(DesignR.string.migrationScheduled_finalizeErrorMessage))
        }
    }

    private fun ownsBatch(
        owner: MigrationWriteOwner,
        schedule: MigrationSchedule,
        pending: PendingKeystoneMigrationPczts,
    ) = migrationWrites.currentAccount(owner) != null &&
        pendingSchedule.peek(owner.accountKey) === schedule &&
        pendingKeystonePczts.get(owner.accountKey) === pending

    private fun showExpired() =
        showFinalizationError(stringRes(DesignR.string.migrationReview_reviewAgain), retryable = false)

    private suspend fun commitSignedBatch(
        sdk: OrchardMigrationSdk,
        schedule: MigrationSchedule,
        pending: PendingKeystoneMigrationPczts,
        owner: MigrationWriteOwner,
        engine: Synchronizer,
    ): BatchResult {
        val accountKeyId = owner.accountKey
        val sameBatch = { ownsBatch(owner, schedule, pending) }
        val current = checkNotNull(sdk.getMigrationTransferStates()) { "Migration state is unavailable" }
        // A device response can outlive a transaction even when the SDK reuses its ID.
        current.requireReviewedMigration(schedule)
        val states = current.transfers
        if (states.any { it.blocker == MigrationBlocker.EXPIRED }) throw MigrationPlanUnavailable()
        val signed = pending.accumulatedPrepSigned + pending.accumulatedTransferSigned
        check(pending.prepUnsignedPczts.map { it.first } == pending.accumulatedPrepSigned.map { it.first })
        check(pending.transferUnsignedPczts.map { it.first } == pending.accumulatedTransferSigned.map { it.first })
        val remaining = signed.mapNotNull { (id, bytes) ->
            val step = checkNotNull(states.singleOrNull { it.id == id }) { "Reviewed migration step unavailable" }
            if (step.needsSignature()) id to Pczt(bytes) else null
        }
        check(sameBatch()) { "Migration signing round changed" }
        finalizeMigrationSchedule.requireRunningAnchorEngine(engine)
        if (remaining.isNotEmpty()) sdk.storeSignedSchedulePczts(remaining)
        val split = storeSplitIfUnsigned(sdk, pending, states, engine, accountKeyId, sameBatch)
        if (split != null && split !is TransferResult.Success) return BatchResult(split)
        check(sameBatch()) { "Migration signing round changed" }
        finalizeMigrationSchedule.finalizeCommittedSchedule(schedule, sdk, accountKeyId, engine, sameBatch)
        if (sameBatch()) {
            pendingSchedule.clearIfCurrent(accountKeyId, schedule)
            pendingKeystonePczts.clearIfCurrent(accountKeyId, pending)
            originalBatch = null
            originalPlan = null
            isFinalizing.value = false
        } else {
            showExpired()
        }
        return BatchResult(null)
    }

    private suspend fun storeSplitIfUnsigned(
        sdk: OrchardMigrationSdk,
        pending: PendingKeystoneMigrationPczts,
        states: List<MigrationTransferState>,
        engine: Synchronizer,
        accountKeyId: String,
        sameBatch: () -> Boolean,
    ): TransferResult? {
        val signed = pending.splitUnsignedPczt?.let {
            checkNotNull(pending.accumulatedSplitSigned) { "Incomplete Keystone signature round" }
        } ?: return null
        val split = checkNotNull(states.singleOrNull { !it.isTransfer && it.prepLayer == 0 && it.prepIndex == 0 }) {
            "Reviewed note split unavailable"
        }
        return if (split.needsSignature()) {
            val useTor = isMigrationTorEnabledStorageProvider.get(accountKeyId)
            check(sameBatch()) { "Migration signing round changed" }
            finalizeMigrationSchedule.requireRunningAnchorEngine(engine)
            sdk.storeSignedNoteSplitPczt(Pczt(signed), NetworkPrivacyOptions(useTor = useTor))
        } else null
    }

    private fun showFinalizationError(
        message: StringResource,
        retryable: Boolean = true,
        uncertainSplit: Boolean = false,
    ) {
        lateinit var failure: MigrationTransferFailureState
        failure = MigrationTransferFailureState(
            message = message,
            onRetry = if (!retryable) null else {
                {
                    val permits = access.capture()
                    if (permits != null && failureSheet.compareAndSet(failure, null)) {
                        viewModelScope.launch {
                            if (permits()) finalizeIfPendingKeystoneBatch() else showExpired()
                        }
                    }
                }
            },
            onDismiss = { failures.dismiss(failure) },
            checkActivity = if (uncertainSplit) {
                { openActivity(failure) }
            } else null,
        )
        failureSheet.value = failure
    }

    private fun openActivity(failure: MigrationTransferFailureState) {
        val owner = origin ?: return
        val grant = access.capture() ?: return
        failures.dismiss(failure) {
            if (grant() && migrationWrites.currentAccount(owner) != null) {
                NavigationCommand.ReplaceAll(listOf(ActivityHistoryArgs))
            } else null
        }
    }

    private data class BatchResult(val result: TransferResult?)

    val state: StateFlow<LceState<MigrationScheduledState>> =
        loadLce.state
            .map { it.success }
            .map { snapshot ->
                if (snapshot == null) return@map null
                val total = snapshot.transfers.sumOf { it.amountZatoshi }
                val count = snapshot.totalCount
                val allScheduled =
                    (snapshot.transfers.map { it.scheduledAt } + snapshot.preparations.map { it.scheduledAt })
                val span =
                    (
                        (allScheduled.maxOrNull() ?: kotlin.time.Instant.DISTANT_PAST) -
                            (allScheduled.minOrNull() ?: kotlin.time.Instant.DISTANT_PAST)
                    ).inWholeSeconds
                val backgroundHint =
                    if (!isBackgroundExecutionAvailableProvider.isAvailable()) {
                        stringRes(DesignR.string.migrationScheduled_backgroundActivityHint)
                    } else {
                        null
                    }
                MigrationScheduledState(
                    totalAmount = stringRes(Zatoshi(total)),
                    transfersProgress = stringRes(DesignR.string.migrationScheduled_transfersProgressPending, count),
                    duration = stringRes(formatMigrationDuration(span)),
                    backgroundHint = backgroundHint,
                    onDone = ::onDone,
                )
            }.withLce(loadLce) { error ->
                val unsigned = error.cause is SignatureRequired
                val title = if (unsigned) DesignR.string.migrationScheduled_signatureTitle
                    else DesignR.string.migrationScheduled_summaryUnavailable
                val message = if (unsigned) DesignR.string.migrationScheduled_signatureBody
                    else DesignR.string.migrationScheduled_reload
                errorStateMapper.mapToState(
                    error.exitOnLoadFailure(loadLce, ::onDone),
                    title = stringRes(title),
                    message = stringRes(message),
                    recoveryAccess = { access.capture() != null },
                )
            }
            .stateIn(this)

    internal fun onSystemBack() {
        if (!isFinalizing.value && failureSheet.value == null) onDone()
    }

    private fun onDone() = navigationRouter.backToRoot()

    private class SignatureRequired : IllegalStateException()

    private companion object {
        val SUMMARY_WAIT = 10.seconds
    }
}

private fun MigrationTransferState.needsSignature(): Boolean =
    when (blocker) {
        MigrationBlocker.SIGNATURE -> true
        MigrationBlocker.DEPENDENCIES, MigrationBlocker.SCHEDULE, MigrationBlocker.ANCHOR_BOUNDARY -> false
        null -> {
            check(isSent || isProved || ready) { "Reviewed migration step cannot be reconciled" }
            false
        }
        else -> error("Reviewed migration step cannot be reconciled")
    }

internal class ScheduleFailureVisits(
    private val failureSheet: MutableStateFlow<MigrationTransferFailureState?>,
    private val navigationRouter: NavigationRouter,
    private val scope: kotlinx.coroutines.CoroutineScope,
) {
    private class Visit(val id: String) {
        var leaving = false
    }

    private val visits = MutableStateFlow<Visit?>(null)

    fun setVisit(entryId: String?) {
        visits.value = entryId?.let(::Visit)
    }

    val visible = combine(visits, failureSheet) { visit, failure ->
        if (visit == null || failure == null) return@combine null
        fun current() = visits.value === visit && failureSheet.value === failure && !visit.leaving
        failure.copy(
            onRetry = failure.onRetry?.let { retry -> { if (current()) retry() } },
            onDismiss = { if (current()) failure.onDismiss() },
            checkActivity = failure.checkActivity?.let { open -> { if (current()) open() } },
        )
    }

    // Keep the only exit visible until the navigator accepts it for this visit.
    fun dismiss(
        failure: MigrationTransferFailureState,
        command: () -> NavigationCommand? = { NavigationCommand.BackToRoot },
    ) {
        val visit = visits.value ?: return
        if (visit.leaving || failureSheet.value !== failure) return
        visit.leaving = true
        val delivery = navigationRouter.queueFromVisit(scope, visit.id, { visits.value === visit }) {
            command()?.takeIf { failureSheet.compareAndSet(failure, null) }
        }
        delivery.invokeOnCompletion { visit.leaving = false }
    }
}
