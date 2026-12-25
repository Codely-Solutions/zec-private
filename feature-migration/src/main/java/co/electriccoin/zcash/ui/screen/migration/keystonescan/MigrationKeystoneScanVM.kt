package co.electriccoin.zcash.ui.screen.migration.keystonescan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwarePolicy
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwareVersion
import co.electriccoin.zcash.ui.common.model.migration.MigrationTransferFailureState
import co.electriccoin.zcash.ui.common.model.toKeystoneFwVersion
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.PendingKeystoneMigrationPcztsRepository
import co.electriccoin.zcash.ui.common.repository.PendingMigrationScheduleRepository
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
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

    private var isProcessing = false
    private var hasResetDecoder = false
    private var origin: MigrationWriteOwner? = null

    // "cypherpunk" 3.0.2 is the first Keystone firmware that supports migration batch signing at
    // all — older firmware either can't sign the batch correctly or won't report a version, and
    // both cases must block broadcast, not silently proceed.
    private val requiredFirmware = KeystoneFirmwareVersion(displayMajor = 3, minor = 0, build = 2)

    fun onScanned(result: String) {
        if (isProcessing) return
        isProcessing = true
        viewModelScope.launch {
            try {
                val owner = origin ?: captureOwner().also { origin = it }
                val accountKeyId = owner.accountKey
                val sched = pendingSchedule.peek(accountKeyId)
                val pending = pendingKeystonePczts.get(accountKeyId)
                if (sched == null || pending == null) {
                    // Edge case only (e.g. process death mid-flow) — bounce back to Confirm Transfer
                    // Plan, which will propose a fresh schedule.
                    navigationRouter.back()
                    return@launch
                }
                val sdk = checkNotNull(getOrchardMigrationSdk.fromHydratedAccounts(accountKeyId))
                check(migrationWrites.currentAccount(owner) != null) { "Migration wallet changed" }
                if (!hasResetDecoder) {
                    sdk.resetKeystoneSignBatchDecoder()
                    hasResetDecoder = true
                }
                val decoded =
                    runCatching { sdk.decodeKeystoneSignBatchPart(result, pending.requestId) }
                        .getOrElse {
                            isProcessing = false
                            return@launch
                        }
                state.update { it.copy(progress = decoded.progress) }
                val data = decoded.data
                if (!decoded.complete || data == null) {
                    isProcessing = false
                    return@launch
                }

                // Firmware can't change mid-batch (same physical device every round), so checking on
                // round 0 only is sufficient and avoids making the user scan through every remaining
                // round only to be blocked at the very end.
                if (pending.roundIndex == 0) {
                    val detected = decoded.firmwareVersion?.toKeystoneFwVersion()
                    val outcome = KeystoneFirmwarePolicy.evaluate(detected, requiredFirmware)
                    migrationLog(
                        "MigrationKeystoneScanVM: detected Keystone firmware " +
                            "${detected ?: "none"} (required $requiredFirmware) -> $outcome"
                    )
                    if (outcome != KeystoneFirmwarePolicy.Outcome.OK) {
                        isProcessing = false
                        failureSheet.update {
                            MigrationTransferFailureState(
                                message = stringRes(DesignR.string.migrationKeystoneScan_firmwareUnsupported),
                                // Nothing to retry without a physical firmware update — both actions
                                // just dismiss and back out, unlike the network-failure sheet below.
                                onRetry = {
                                    failureSheet.value = null
                                    navigationRouter.back()
                                },
                                onDismiss = {
                                    failureSheet.value = null
                                    navigationRouter.back()
                                },
                            )
                        }
                        return@launch
                    }
                }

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
                migrationLog(
                    "KeystoneScan: round ${pending.roundIndex} signatures applied " +
                        "(split=${signed.splitSignedPczt != null}, preps=${prepsForRound.size}, " +
                        "transfers=${transfersForRound.size})"
                )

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
                val accepted = migrationWrites.updateForOwner(owner) {
                    val matches = pendingSchedule.peek(accountKeyId) === sched &&
                        pendingKeystonePczts.get(accountKeyId) === pending
                    if (matches) pendingKeystonePczts.set(accountKeyId, signedRound)
                    matches
                }
                if (!accepted || migrationWrites.currentAccount(owner) == null) {
                    isProcessing = false
                    return@launch
                }
                // Keep frames paused while the accepted round hands off to the next screen.
                if (signedRound.roundIndex < totalRounds) {
                    navigationRouter.replace(MigrationKeystoneSignArgs(args.mode))
                } else {
                    navigationRouter.forward(MigrationScheduledArgs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Any unguarded failure here (e.g. a transient "database is locked" from the
                // migration-engine mutex) must not crash the app mid-Keystone-ceremony — the user
                // is holding a hardware device expecting the app to still be there. Leave
                // isProcessing false so the still-visible QR can be rescanned instead of forcing a
                // full restart of the batch.
                migrationLog("MigrationKeystoneScanVM: scan failed (${e.javaClass.simpleName})")
                isProcessing = false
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
                        onDismiss = {
                            failureSheet.value = null
                            navigationRouter.back()
                        },
                    )
                }
            }
        }
    }

    private suspend fun captureOwner(): MigrationWriteOwner {
        val selectedKey = getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()
        return checkNotNull(migrationWrites.captureSelected()?.takeIf { it.accountKey == selectedKey }) {
            "Migration wallet changed"
        }
    }

    fun onBack() = navigationRouter.back()
}
