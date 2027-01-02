package co.electriccoin.zcash.ui.screen.migration.review

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.MigrationPlanStaleException
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.NoteSplitProposal
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.TransferProposal
import cash.z.ecc.android.sdk.TransferResult
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.TransactionPool
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.queueFromVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.ZashiSpendingKeyDataSource
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.screen.migration.MigrationErrorSheet
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.component.error
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.common.model.migration.MigrationKeystoneRound
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import co.electriccoin.zcash.ui.common.model.migration.MigrationPreparationDetails
import co.electriccoin.zcash.ui.common.model.migration.MigrationPreparationStepDetail
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.migration.estimatedSecondsBetweenHeights
import co.electriccoin.zcash.ui.common.model.migration.formatMigrationDuration
import co.electriccoin.zcash.ui.common.model.migration.migrationFailureMessage
import co.electriccoin.zcash.ui.common.model.migration.preparationStepStatus
import co.electriccoin.zcash.ui.common.model.migration.preparationStepTimeLabel
import co.electriccoin.zcash.ui.common.model.migration.preparationStepTitle
import co.electriccoin.zcash.ui.common.model.migration.rateReferenceHeight
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.requireSpendable
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.RestartMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.repository.approveKeystonePlan
import co.electriccoin.zcash.ui.common.repository.hasAllSignatures
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.FinalizeMigrationScheduleUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationPlanUnavailable
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.SubmitProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.hasCommittedMigration
import co.electriccoin.zcash.ui.common.usecase.requireReviewedMigration
import co.electriccoin.zcash.ui.common.model.migration.migrationFiatAmount
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.keystonesign.MigrationKeystoneSignArgs
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import co.electriccoin.zcash.ui.design.R as DesignR

// Protocol target block interval in seconds, used as the fallback until a measured rate is
// captured at propose time.
private const val TIMING_REFRESH_MS = 3_000L
private const val DEFAULT_SECONDS_PER_BLOCK = 75L

class MigrationReviewVM(
    private val args: MigrationReviewArgs,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val pendingKeystonePczts: PendingKeystoneMigrationPcztsRepository,
    private val pendingMigrationScheduleRepository: PendingMigrationScheduleRepository,
    private val restartMigrationScheduleRepository: RestartMigrationScheduleRepository,
    private val finalizeMigrationSchedule: FinalizeMigrationScheduleUseCase,
    private val navigationRouter: NavigationRouter,
    private val exchangeRateRepository: ExchangeRateRepository,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val getOrchardBalance: GetOrchardBalanceUseCase,
    private val errorStateMapper: ErrorMapperUseCase,
    private val zashiSpendingKeyDataSource: ZashiSpendingKeyDataSource,
    private val biometricRepository: BiometricRepository,
    private val submitProposal: SubmitProposalUseCase,
    private val migrationWrites: MigrationWalletWrites,
    private val migrationTor: IsMigrationTorEnabledStorageProvider,
    private val access: AppAccessSession,
    private val entryId: String = "",
) : ViewModel() {
    private sealed class ReviewProposal {
        data class Automatic(
            val schedule: MigrationSchedule,
            val split: NoteSplitProposal?,
            val keystoneRunCount: Int?
        ) : ReviewProposal()

        data class Immediate(
            val proposal: Proposal,
            val amountZatoshi: Zatoshi,
            val owner: MigrationWriteOwner,
        ) : ReviewProposal()
    }

    // A measured rate belongs to the observed tip, which can be on the other side of NU7 from the anchor.
    private data class Timing(val tip: Long?, val seconds: Long, val activation: Long?)

    @Volatile
    private var timing = Timing(null, DEFAULT_SECONDS_PER_BLOCK, null)

    private suspend fun OrchardMigrationSdk.readTiming(fallback: Long?) = Timing(
        tip = rateReferenceHeight(estimatedChainTip(), fallback),
        seconds = estimatedSecondsPerBlock(),
        activation = nu7ActivationHeight,
    )

    private val proposeLce = mutableLce<ReviewProposal>()
    private val confirmLce = mutableLce<Unit>()
    @Volatile private var visit: Any? = null

    private var closing: Any? = null

    fun beginVisit() {
        closing = null
        visit = Any()
        val owner = ownerOfAutomaticReview ?: return
        val schedule = (proposeLce.state.value.success as? ReviewProposal.Automatic)?.schedule ?: return
        val returned = pendingKeystonePczts.get(owner.accountKey)
        val matches = returned?.returnedPlan === schedule
        if (matches &&
            pendingMigrationScheduleRepository.peek(owner.accountKey) === schedule &&
            migrationWrites.currentAccount(owner) is KeystoneAccount
        ) {
            val round = ReturnedRound(checkNotNull(returned))
            returnedBatch.value = round
            refreshTiming(owner, round)
        }
    }

    // Refresh the display independently. Signing can resume even if the tip is unavailable.
    private fun refreshTiming(owner: MigrationWriteOwner, round: ReturnedRound) {
        val active = visit ?: return
        viewModelScope.launch {
            val updated = runCatching {
                withTimeoutOrNull(TIMING_REFRESH_MS) { getOrchardMigrationSdk().readTiming(null) }
            }.getOrElse {
                currentCoroutineContext().ensureActive()
                return@launch
            }
            if (updated?.tip == null || visit !== active || returnedBatch.value !== round) return@launch
            if (migrationWrites.currentAccount(owner) !is KeystoneAccount) return@launch
            timing = updated
            returnedBatch.value = ReturnedRound(round.batch)
        }
    }

    fun endVisit() {
        visit = null
        closing = null
    }

    private fun whileApproved(block: suspend (current: () -> Boolean) -> Unit) {
        val active = visit ?: return
        val grant = access.capture() ?: return
        val current = { visit === active && grant() }
        confirmLce.guardLoading {
            confirmLce.execute { if (current()) block(current) }
        }
    }
    // Older saved reviews can lack a migration privacy choice.
    private var expiredPlan = args.useTor == null
    private val failure = MutableStateFlow<TransferResult?>(null)
    private var ownerOfAutomaticReview: MigrationWriteOwner? = null
    private var committedSchedule: MigrationSchedule? = null
    @Volatile private var finalized = false
    private data class Recovery(
        val schedule: MigrationSchedule,
        val tip: Long,
        val batch: PendingKeystoneMigrationPczts?,
    )

    private var resuming: Recovery? = null
    private class ReturnedRound(val batch: PendingKeystoneMigrationPczts)
    private val returnedBatch = MutableStateFlow<ReturnedRound?>(null)
    private val reviewedBatch get() = returnedBatch.value?.batch ?: resuming?.batch

    init {
        proposeLce.execute {
            check(!expiredPlan) { "Review migration privacy again" }
            // Timed, bracketed logging (2026-08-07 Review-screen slow-load investigation): pairs
            // with the MIGRATION_DB_ACCESS_MUTEX queued/acquired/released lines OrchardMigrationSdkImpl.logged()
            // now emits, so a slow Review load is attributable to a SPECIFIC call, and — via the
            // matching SDK-side lines — to either real mutex contention (queued behind a named
            // operation) or the Rust computation itself simply taking that long.
            getSelectedWalletAccount().requireSpendable()
            val originalOwner = checkNotNull(migrationWrites.captureSelected()) { "Migration wallet changed" }
            check(args.accountKeyId == originalOwner.accountKey) { "Migration wallet changed" }
            if (args.mode == MigrationMode.AUTOMATIC) ownerOfAutomaticReview = originalOwner
            val initStartMs = SystemClock.elapsedRealtime()
            migrationLog("MIGRATION_DIAG ReviewVM: propose start (mode=${args.mode})")
            val sdk = getOrchardMigrationSdk()
            val result =
                when (args.mode) {
                    MigrationMode.IMMEDIATE -> {
                        val available = getOrchardBalance()
                        val t0 = SystemClock.elapsedRealtime()
                        migrationLog("MIGRATION_DIAG ReviewVM: proposeImmediateMigration start")
                        val proposal = sdk.proposeImmediateMigration(
                            TransactionPool.ORCHARD,
                            TransactionPool.IRONWOOD,
                            requireTor = checkNotNull(args.useTor) { "Review migration privacy again" },
                        )
                        migrationLog(
                            "MIGRATION_DIAG ReviewVM: proposeImmediateMigration done in " +
                                "${SystemClock.elapsedRealtime() - t0}ms"
                        )
                        checkNotNull(migrationWrites.currentAccount(originalOwner)) { "Migration wallet changed" }
                        ReviewProposal.Immediate(proposal, proposal.orchardPayment(available), originalOwner)
                    }

                    MigrationMode.AUTOMATIC -> {
                        val owner = checkNotNull(ownerOfAutomaticReview)
                        val keystone = checkNotNull(migrationWrites.currentAccount(owner)) is KeystoneAccount
                        val (schedule, split) = scheduledPlan(sdk, owner.accountKey, keystone)
                        // Only a scheduled campaign can need multiple Keystone rounds.
                        val keystoneRunCount =
                            if (keystone) {
                                val t0 = SystemClock.elapsedRealtime()
                                migrationLog("MIGRATION_DIAG ReviewVM: estimateMigrationRunCount start")
                                val count = sdk.estimateMigrationRunCount()
                                migrationLog(
                                    "MIGRATION_DIAG ReviewVM: estimateMigrationRunCount done in " +
                                        "${SystemClock.elapsedRealtime() - t0}ms"
                                )
                                count
                            } else {
                                null
                            }
                        val t0 = SystemClock.elapsedRealtime()
                        timing = sdk.readTiming(resuming?.tip ?: schedule.transfers.maxOfOrNull { it.anchorHeight })
                        migrationLog(
                            "MIGRATION_DIAG ReviewVM: estimatedSecondsPerBlock done in " +
                                "${SystemClock.elapsedRealtime() - t0}ms"
                        )
                        checkNotNull(migrationWrites.currentAccount(owner)) { "Migration wallet changed" }
                        ReviewProposal.Automatic(schedule, split, keystoneRunCount)
                    }
                }
            migrationLog(
                "MIGRATION_DIAG ReviewVM: propose done in ${SystemClock.elapsedRealtime() - initStartMs}ms total"
            )
            result
        }
    }

    private class LostRecovery : IllegalStateException("Migration replacement unavailable")

    private fun lostRecoverySheet() = LceError.BottomSheet(
        ZashiConfirmationState.error(
            title = stringRes(DesignR.string.migrationReview_lostTitle),
            message = stringRes(DesignR.string.migrationReview_lostMessage),
            primaryText = stringRes(DesignR.string.migrationReview_home),
            primaryStyle = ButtonStyle.PRIMARY,
            onPrimary = ::navigateBack,
            onBack = ::navigateBack,
        )
    )

    private val errors = MigrationErrorSheet(migrationWrites, proposeLce, ::navigateBack)
    private val expired =
        LceContent.Error(IllegalStateException("Migration review expired"), ::navigateBack, ::navigateBack)

    val state: StateFlow<LceState<MigrationReviewState>> =
        combine(
            proposeLce.state.combine(returnedBatch) { state, _ -> state },
            exchangeRateRepository.state,
            getSelectedWalletAccount.observe(),
            failure,
            confirmLce.state
        ) { lce, rate, selected, f, confirmState ->
            val proposal = lce.success
            val owner = when (proposal) {
                is ReviewProposal.Immediate -> proposal.owner
                is ReviewProposal.Automatic -> ownerOfAutomaticReview
                null -> null
            }
            val stale =
                proposal != null && (selected == null || owner == null || migrationWrites.currentAccount(owner) == null)
            val error = if (stale || expiredPlan) {
                expired
            } else {
                lce.error ?: confirmState.error
            }
            val content = if (proposal == null || stale || expiredPlan) null else {
                createState(proposal, confirmState.loading, rate, selected is KeystoneAccount, f)
            }
            LceState(content, lce.loading || confirmState.loading, errors.render(error) {
                if (it.cause is LostRecovery) return@render lostRecoverySheet()
                val message = when {
                    stale || expiredPlan -> stringRes(DesignR.string.migrationReview_reviewAgain)
                    it.cause is MigrationPlanUnavailable -> stringRes(DesignR.string.migrationReview_planUnavailable)
                    it.cause is PrivateNoteSplitUnavailable ->
                        stringRes(DesignR.string.migrationReview_privateSplitUnavailable)
                    else -> null
                }
                if (it === expired) {
                    val exitLabel =
                        if (args.restartId == null) DesignR.string.general_back else DesignR.string.migrationReview_home
                    errorStateMapper.mapToState(it, message = message, primaryText = stringRes(exitLabel))
                } else {
                    errorStateMapper.mapToState(it, message = message)
                }
            })
        }.stateIn(this)

    private fun createState(
        proposal: ReviewProposal,
        isConfirming: Boolean,
        exchangeRateState: ExchangeRateState,
        isKeystone: Boolean,
        failureResult: TransferResult?,
    ): MigrationReviewState =
        when (proposal) {
            is ReviewProposal.Automatic -> {
                createAutomaticState(proposal, isConfirming, exchangeRateState, isKeystone, failureResult)
            }

            is ReviewProposal.Immediate -> {
                createImmediateState(proposal, isConfirming, exchangeRateState, isKeystone)
            }
        }

    private fun createAutomaticState(
        proposal: ReviewProposal.Automatic,
        isConfirming: Boolean,
        exchangeRateState: ExchangeRateState,
        isKeystone: Boolean,
        failureResult: TransferResult?,
    ): MigrationReviewState {
        val sched = proposal.schedule
        val total = sched.transfers.sumOf { it.amountZatoshi }
        val anchorHeight = sched.transfers.minOfOrNull { it.anchorHeight } ?: 0L
        val lastAtHeight = sched.transfers.maxOfOrNull { it.nextExecutableAfterHeight } ?: 0L
        val spanSeconds = remainingSeconds(anchorHeight, lastAtHeight)
        val totalAmount = stringRes(Zatoshi(total))
        return MigrationReviewState(
            mode = args.mode,
            totalAmount = totalAmount,
            totalFiatAmount = migrationFiatAmount(Zatoshi(total), exchangeRateState),
            estimatedDuration = stringRes(formatMigrationDuration(spanSeconds)),
            preparations =
                if (sched.preparations.size > 1) {
                    emptyList()
                } else {
                    sched.preparations.mapIndexed { i, p ->
                        MigrationReviewPreparationState(
                            number = i + 1,
                            scheduledLabel = scheduledLabelForPrep(p, sched)
                        )
                    }
                },
            preparationsSummarySubtitle = preparationsSummarySubtitle(sched),
            preparationDetails = preparationDetails(sched, totalAmount),
            transfers =
                sched.transfers.mapIndexed { i, t ->
                    MigrationReviewTransferState(
                        index = i + 1,
                        totalCount = sched.transfers.size,
                        amount = stringRes(Zatoshi(t.amountZatoshi)),
                        fiatAmount = migrationFiatAmount(Zatoshi(t.amountZatoshi), exchangeRateState),
                        scheduledLabel = scheduledLabel(t),
                    )
                },
            isKeystone = isKeystone,
            alreadySigned = reviewedBatch?.hasAllSignatures() == true,
            completed = finalized,
            requireTor = checkNotNull(args.useTor),
            keystoneRound =
                proposal.keystoneRunCount?.takeIf { it > 1 }?.let {
                    val current = (reviewedBatch?.roundIndex ?: 0) + 1
                    MigrationKeystoneRound(current = current.coerceAtMost(it), total = it)
                },
            isConfirming = isConfirming,
            onConfirm = {
                if (finalized) navigationRouter.navigateFromVisit(entryId, { true }) { NavigationCommand.BackToRoot }
                else proposeLce.guardLoading { onConfirmAutomatic(sched) }
            },
            onBack = ::onBack,
            failureSheet =
                failureResult?.let {
                    MigrationTransferFailureState(
                        message = migrationFailureMessage(it),
                        // The SDK may already have consumed the signed split. Reconcile before a new review.
                        onRetry = null,
                        onDismiss = ::navigateBack,
                        checkActivity = if (it is TransferResult.NetworkError) {
                            { openActivity(it) }
                        } else null,
                    )
                },
        )
    }

    // proposeImmediateMigration()'s raw send-max Proposal carries no destination-facing
    // "list of transfers" the way a MigrationSchedule does — this renders it as a single
    // synthetic row so the (shared) review layout still has something to show, using the real
    // fee from Proposal.totalFeeRequired() instead of AUTOMATIC's placeholder.
    private fun createImmediateState(
        proposal: ReviewProposal.Immediate,
        isConfirming: Boolean,
        exchangeRateState: ExchangeRateState,
        isKeystone: Boolean,
    ): MigrationReviewState {
        val fee = proposal.proposal.totalFeeRequired()
        return MigrationReviewState(
            mode = args.mode,
            totalAmount = stringRes(proposal.amountZatoshi),
            totalFiatAmount = migrationFiatAmount(proposal.amountZatoshi, exchangeRateState),
            estimatedDuration = stringRes(formatMigrationDuration(0L)),
            transfers =
                listOf(
                    MigrationReviewTransferState(
                        index = 1,
                        totalCount = 1,
                        amount = stringRes(proposal.amountZatoshi),
                        fiatAmount = migrationFiatAmount(proposal.amountZatoshi, exchangeRateState),
                        scheduledLabel = stringRes(DesignR.string.migrationReview_sendImmediately),
                    )
                ),
            fee = stringRes(fee),
            isKeystone = isKeystone,
            requireTor = checkNotNull(args.useTor),
            isConfirming = isConfirming,
            onConfirm = { onConfirmImmediate(proposal) },
            onBack = ::onBack,
            failureSheet = null,
        )
    }

    private suspend fun scheduledPlan(
        sdk: OrchardMigrationSdk,
        key: String,
        keystone: Boolean,
    ): Pair<MigrationSchedule, NoteSplitProposal?> {
        resuming = null
        if (sdk.hasCommittedMigration()) {
            val stored = pendingMigrationScheduleRepository.peek(key)
            if (!keystone || stored == null || migrationTor.get(key) != args.useTor) throw MigrationPlanUnavailable()
            val tip = sdk.requireReviewedMigration(stored)
            resuming = Recovery(stored, tip, pendingKeystonePczts.get(key))
            return stored to pendingMigrationScheduleRepository.reviewedSplit(key, stored)
        }

        // An expired recovery screen must never substitute a different proposal.
        val reused = args.restartId?.let { id ->
            restartMigrationScheduleRepository.consume(key, id) ?: throw LostRecovery()
        }
        val allowSplit = reused == null && (keystone || args.useTor == false)
        val split = if (allowSplit && sdk.isNoteSplitNeeded()) sdk.prepareNoteSplit() else null
        val schedule = when {
            reused != null -> reused
            split != null -> sdk.proposeMigrationTransfersFromSplit(split)
            else -> sdk.proposeMigrationTransfers()
        }
        return schedule to split
    }

    private fun onConfirmAutomatic(sched: MigrationSchedule) =
        whileApproved { current ->
            if (expiredPlan || finalized || failure.value != null) return@whileApproved
            val owner = checkNotNull(ownerOfAutomaticReview) { "Review a migration plan before confirming" }
            val account = checkNotNull(migrationWrites.currentAccount(owner)) { "Migration wallet changed" }
            account.requireSpendable()
            try {
                biometricRepository.requestBiometrics(
                    request =
                        BiometricRequest(
                            message =
                                stringRes(
                                    R.string.authentication_system_ui_subtitle,
                                    stringRes(R.string.authentication_use_case_send_funds)
                                )
                        )
                )
            } catch (_: BiometricsFailureException) {
                return@whileApproved
            } catch (_: BiometricsCancelledException) {
                return@whileApproved
            }
            if (current()) confirmAutomatic(sched, owner, current)
        }

    private suspend fun confirmAutomatic(
        schedule: MigrationSchedule,
        owner: MigrationWriteOwner,
        current: () -> Boolean,
    ) {
        val account = checkNotNull(migrationWrites.currentAccount(owner)) { "Migration wallet changed" }
        if (account is LedgerAccount) throw AccountOperationUnsupportedException.ledger()
        val anchorEngine = if (account is KeystoneAccount) null else finalizeMigrationSchedule.awaitAnchorEngine()
        val permits = { current() && migrationWrites.currentAccount(owner) != null }
        val finished = migrationWrites.mutate(owner) { sdk ->
            if (!permits()) return@mutate false
            if (!verifyPlanRoute(sdk, owner, schedule, permits)) return@mutate false
            if (account is KeystoneAccount) {
                pendingMigrationScheduleRepository.approveKeystonePlan(
                    owner.accountKey, schedule, reviewedSplit(schedule), pendingKeystonePczts
                )
                true
            } else {
                confirmSoftwarePlan(sdk, schedule, owner, checkNotNull(anchorEngine), permits)
            }
        }
        if (finished == true && permits()) {
            val route = if (account is KeystoneAccount) signingDestination(owner.accountKey, schedule)
                else MigrationScheduledArgs
            navigationRouter.navigateFromVisit(entryId, permits) { NavigationCommand.Forward(listOf(route)) }
        }
    }

    private fun signingDestination(key: String, schedule: MigrationSchedule): Any {
        val batch = pendingKeystonePczts.get(key)
        if (pendingMigrationScheduleRepository.peek(key) !== schedule || batch !== reviewedBatch) {
            throw MigrationPlanUnavailable()
        }
        return if (batch?.hasAllSignatures() == true) MigrationScheduledArgs
        else MigrationKeystoneSignArgs(mode = args.mode)
    }

    private fun sameReviewedRound(key: String, schedule: MigrationSchedule): Boolean =
        pendingMigrationScheduleRepository.peek(key) === schedule &&
            pendingMigrationScheduleRepository.reviewedSplit(key, schedule) === reviewedSplit(schedule) &&
            pendingKeystonePczts.get(key) === reviewedBatch

    private suspend fun verifyPlanRoute(
        sdk: OrchardMigrationSdk,
        owner: MigrationWriteOwner,
        schedule: MigrationSchedule,
        permits: () -> Boolean,
    ): Boolean {
        val useTor = checkNotNull(args.useTor) { "Review migration privacy again" }
        // Retrying finalization must neither change the stored route nor replace a committed plan.
        if (committedSchedule == null) {
            val active = sdk.hasCommittedMigration()
            val recovery = resuming
            if (recovery != null || returnedBatch.value != null) {
                val matches = recovery == null || (active && recovery.schedule === schedule)
                if (!matches || !sameReviewedRound(owner.accountKey, schedule)) throw MigrationPlanUnavailable()
                if (active) sdk.requireReviewedMigration(schedule)
            } else {
                if (active) throw MigrationPlanUnavailable()
                if (!permits()) return false
                migrationTor.store(owner.accountKey, useTor)
            }
        }
        check(migrationTor.get(owner.accountKey) == useTor) { "Migration privacy does not match the reviewed route" }
        return permits()
    }

    private suspend fun confirmSoftwarePlan(
        sdk: OrchardMigrationSdk,
        reviewed: MigrationSchedule,
        owner: MigrationWriteOwner,
        engine: Synchronizer,
        permits: () -> Boolean,
    ): Boolean {
        val ready = committedSchedule ?: commitSoftwarePlan(sdk, reviewed, owner, engine, permits) ?: return false
        committedSchedule = ready
        val ownsPlan = { migrationWrites.currentAccount(owner) != null }
        val canFinish = ownsPlan()
        if (canFinish) {
            finalizeMigrationSchedule.finalizeCommittedSchedule(ready, sdk, owner.accountKey, engine, ownsPlan)
            finalized = true
        }
        return canFinish
    }

    private class PrivateNoteSplitUnavailable : IllegalStateException("The SDK cannot submit this preparation over Tor")

    private fun reviewedSplit(schedule: MigrationSchedule): NoteSplitProposal? =
        (proposeLce.state.value.success as? ReviewProposal.Automatic)?.takeIf { it.schedule === schedule }?.split

    private suspend fun commitSoftwarePlan(
        sdk: OrchardMigrationSdk,
        reviewed: MigrationSchedule,
        owner: MigrationWriteOwner,
        engine: Synchronizer,
        permits: () -> Boolean,
    ): MigrationSchedule? {
        val spendingKey = zashiSpendingKeyDataSource.getZashiSpendingKey()
        val requiresSplit = sdk.isNoteSplitNeeded()
        finalizeMigrationSchedule.requireRunningAnchorEngine(engine)
        val schedule = if (requiresSplit) {
            // The pinned SDK submits this preparation transaction directly.
            if (args.useTor != false) throw PrivateNoteSplitUnavailable()
            val split = checkNotNull(reviewedSplit(reviewed)) { "Review the new split before signing" }
            if (!permits()) return null
            finalizeMigrationSchedule.requireRunningAnchorEngine(engine)
            val result = runCatching { sdk.submitNoteSplit(split, spendingKey) }
                .onFailure { expiredPlan = true }
                .getOrThrow()
            if (result !is TransferResult.Success) {
                failure.value = result
                null
            } else {
                reviewed
            }
        } else {
            check(reviewedSplit(reviewed) == null) { "Review the migration again without a split" }
            reviewed
        }
        // Once a split has been submitted, finish its admitted schedule under the original wallet lock.
        val admitted = if (requiresSplit) migrationWrites.currentAccount(owner) != null else permits()
        return schedule?.takeIf { admitted }?.also { plan ->
            // A replacement can change amounts and timing. Require a new review before signing.
            runCatching { sdk.signAndStoreMigrationSchedule(plan, spendingKey) }
                .onFailure { error ->
                    val reason = error.message.orEmpty()
                    val stale = error is MigrationPlanStaleException ||
                        "StalePlan" in reason || "BoundaryCheckpointMissing" in reason
                    if (requiresSplit || stale) {
                        expiredPlan = true
                    }
                }.getOrThrow()
        }
    }

    private fun onConfirmImmediate(reviewed: ReviewProposal.Immediate) =
        whileApproved { current ->
            val account = checkNotNull(migrationWrites.currentAccount(reviewed.owner)) { "Migration wallet changed" }
            submitProposal.submitMigrationSweep(reviewed.proposal, reviewed.amountZatoshi, account, entryId, current) {
                migrationWrites.currentAccount(reviewed.owner) != null
            }
        }

    private fun onBack() = proposeLce.guardLoading { navigateBack() }

    // System Back also needs to work when proposal creation failed and there is no content.
    fun navigateBack() = leaveReview {
        // Returning to the permission screens would replay a one-use replacement.
        if (args.restartId != null) NavigationCommand.BackToRoot else NavigationCommand.Back
    }

    private fun openActivity(result: TransferResult) {
        val owner = ownerOfAutomaticReview ?: return
        val grant = access.capture() ?: return
        leaveReview {
            if (grant() && failure.value === result && migrationWrites.currentAccount(owner) != null) {
                NavigationCommand.ReplaceAll(listOf(ActivityHistoryArgs))
            } else null
        }
    }

    private fun leaveReview(command: () -> NavigationCommand?) {
        val active = visit ?: return
        visit = null
        closing = active
        val exit = navigationRouter.queueFromVisit(viewModelScope, entryId, { closing === active }) {
            command()?.also { closing = null }
        }
        viewModelScope.launch {
            exit.join()
            // Never revive an approval started before Back, even if the navigator was busy.
            if (closing === active) beginVisit()
        }
    }

    // Even a fresh proposal can use an anchor older than the current tip.
    private fun remainingSeconds(anchor: Long, target: Long): Long {
        val snapshot = timing
        val rateHeight = snapshot.tip ?: anchor
        return estimatedSecondsBetweenHeights(
            maxOf(anchor, rateHeight), target, snapshot.seconds, snapshot.activation, rateHeight
        ).coerceAtLeast(0L)
    }

    private fun scheduledLabel(t: TransferProposal): StringResource {
        val secondsUntil = remainingSeconds(t.anchorHeight, t.nextExecutableAfterHeight)
        return when {
            secondsUntil <= 0 -> stringRes(DesignR.string.migrationTimeline_ready)

            // Shares formatMigrationDuration's resolution rules (minute-level on testnet).
            else -> stringRes(formatMigrationDuration(secondsUntil))
        }
    }

    // Preparations carry no per-item anchorHeight; use the transfers' commit-tip baseline
    // (same origin the transfer labels use).
    private fun scheduledLabelForPrep(
        p: cash.z.ecc.android.sdk.PreparationStep,
        sched: MigrationSchedule,
    ): StringResource {
        val baseline = sched.transfers.minOfOrNull { it.anchorHeight } ?: p.broadcastHeight
        val secondsUntil = remainingSeconds(baseline, p.broadcastHeight)
        return if (secondsUntil <= 0) {
            stringRes(DesignR.string.migrationTimeline_ready)
        } else {
            stringRes(formatMigrationDuration(secondsUntil))
        }
    }

    // "in ~X hours · N steps" — the collapsed "Split Balance" row's subtitle (Figma "PR App
    // Designs Q3'26" node 5207:16023, 2026-08-03). Only non-null with more than one preparation;
    // unlike scheduledLabelForPrep, this never says "Ready now" — the sheet's own per-row time
    // column (see preparationStepTimeLabel) always reads a relative estimate, never a status word.
    private fun preparationsSummarySubtitle(sched: MigrationSchedule): StringResource? {
        val preparations = sched.preparations
        if (preparations.size <= 1) return null
        val first = preparations.minByOrNull { it.broadcastHeight } ?: return null
        val baseline = sched.transfers.minOfOrNull { it.anchorHeight } ?: first.broadcastHeight
        val secondsUntil = remainingSeconds(baseline, first.broadcastHeight)
        return stringRes(
            DesignR.string.migrationTimeline_stepCount,
            preparationStepTimeLabel(secondsUntil),
            preparations.size,
        )
    }

    // The "Show details" sheet's full per-step breakdown — see MigrationPreparationDetails' doc.
    // Only non-null alongside [preparationsSummarySubtitle] (more than one preparation). Nothing
    // has been sent yet at this pre-confirm stage, so isSent/isAwaitingSignature are always false —
    // only a step's own dependencies or timing can produce a non-"Ready to send" status here.
    private fun preparationDetails(
        sched: MigrationSchedule,
        totalAmount: StringResource,
    ): MigrationPreparationDetails? {
        val preparations = sched.preparations
        if (preparations.size <= 1) return null
        val baseline = sched.transfers.minOfOrNull { it.anchorHeight } ?: return null
        val numberById = preparations.mapIndexed { i, p -> p.id to (i + 1) }.toMap()
        return MigrationPreparationDetails(
            stepCount = preparations.size,
            totalAmount = totalAmount,
            steps =
                preparations.mapIndexed { i, p ->
                    val dependsOnNumbers = p.dependsOn.mapNotNull { numberById[it] }.sorted()
                    val secondsUntil = remainingSeconds(baseline, p.broadcastHeight)
                    MigrationPreparationStepDetail(
                        title = preparationStepTitle(i + 1, preparations.size),
                        timeLabel = preparationStepTimeLabel(secondsUntil),
                        statusLabel =
                            preparationStepStatus(
                                isSent = false,
                                isAwaitingSignature = false,
                                dependsOnNumbers = dependsOnNumbers,
                                isDueNow = secondsUntil <= 0,
                            ),
                    )
                },
            onDismiss = {},
        )
    }
}
