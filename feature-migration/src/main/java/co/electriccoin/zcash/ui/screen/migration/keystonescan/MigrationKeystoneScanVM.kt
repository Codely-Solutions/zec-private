package co.electriccoin.zcash.ui.screen.migration.keystonescan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwarePolicy
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwareVersion
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.toKeystoneFwVersion
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPczts
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.isMigrationPausedUntilNetworkUpgrade
import co.electriccoin.zcash.ui.common.usecase.isMigrationWalletTipUnavailable
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.migration.keystonesign.MigrationKeystoneSignArgs
import co.electriccoin.zcash.ui.screen.migration.keystonesign.keystoneBatchRoundSlice
import co.electriccoin.zcash.ui.screen.migration.keystonesign.keystoneBatchTotalRounds
import co.electriccoin.zcash.ui.screen.migration.scheduled.MigrationScheduledArgs
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.scankeystone.model.ScanKeystoneState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.design.R as DesignR

class MigrationKeystoneScanVM(
    private val args: MigrationKeystoneScanArgs,
    private val getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val pendingSchedule: PendingMigrationScheduleRepository,
    private val pendingKeystonePczts: PendingKeystoneMigrationPcztsRepository,
    private val navigationRouter: NavigationRouter,
    private val sourceEntryId: String? = null,
    private val walletActionAccess: WalletActionAccess,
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

    @OptIn(ExperimentalCoroutinesApi::class)
    val isScanReady = getSelectedWalletAccount.observe()
        .flatMapLatest { account ->
            val key = account?.sdkAccount?.accountUuid?.toStorageKeyId() ?: return@flatMapLatest flowOf(null)
            if (args.accountKeyId != null && args.accountKeyId != key) {
                flowOf(false)
            } else {
                pendingKeystonePczts.observeBatch(key).map { batch ->
                    pendingSchedule.peek(key) != null && batch?.isFullySigned == false
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)

    val activeEntry get() = navigationRouter.activeEntry

    private var isProcessing = false
    private var decoderSession: DecoderSession? = null
    private var failureCanNavigate: (() -> Boolean)? = null

    // "cypherpunk" 3.0.2 is the first Keystone firmware that supports migration batch signing at
    // all — older firmware either can't sign the batch correctly or won't report a version, and
    // both cases must block broadcast, not silently proceed.
    private val requiredFirmware = KeystoneFirmwareVersion(displayMajor = 3, minor = 0, build = 2)

    init {
        if (sourceEntryId != null) {
            viewModelScope.launch {
                activeEntry.map { entry ->
                    entry?.takeIf { it.id == sourceEntryId && it.hostResumed }?.foregroundActivation
                }.distinctUntilChanged().drop(1).collect {
                    decoderSession = null
                    state.update { it.copy(progress = null) }
                    failureSheet.value = null
                    failureCanNavigate = null
                }
            }
        }
    }

    fun onScanned(result: String, origin: ActiveNavigationEntry? = null) {
        val ownsVisit = {
            sourceEntryId == null || (origin != null && origin.id == sourceEntryId && origin.hostResumed &&
                navigationRouter.isAtActivation(origin, continuousForeground = true))
        }
        if (isProcessing || !ownsVisit()) return
        isProcessing = true
        viewModelScope.launch {
            var attempt: ScanAttempt? = null
            var advanced = false
            try {
                runCatching {
                    val captured = captureScan(ownsVisit)
                    attempt = captured
                    if (captured != null && captured.isAllowed()) {
                        advanced = acceptFrame(result, origin?.foregroundActivation, captured)
                    }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    migrationLog("MigrationKeystoneScanVM: scan failed (${error.javaClass.simpleName}).")
                    val isCurrent = attempt?.isAllowed ?: ownsVisit
                    if (isCurrent()) showFailure(error.scanFailureMessage(), isCurrent)
                }
            } finally {
                isProcessing = advanced
            }
        }
    }

    private suspend fun captureScan(ownsVisit: () -> Boolean): ScanAttempt? {
        val account = getSelectedWalletAccount()
        val accountKeyId = account.sdkAccount.accountUuid.toStorageKeyId()
        check(args.accountKeyId == null || args.accountKeyId == accountKeyId) {
            "The scan belongs to a different account"
        }
        val schedule = pendingSchedule.review(accountKeyId)
        val pending = pendingKeystonePczts.get(accountKeyId)
        if (schedule == null || pending == null) {
            navigationRouter.stageResultFrom(sourceEntryId, ownsVisit) { NavigationCommand.BackToRoot }
            return null
        }
        return walletActionAccess.capture(account)?.let { canOperate ->
            ScanAttempt(accountKeyId, pending) {
                pendingSchedule.review(accountKeyId) === schedule &&
                    pendingKeystonePczts.peek(accountKeyId) === pending && canOperate() && ownsVisit()
            }
        }
    }

    private suspend fun acceptFrame(
        frame: String,
        visit: Long?,
        attempt: ScanAttempt,
    ): Boolean {
        val pending = attempt.pending
        if (pending.isFullySigned) {
            return openAfterSigning(MigrationScheduledArgs(attempt.accountKeyId), attempt.isAllowed)
        }
        val sdk = decoderFor(attempt, visit)
        val decoded = sdk?.let { decodeFrame(it, frame, pending.requestId) }
        return if (sdk != null && decoded != null && attempt.isAllowed()) {
            state.update { it.copy(progress = decoded.progress) }
            val data = decoded.data
            if (decoded.complete && data != null) {
                decoderSession = null
                acceptsFirmware(pending.roundIndex, decoded.firmwareVersion, attempt.isAllowed) &&
                    advanceRound(attempt, sdk, data).also { advanced ->
                        if (!advanced && attempt.isAllowed()) state.update { it.copy(progress = null) }
                    }
            } else {
                false
            }
        } else {
            false
        }
    }

    private fun acceptsFirmware(round: Int, version: ByteArray?, ownsVisit: () -> Boolean): Boolean {
        // Every round comes from the same device. Check its firmware on the first response.
        if (round != 0) return true
        val detected = version?.toKeystoneFwVersion()
        val outcome = KeystoneFirmwarePolicy.evaluate(detected, requiredFirmware)
        migrationLog("MigrationKeystoneScanVM: detected Keystone firmware ${detected ?: "none"} -> $outcome")
        if (outcome != KeystoneFirmwarePolicy.Outcome.OK) {
            showFailure(
                stringRes(DesignR.string.migrationKeystoneScan_firmwareUnsupported),
                ownsVisit,
                backOnRetry = true,
            )
        }
        return outcome == KeystoneFirmwarePolicy.Outcome.OK
    }

    private suspend fun advanceRound(attempt: ScanAttempt, sdk: OrchardMigrationSdk, data: ByteArray): Boolean {
        val pending = attempt.pending
        val roundBudget = sdk.keystoneSigningRoundBudget()
        val slice = keystoneBatchRoundSlice(
            roundIndex = pending.roundIndex,
            hasSplit = pending.splitUnsignedPczt != null,
            prepCount = pending.prepUnsignedPczts.size,
            transferCount = pending.transferUnsignedPczts.size,
            budget = roundBudget,
        )
        val prepsForRound = pending.prepUnsignedPczts.slice(slice.prepRange)
        val transfersForRound = pending.transferUnsignedPczts.slice(slice.transferRange)
        val splitForRound = if (slice.includeSplit) pending.splitUnsignedPczt else null
        if (!attempt.isAllowed()) return false
        val signed = sdk.applyKeystoneBatchSignatures(
            splitUnsignedPczt = splitForRound?.let(::Pczt),
            // The response follows the order used when building the device's QR.
            transferUnsignedPczts = (prepsForRound + transfersForRound).map { Pczt(it.second) },
            batchSignResponse = data,
        )
        migrationLog(
            "KeystoneScan: round ${pending.roundIndex} signatures applied " +
                "(split=${signed.splitSignedPczt != null}, preps=${prepsForRound.size}, " +
                "transfers=${transfersForRound.size})"
        )

        val signedPreps = signed.transferSignedPczts.take(prepsForRound.size).map { it.toByteArray() }
        val signedTransfers = signed.transferSignedPczts.drop(prepsForRound.size).map { it.toByteArray() }
        val totalRounds = keystoneBatchTotalRounds(
            hasSplit = pending.splitUnsignedPczt != null,
            prepCount = pending.prepUnsignedPczts.size,
            transferCount = pending.transferUnsignedPczts.size,
            budget = roundBudget,
        )
        val nextRound = pending.roundIndex + 1
        val fullySigned = nextRound >= totalRounds
        val nextBatch = pending.copy(
            roundIndex = nextRound,
            accumulatedSplitSigned = signed.splitSignedPczt?.toByteArray() ?: pending.accumulatedSplitSigned,
            accumulatedPrepSigned = pending.accumulatedPrepSigned + prepsForRound.map { it.first }.zip(signedPreps),
            accumulatedTransferSigned = pending.accumulatedTransferSigned +
                transfersForRound.map { it.first }.zip(signedTransfers),
            isFullySigned = fullySigned,
        )
        val nextRoute = if (fullySigned) {
            MigrationScheduledArgs(attempt.accountKeyId)
        } else {
            MigrationKeystoneSignArgs(args.mode, attempt.accountKeyId)
        }
        return openAfterSigning(nextRoute, attempt.isAllowed) {
            pendingKeystonePczts.set(attempt.accountKeyId, nextBatch)
        }
    }

    private suspend fun decoderFor(attempt: ScanAttempt, visit: Long?): OrchardMigrationSdk? {
        decoderSession?.let { session ->
            val sameBatch = session.visit == visit && session.pending === attempt.pending
            if (sameBatch && session.canScan() && attempt.isAllowed()) {
                return session.sdk
            }
        }
        decoderSession = null
        state.update { it.copy(progress = null) }
        val sdk = checkNotNull(getOrchardMigrationSdk(attempt.accountKeyId)) { "Migration account is unavailable" }
        return if (attempt.isAllowed()) {
            sdk.resetKeystoneSignBatchDecoder()
            sdk.takeIf { attempt.isAllowed() }?.also {
                decoderSession = DecoderSession(visit, attempt.pending, sdk, attempt.isAllowed)
            }
        } else {
            null
        }
    }

    private fun showFailure(message: StringResource, canNavigate: () -> Boolean, backOnRetry: Boolean = false) {
        if (failureSheet.value?.message == message && failureCanNavigate?.invoke() == true) return
        lateinit var sheet: MigrationTransferFailureState
        fun dismiss(goBack: Boolean) {
            if (failureSheet.compareAndSet(sheet, null)) {
                failureCanNavigate = null
                if (goBack) navigationRouter.stageResultFrom(sourceEntryId, canNavigate) { NavigationCommand.Back }
            }
        }
        sheet = MigrationTransferFailureState(
            message = message,
            onRetry = { dismiss(backOnRetry) },
            onDismiss = { dismiss(true) },
        )
        failureCanNavigate = canNavigate
        failureSheet.value = sheet
    }

    private suspend fun openAfterSigning(
        route: Any,
        canCompleteScan: () -> Boolean,
        advanceBatch: () -> Unit = {},
    ) = navigationRouter.commitFrom(sourceEntryId, canCompleteScan) {
        advanceBatch()
        NavigationCommand.ReplaceFrom(MigrationKeystoneSignArgs::class, listOf(route))
    }

    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }

    fun onBack(visit: ActiveNavigationEntry?, returnHome: Boolean = false) {
        val command = if (returnHome) NavigationCommand.BackToRoot else NavigationCommand.Back
        navigationRouter.stageResultFrom(sourceEntryId, isStillAllowed = {
            sourceEntryId == null || (visit?.id == sourceEntryId &&
                navigationRouter.isAtActivation(visit, continuousForeground = true))
        }) { command }
    }

    private class ScanAttempt(
        val accountKeyId: String,
        val pending: PendingKeystoneMigrationPczts,
        val isAllowed: () -> Boolean,
    )

    private class DecoderSession(
        val visit: Long?,
        val pending: PendingKeystoneMigrationPczts,
        val sdk: OrchardMigrationSdk,
        val canScan: () -> Boolean,
    )
}

private suspend fun decodeFrame(sdk: OrchardMigrationSdk, frame: String, requestId: ByteArray) = try {
    sdk.decodeKeystoneSignBatchPart(frame, requestId)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

private fun Throwable.scanFailureMessage() = stringRes(
    when {
        isMigrationPausedUntilNetworkUpgrade() -> DesignR.string.migrationUpgradePaused_message
        isMigrationWalletTipUnavailable() -> DesignR.string.migrationTipUnavailable_message
        else -> DesignR.string.migrationKeystoneScan_errorMessage
    },
)
