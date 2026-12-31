package co.electriccoin.zcash.ui.screen.migration.keystonesign

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.queueFromVisit
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationPlanUnavailable
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.hasCommittedMigration
import co.electriccoin.zcash.ui.common.usecase.isMigrationPausedUntilNetworkUpgrade
import co.electriccoin.zcash.ui.common.usecase.isMigrationWalletTipUnavailable
import co.electriccoin.zcash.ui.common.usecase.requireReviewedMigration
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.addressbook.ADDRESS_MAX_LENGTH
import co.electriccoin.zcash.ui.screen.migration.keystonescan.MigrationKeystoneScanArgs
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.SignKeystoneTransactionState
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.ZashiAccountInfoListItemState
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.design.R as DesignR

class MigrationKeystoneSignVM(
    private val args: MigrationKeystoneSignArgs,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val migrationWrites: MigrationWalletWrites,
    private val pendingSchedule: PendingMigrationScheduleRepository,
    private val pendingKeystonePczts: PendingKeystoneMigrationPcztsRepository,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    private val qrParts = MutableStateFlow<List<String>?>(null)
    private var origin: MigrationWriteOwner? = null
    private var activeRound: SigningRound? = null
    private var build: Job? = null
    private class Visit(val entryId: String) {
        var navigating = false
    }

    private val visits = MutableStateFlow<Visit?>(null)

    internal fun setVisit(entryId: String?) {
        visits.value = entryId?.let(::Visit)
    }

    // A missed delivery leaves the round intact and the same action available for retry.
    private fun navigate(from: Visit?, command: () -> NavigationCommand?) {
        if (from == null || visits.value !== from || from.navigating) return
        from.navigating = true
        var accepted = false
        val delivery = navigationRouter.queueFromVisit(viewModelScope, from.entryId, { visits.value === from }) {
            command().also { accepted = it != null }
        }
        delivery.invokeOnCompletion { if (!accepted) from.navigating = false }
    }

    private var dismissed = false
    private val expired = MutableStateFlow(false)
    private val closed get() = dismissed || expired.value
    private val qrFrameIndex = MutableStateFlow(0)

    // (0-based round index, total round count) for the batch currently being signed — null until
    // the first buildBatch() succeeds. totalRounds is always >= 1 once non-null.
    private val roundInfo = MutableStateFlow<Pair<Int, Int>?>(null)

    internal val failureSheet = MutableStateFlow<MigrationTransferFailureState?>(null)
    internal val visibleFailure = combine(visits, failureSheet) { visit, sheet ->
        if (visit == null || sheet == null) return@combine null
        fun allowed() = visits.value === visit && failureSheet.value === sheet && !visit.navigating
        sheet.copy(
            onRetry = sheet.onRetry?.let { retry -> { if (allowed()) retry() } },
            onDismiss = { if (allowed()) sheet.onDismiss() },
        )
    }

    init {
        buildBatch()
    }

    // Builds (or, when resuming round > 0 of a multi-round batch, reuses) the unsigned split (if
    // needed) + schedule PCZTs, then builds the animated QR for *this round's* slice only — see
    // KeystoneBatchChunking.kt and MigrationSdk.kt's buildKeystoneSignBatchQrParts doc. A batch
    // too large for one round's KeystoneSigningRoundBudget (see sdk.keystoneSigningRoundBudget()/
    // KeystoneBatchChunking.kt) is split across multiple sign/scan round trips;
    // MigrationKeystoneScanVM advances pendingKeystonePczts.roundIndex and replaces the round with a
    // fresh instance of this screen for each subsequent round. Retains the unsigned originals (via
    // pendingKeystonePczts) so the scan screen can match the device's signatures back to them once
    // scanned, and so a resumed round never rebuilds (and thereby diverges from) PCZTs an earlier
    // round already got signatures for.
    private fun buildBatch() {
        if (closed || build?.isActive == true) return
        build = viewModelScope.launch {
            runCatching {
                val round = activeRound ?: initialRound() ?: return@runCatching null
                if (!isCurrent(round)) throw MigrationPlanUnavailable()
                val caller = coroutineContext.job
                migrationWrites.mutate(round.owner) { sdk -> buildRound(sdk, round, caller) }
            }.onSuccess { result ->
                if (closed) return@onSuccess
                if (result == null) {
                    if (activeRound != null) expireRound()
                } else {
                    val (parts, roundIndex, totalRounds) = result
                    qrFrameIndex.value = 0
                    qrParts.value = parts
                    roundInfo.value = roundIndex to totalRounds
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                if (!closed) showPreparationFailure(error)
            }
        }
    }

    private suspend fun initialRound(): SigningRound? {
        // Bind loading controls to the exact plan before the first suspending lookup.
        val owner = checkNotNull(migrationWrites.captureSelected())
        origin = owner
        viewModelScope.launch {
            migrationWrites.observeCurrent(owner).collect { if (!it) expireRound() }
        }
        val schedule = pendingSchedule.peek(owner.accountKey) ?: return null
        val round = SigningRound(owner, schedule, pendingKeystonePczts.get(owner.accountKey))
        activeRound = round
        if (getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId() != owner.accountKey) {
            throw MigrationPlanUnavailable()
        }
        return round
    }

    private fun showPreparationFailure(error: Throwable) {
        if (error is MigrationPlanUnavailable || activeRound == null) {
            expireRound()
            return
        }
        lateinit var sheet: MigrationTransferFailureState
        sheet = MigrationTransferFailureState(
            message = stringRes(
                when {
                    error.isMigrationPausedUntilNetworkUpgrade() -> DesignR.string.migrationUpgradePaused_message
                    error.isMigrationWalletTipUnavailable() -> DesignR.string.migrationTipUnavailable_message
                    else -> DesignR.string.migrationKeystoneSign_prepareErrorMessage
                }
            ),
            onRetry = { if (failureSheet.compareAndSet(sheet, null)) buildBatch() },
            // Leave the failed screen without rejecting signatures from earlier rounds.
            onDismiss = {
                navigate(visits.value) {
                    if (!failureSheet.compareAndSet(sheet, null)) return@navigate null
                    activeRound?.takeIf(::isCurrent)?.let { it.pczts?.returnedPlan = it.schedule }
                    reject(null)
                }
            },
        )
        failureSheet.value = sheet
    }

    private val combinedState: Flow<SignKeystoneTransactionState?> =
        combine(
            getSelectedWalletAccount.observe().combine(visits) { account, visit -> account to visit },
            qrParts,
            qrFrameIndex,
            roundInfo,
            expired,
        ) { (account, visit), parts, frameIndex, round, unavailable ->
            if (unavailable || dismissed) return@combine null
            if (origin?.let { migrationWrites.currentAccount(it) == null } == true) {
                expireRound()
                return@combine null
            }
            val accountKeyId = account?.sdkAccount?.accountUuid?.toStorageKeyId()
            if (account == null || accountKeyId == null || visit == null) return@combine null
            if (pendingSchedule.peek(accountKeyId) == null) {
                expireRound()
                return@combine null
            }
            // Only surfaced for a migration too large for one Keystone QR round trip — invisible
            // (empty suffix) in the common single-round case.
            val roundSuffix =
                round
                    ?.let { (index, total) ->
                        if (total > 1) {
                            stringRes(DesignR.string.migrationKeystoneSign_roundSuffix, index + 1, total)
                        } else {
                            stringRes("")
                        }
                    }
                    ?: stringRes("")
            val displayed = activeRound?.takeIf { it.owner.accountKey == accountKeyId }
            SignKeystoneTransactionState(
                barTitle = stringRes(DesignR.string.migrationKeystoneSign_barTitle),
                title = stringRes(DesignR.string.migrationKeystoneSign_scanWithKeystone, roundSuffix),
                subtitle = stringRes(DesignR.string.migrationKeystoneSign_subtitle),
                accountInfo =
                    ZashiAccountInfoListItemState(
                        icon = account.icon,
                        title = account.name,
                        subtitle = stringRes("${account.unifiedAddress.take(ADDRESS_MAX_LENGTH)}..."),
                    ),
                badgeText = stringRes(DesignR.string.migrationKeystoneSign_badgeHardware),
                generateNextQrCode = {
                    if (!parts.isNullOrEmpty() && displayed != null && canUse(displayed)) {
                        qrFrameIndex.value = (frameIndex + 1) % parts.size
                    }
                },
                qrData = parts?.getOrNull(frameIndex),
                positiveButton =
                    ButtonState(
                        text = stringRes(DesignR.string.migrationKeystoneSign_getSignature),
                        isEnabled = !parts.isNullOrEmpty() && displayed != null,
                        onClick = {
                            if (!parts.isNullOrEmpty() && displayed != null) {
                                navigate(visit) {
                                    if (canUse(displayed)) displayed.scan(args.mode) else null
                                }
                            }
                        }
                    ),
                negativeButton = ButtonState(
                    text = stringRes(DesignR.string.migrationKeystoneSign_reject),
                    onClick = { navigate(visit) { reject(displayed) } },
                ),
                onBack = { navigate(visit) { reject(displayed) } },
            )
        }

    val state: StateFlow<SignKeystoneTransactionState?> =
        combinedState.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(
                stopTimeoutMillis = ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds,
                replayExpirationMillis = 0,
            ),
            initialValue = null,
        )

    private fun reject(displayed: SigningRound?): NavigationCommand? {
        // QR preparation can finish between pressing Back and delivery.
        val current = activeRound?.takeIf { it.attempt === displayed?.attempt && canUse(it) }
        if (dismissed || (displayed != null && current == null)) return null
        dismissed = true
        build?.cancel()
        if (current != null && pendingSchedule.clearIfCurrent(current.owner.accountKey, current.schedule)) {
            current.pczts?.let { pendingKeystonePczts.clearIfCurrent(current.owner.accountKey, it) }
        }
        return NavigationCommand.Back
    }

    private fun canUse(round: SigningRound): Boolean {
        if (activeRound !== round) return false
        val current = isCurrent(round)
        if (!current) expireRound()
        return current
    }

    private fun isCurrent(round: SigningRound): Boolean =
        !closed && activeRound === round && migrationWrites.currentAccount(round.owner) != null &&
            pendingSchedule.peek(round.owner.accountKey) === round.schedule &&
            pendingKeystonePczts.get(round.owner.accountKey) === round.pczts

    private data class SigningRound(
        val owner: MigrationWriteOwner,
        val schedule: MigrationSchedule,
        val pczts: PendingKeystoneMigrationPczts?,
        val attempt: Any = Any(),
    ) {
        fun scan(mode: co.electriccoin.zcash.ui.common.model.migration.MigrationMode): NavigationCommand {
            val route = MigrationKeystoneScanArgs(mode, pczts?.scanId, owner.walletGeneration, owner.selectionRevision)
            return NavigationCommand.Forward(listOf(route))
        }
    }

    private fun expireRound() {
        if (dismissed || !expired.compareAndSet(false, true)) return
        build?.cancel()
        qrParts.value = null
        failureSheet.value = MigrationTransferFailureState(
            message = stringRes(DesignR.string.restartMigration_expired),
            onRetry = null,
            onDismiss = { navigate(visits.value) { reject(null) } },
        )
    }

    private suspend fun buildRound(
        sdk: OrchardMigrationSdk,
        round: SigningRound,
        caller: Job,
    ): Triple<List<String>, Int, Int> {
        val (owner, sched, existing) = round
        val accountKeyId = owner.accountKey
        fun requireCurrentRound() {
            if (!caller.isActive) throw CancellationException("Migration signing cancelled")
            if (!isCurrent(round)) throw MigrationPlanUnavailable()
        }
        requireCurrentRound()
        if (sdk.hasCommittedMigration()) sdk.requireReviewedMigration(sched)
        requireCurrentRound()
        val splitUnsignedPczt: ByteArray?
        val prepUnsignedPczts: List<Pair<Long, ByteArray>>
        val transferUnsignedPczts: List<Pair<Long, ByteArray>>
        val roundIndex: Int
        val accumulatedSplitSigned: ByteArray?
        val accumulatedPrepSigned: List<Pair<Long, ByteArray>>
        val accumulatedTransferSigned: List<Pair<Long, ByteArray>>
        if (existing != null) {
            splitUnsignedPczt = existing.splitUnsignedPczt
            prepUnsignedPczts = existing.prepUnsignedPczts
            transferUnsignedPczts = existing.transferUnsignedPczts
            roundIndex = existing.roundIndex
            accumulatedSplitSigned = existing.accumulatedSplitSigned
            accumulatedPrepSigned = existing.accumulatedPrepSigned
            accumulatedTransferSigned = existing.accumulatedTransferSigned
        } else {
            // Only the reviewed split and schedule share the approved SDK plan.
            val splitProposal = pendingSchedule.reviewedSplit(accountKeyId, sched)
            if (sdk.isNoteSplitNeeded() != (splitProposal != null)) throw MigrationPlanUnavailable()
            requireCurrentRound()
            if (splitProposal != null) {
                splitUnsignedPczt = sdk.createUnsignedNoteSplitPczt(splitProposal).toByteArray()
                requireCurrentRound()
                // The WHOLE note-split tree is built (and pre-signable) at commit — every
                // preparation beyond the first layer-0 split joins the batch here; only
                // that first split keeps the immediate-broadcast storeSignedNoteSplitPczt
                // path (2026-07-30 finding: these used to be silently dropped and stayed
                // AwaitingSignature forever).
                prepUnsignedPczts =
                    sdk
                        .createUnsignedPreparationPczts(sched)
                        .filterNot { it.layer == 0 && it.index == 0 }
                        .map { it.id to it.pczt.toByteArray() }
                requireCurrentRound()
                transferUnsignedPczts =
                    sdk
                        .createUnsignedTransferPczts(sched)
                        .map { it.first to it.second.toByteArray() }
            } else {
                splitUnsignedPczt = null
                prepUnsignedPczts =
                    sdk.createUnsignedPreparationPczts(sched).map { it.id to it.pczt.toByteArray() }
                requireCurrentRound()
                transferUnsignedPczts =
                    sdk.createUnsignedTransferPczts(sched).map { it.first to it.second.toByteArray() }
            }
            roundIndex = 0
            accumulatedSplitSigned = null
            accumulatedPrepSigned = emptyList()
            accumulatedTransferSigned = emptyList()
        }

        requireCurrentRound()
        val roundBudget = sdk.keystoneSigningRoundBudget()
        requireCurrentRound()
        val slice =
            keystoneBatchRoundSlice(
                roundIndex = roundIndex,
                hasSplit = splitUnsignedPczt != null,
                prepCount = prepUnsignedPczts.size,
                transferCount = transferUnsignedPczts.size,
                budget = roundBudget,
            )
        val splitForRound = if (slice.includeSplit) splitUnsignedPczt else null
        val prepsForRound = prepUnsignedPczts.slice(slice.prepRange)
        val transfersForRound = transferUnsignedPczts.slice(slice.transferRange)
        val requestId = randomRequestId()
        val parts =
            sdk.buildKeystoneSignBatchQrParts(
                requestId = requestId,
                splitUnsignedPczt = splitForRound?.let(::Pczt),
                // Extra preparations ride ahead of the transfers — the device signs PCZTs
                // kind-agnostically; ScanVM splits the response back by the same counts.
                transferUnsignedPczts = (prepsForRound + transfersForRound).map { Pczt(it.second) },
                maxFragmentLen = MAX_FRAGMENT_LEN,
            )
        requireCurrentRound()
        check(parts.isNotEmpty() && parts.none { it.isBlank() })
        val pczts = PendingKeystoneMigrationPczts(
            requestId = requestId,
            splitUnsignedPczt = splitUnsignedPczt,
            prepUnsignedPczts = prepUnsignedPczts,
            transferUnsignedPczts = transferUnsignedPczts,
            roundIndex = roundIndex,
            accumulatedSplitSigned = accumulatedSplitSigned,
            accumulatedPrepSigned = accumulatedPrepSigned,
            accumulatedTransferSigned = accumulatedTransferSigned,
        )
        pendingKeystonePczts.set(accountKeyId, pczts)
        activeRound = round.copy(pczts = pczts)
        val totalRounds =
            keystoneBatchTotalRounds(
                hasSplit = splitUnsignedPczt != null,
                prepCount = prepUnsignedPczts.size,
                transferCount = transferUnsignedPczts.size,
                budget = roundBudget,
            )
        return Triple(parts, roundIndex, totalRounds)
    }

    companion object {
        // Conservative default fragment length for the animated multi-part QR — matches the
        // `keystone-sdk-android` AAR's own default (unused here directly, but a reasonable
        // reference point since Keystone devices are the same physical scan target either way).
        private const val MAX_FRAGMENT_LEN = 150

        // A UUID is two 64-bit longs.
        private const val UUID_BYTE_LENGTH = 16

        private fun randomRequestId(): ByteArray {
            val uuid = UUID.randomUUID()
            return ByteBuffer
                .allocate(UUID_BYTE_LENGTH)
                .putLong(uuid.mostSignificantBits)
                .putLong(uuid.leastSignificantBits)
                .array()
        }
    }
}
