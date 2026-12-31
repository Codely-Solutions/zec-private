package co.electriccoin.zcash.ui.screen.migration.keystonescan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.queueFromVisit
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwarePolicy
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwareVersion
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.toKeystoneFwVersion
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.isMigrationPausedUntilNetworkUpgrade
import co.electriccoin.zcash.ui.common.usecase.isMigrationWalletTipUnavailable
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.keystonesign.MigrationKeystoneSignArgs
import co.electriccoin.zcash.ui.screen.migration.keystonesign.keystoneBatchRoundSlice
import co.electriccoin.zcash.ui.screen.migration.keystonesign.keystoneBatchTotalRounds
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledArgs
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.scankeystone.model.ScanKeystoneState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import co.electriccoin.zcash.ui.design.R as DesignR

class MigrationKeystoneScanVM(
    private val access: AppAccessSession,
    private val args: MigrationKeystoneScanArgs,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val pendingSchedule: PendingMigrationScheduleRepository,
    private val pendingKeystonePczts: PendingKeystoneMigrationPcztsRepository,
    private val navigationRouter: NavigationRouter,
    private val migrationWrites: MigrationWalletWrites,
) : ViewModel() {
    val validationState = MutableStateFlow(ScanValidationState.NONE)

    val state =
        MutableStateFlow(
            ScanKeystoneState(
                progress = null,
                message = stringRes(DesignR.string.migrationKeystoneScan_instructions),
            )
        )

    val failureSheet = MutableStateFlow<MigrationTransferFailureState?>(null)

    private class Visit(val entryId: String)
    private val visits = MutableStateFlow<Visit?>(null)
    private val visit get() = visits.value
    internal val visibleFailure = combine(visits, failureSheet) { from, sheet ->
        if (from == null || sheet == null) return@combine null
        fun allowed() = visit === from && failureSheet.value === sheet
        sheet.copy(
            onRetry = sheet.onRetry?.let { retry -> { if (allowed()) retry() } },
            onDismiss = { if (allowed()) sheet.onDismiss() },
        )
    }

    private var closing: Visit? = null

    internal fun beginVisit(entryId: String) {
        closing = null
        visits.value = Visit(entryId)
    }

    internal fun endVisit() {
        visits.value = null
        closing = null
    }

    private var isProcessing = false
    private var hasResetDecoder = false
    private var expired = false
    private val origin = migrationWrites.captureSelected()?.takeIf {
        it.walletGeneration == args.generation && it.selectionRevision == args.revision &&
            args.scanId != null && pendingKeystonePczts.get(it.accountKey)?.scanId == args.scanId
    }

    init {
        if (origin == null) expireRound() else viewModelScope.launch {
            migrationWrites.observeCurrent(origin).collect { if (!it) expireRound() }
        }
    }

    // "cypherpunk" 3.0.2 is the first Keystone firmware that supports migration batch signing at
    // all — older firmware either can't sign the batch correctly or won't report a version, and
    // both cases must block broadcast, not silently proceed.
    private val requiredFirmware = KeystoneFirmwareVersion(displayMajor = 3, minor = 0, build = 2)

    // Native decoder, signing and wallet storage failures have no common SDK exception type.
    @Suppress("TooGenericExceptionCaught")
    fun onScanned(result: String) {
        val started = visit?.takeUnless { isProcessing || failureSheet.value != null } ?: return
        val unlocked = access.capture() ?: return
        val current = { visit === started && unlocked() }
        isProcessing = true
        viewModelScope.launch {
            var handedOff = false
            try {
                handedOff = processFrame(started, current, result)
            } catch (e: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (!current()) return@launch
                showFailure(e)
            } finally {
                isProcessing = handedOff
                if (!handedOff && current() && lostOwner) expireRound()
                if (!handedOff && (!current() || failureSheet.value != null)) {
                    hasResetDecoder = false
                    state.update { it.copy(progress = null) }
                }
            }
        }
    }

    private suspend fun processFrame(
        started: Visit,
        current: () -> Boolean,
        result: String,
    ): Boolean = run handoff@{
        val owner = origin ?: return@handoff false
        if (!current() || lostOwner) return@handoff false
        val accountKeyId = owner.accountKey
        val sched = pendingSchedule.peek(accountKeyId)
        val pending = pendingKeystonePczts.get(accountKeyId)
        if (sched == null || pending == null) {
            // Edge case only (e.g. process death mid-flow) — bounce back to Confirm Transfer
            // Plan, which will propose a fresh schedule.
            onBack()
            return@handoff false
        }
        val sdk = checkNotNull(getOrchardMigrationSdk.fromHydratedAccounts(accountKeyId))
        val permitted = { current() && !lostOwner }
        if (!permitted()) return@handoff false
        val data = decode(sdk, pending, result, permitted) ?: return@handoff false
        val (signedRound, next) = signRound(sdk, pending, data)
        // Keep the old round until the scanner actually hands off the signed response.
        val delivered = migrationWrites.updateForOwner(owner) {
            navigationRouter.deliverFromVisit(started.entryId, permitted) {
                if (pendingSchedule.peek(accountKeyId) === sched &&
                    pendingKeystonePczts.get(accountKeyId) === pending
                ) {
                    pendingKeystonePczts.set(accountKeyId, signedRound)
                    next
                } else null
            }
        }
        if (!delivered && permitted()) showFailure(null)
        delivered
    }

    // Unrelated QR frames and incomplete responses are normal while scanning.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun decode(
        sdk: OrchardMigrationSdk,
        pending: PendingKeystoneMigrationPczts,
        result: String,
        permitted: () -> Boolean,
    ): ByteArray? {
        if (!hasResetDecoder) {
            sdk.resetKeystoneSignBatchDecoder()
            hasResetDecoder = true
        }
        val decoded = try {
            sdk.decodeKeystoneSignBatchPart(result, pending.requestId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (decoded == null || !permitted()) return null
        state.update { it.copy(progress = decoded.progress) }
        return decoded.data?.takeIf {
            decoded.complete && (pending.roundIndex > 0 || supported(decoded.firmwareVersion))
        }
    }

    private fun supported(version: ByteArray?): Boolean {
        val outcome = KeystoneFirmwarePolicy.evaluate(version?.toKeystoneFwVersion(), requiredFirmware)
        if (outcome == KeystoneFirmwarePolicy.Outcome.OK) return true
        failureSheet.value = MigrationTransferFailureState(
            message = stringRes(DesignR.string.migrationKeystoneScan_firmwareUnsupported),
            onRetry = null,
            onDismiss = ::onBack,
        )
        return false
    }

    private suspend fun signRound(
        sdk: OrchardMigrationSdk,
        pending: PendingKeystoneMigrationPczts,
        data: ByteArray,
    ): Pair<PendingKeystoneMigrationPczts, NavigationCommand> {
        // This round's slice only — the scanned response covers exactly what buildBatch()
        // built for pending.roundIndex, not the whole (possibly multi-round) batch.
        val roundBudget = sdk.keystoneSigningRoundBudget()
        val slice =
            keystoneBatchRoundSlice(
                roundIndex = pending.roundIndex,
                hasSplit = pending.splitUnsignedPczt != null,
                prepCount = pending.prepUnsignedPczts.size,
                transferCount = pending.transferUnsignedPczts.size,
                budget = roundBudget,
            )
        val prepsForRound = pending.prepUnsignedPczts.slice(slice.prepRange)
        val transfersForRound = pending.transferUnsignedPczts.slice(slice.transferRange)
        val splitForRound = if (slice.includeSplit) pending.splitUnsignedPczt else null

        val signed =
            sdk.applyKeystoneBatchSignatures(
                splitUnsignedPczt = splitForRound?.let(::Pczt),
                // Same [preps..., transfers...] order the sign screen built the QR with — the
                // response list aligns positionally, split back by the same counts below.
                transferUnsignedPczts = (prepsForRound + transfersForRound).map { Pczt(it.second) },
                batchSignResponse = data,
            )

        check(signed.transferSignedPczts.size == prepsForRound.size + transfersForRound.size)
        check((signed.splitSignedPczt != null) == (splitForRound != null))
        val accumulatedSplitSigned = signed.splitSignedPczt?.toByteArray() ?: pending.accumulatedSplitSigned
        val signedPreps = signed.transferSignedPczts.take(prepsForRound.size).map { it.toByteArray() }
        val signedTransfers = signed.transferSignedPczts.drop(prepsForRound.size).map { it.toByteArray() }
        val accumulatedPrepSigned =
            pending.accumulatedPrepSigned +
                prepsForRound.map { it.first }.zip(signedPreps)
        val accumulatedTransferSigned =
            pending.accumulatedTransferSigned +
                transfersForRound.map { it.first }.zip(signedTransfers)

        val totalRounds =
            keystoneBatchTotalRounds(
                hasSplit = pending.splitUnsignedPczt != null,
                prepCount = pending.prepUnsignedPczts.size,
                transferCount = pending.transferUnsignedPczts.size,
                budget = roundBudget,
            )
        val signedRound = pending.copy(
            roundIndex = pending.roundIndex + 1,
            accumulatedSplitSigned = accumulatedSplitSigned,
            accumulatedPrepSigned = accumulatedPrepSigned,
            accumulatedTransferSigned = accumulatedTransferSigned,
        )
        // Retire both screens. Back must never redisplay an already signed round.
        val next = if (signedRound.roundIndex < totalRounds) MigrationKeystoneSignArgs(args.mode)
            else MigrationScheduledArgs
        return signedRound to NavigationCommand.ReplaceFrom(MigrationKeystoneSignArgs::class, listOf(next))
    }

    private fun showFailure(e: Exception?) {
        if (e != null) migrationLog("MigrationKeystoneScanVM: scan failed (${e.javaClass.simpleName})")
        failureSheet.update {
            MigrationTransferFailureState(
                message =
                    when {
                        e.isMigrationPausedUntilNetworkUpgrade() -> {
                            stringRes(DesignR.string.migrationUpgradePaused_message)
                        }

                        e.isMigrationWalletTipUnavailable() -> {
                            stringRes(DesignR.string.migrationTipUnavailable_message)
                        }

                        else -> {
                            stringRes(DesignR.string.migrationKeystoneScan_errorMessage)
                        }
                    },
                onRetry = { failureSheet.value = null },
                onDismiss = ::onBack,
            )
        }
    }

    private fun expireRound() {
        expired = true
        hasResetDecoder = false
        state.update { it.copy(progress = null) }
        failureSheet.value = MigrationTransferFailureState(
            message = stringRes(DesignR.string.restartMigration_expired),
            onRetry = null,
            onDismiss = ::onBack,
        )
    }

    private val lostOwner
        get() = expired || origin == null || migrationWrites.currentAccount(origin) == null ||
            pendingKeystonePczts.get(origin.accountKey)?.scanId != args.scanId

    fun onBack() {
        val started = visit ?: return
        closing = started
        visits.value = null
        val exit = navigationRouter.queueFromVisit(viewModelScope, started.entryId, { closing === started }) {
            closing = null
            failureSheet.value = null
            if (lostOwner) NavigationCommand.BackToRoot else NavigationCommand.Back
        }
        viewModelScope.launch {
            exit.join()
            // A timed-out exit permits a fresh attempt without reviving the old scan.
            if (closing === started) beginVisit(started.entryId)
        }
    }
}
