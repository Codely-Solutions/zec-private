package co.electriccoin.zcash.ui.screen.migration.keystonescan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.navigateFromVisit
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
    private val access: AppAccessSession,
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

    private class Visit(val entryId: String)
    private var visit: Visit? = null
    private var closing: Visit? = null

    internal fun beginVisit(entryId: String) {
        closing = null
        visit = Visit(entryId)
    }

    internal fun endVisit() {
        visit = null
        closing = null
    }

    private var isProcessing = false
    private var hasResetDecoder = false
    private var origin: MigrationWriteOwner? = null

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
                val owner = origin ?: captureOwner().also { origin = it }
                if (!current()) return@launch
                val accountKeyId = owner.accountKey
                val sched = pendingSchedule.peek(accountKeyId)
                val pending = pendingKeystonePczts.get(accountKeyId)
                if (sched == null || pending == null) {
                    // Edge case only (e.g. process death mid-flow) — bounce back to Confirm Transfer
                    // Plan, which will propose a fresh schedule.
                    onBack()
                    return@launch
                }
                val sdk = checkNotNull(getOrchardMigrationSdk.fromHydratedAccounts(accountKeyId))
                val permitted = { current() && migrationWrites.currentAccount(owner) != null }
                if (!permitted()) return@launch
                if (!hasResetDecoder) {
                    sdk.resetKeystoneSignBatchDecoder()
                    hasResetDecoder = true
                }
                val decoded = try {
                    sdk.decodeKeystoneSignBatchPart(result, pending.requestId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return@launch
                }
                if (!permitted()) return@launch
                state.update { it.copy(progress = decoded.progress) }
                val data = decoded.data
                if (!decoded.complete || data == null) {
                    return@launch
                }

                // Firmware can't change mid-batch (same physical device every round), so checking on
                // round 0 only is sufficient and avoids making the user scan through every remaining
                // round only to be blocked at the very end.
                if (pending.roundIndex == 0) {
                    val detected = decoded.firmwareVersion?.toKeystoneFwVersion()
                    val outcome = KeystoneFirmwarePolicy.evaluate(detected, requiredFirmware)
                    if (outcome != KeystoneFirmwarePolicy.Outcome.OK) {
                        failureSheet.update {
                            MigrationTransferFailureState(
                                message = stringRes(DesignR.string.migrationKeystoneScan_firmwareUnsupported),
                                // Nothing to retry without a physical firmware update — both actions
                                // just dismiss and back out, unlike the network-failure sheet below.
                                onRetry = {
                                    failureSheet.value = null
                                    onBack()
                                },
                                onDismiss = {
                                    failureSheet.value = null
                                    onBack()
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
                // Keep the old round available until the scanner actually hands off the signed response.
                val next = if (signedRound.roundIndex < totalRounds) {
                    NavigationCommand.Replace(listOf(MigrationKeystoneSignArgs(args.mode)))
                } else {
                    NavigationCommand.Forward(listOf(MigrationScheduledArgs))
                }
                val accepted = migrationWrites.updateForOwner(owner) {
                    navigationRouter.deliverFromVisit(started.entryId, permitted) {
                        if (pendingSchedule.peek(accountKeyId) === sched &&
                            pendingKeystonePczts.get(accountKeyId) === pending
                        ) {
                            pendingKeystonePczts.set(accountKeyId, signedRound)
                            next
                        } else null
                    }
                }
                if (accepted) handedOff = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!current()) return@launch
                // Any unguarded failure here (e.g. a transient "database is locked" from the
                // migration-engine mutex) must not crash the app mid-Keystone-ceremony — the user
                // is holding a hardware device expecting the app to still be there. Leave
                // isProcessing false so the still-visible QR can be rescanned instead of forcing a
                // full restart of the batch.
                migrationLog("MigrationKeystoneScanVM: scan failed (${e.javaClass.simpleName})")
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
                            onBack()
                        },
                    )
                }
            } finally {
                isProcessing = handedOff
                if (!handedOff && !current()) hasResetDecoder = false
            }
        }
    }

    private suspend fun captureOwner(): MigrationWriteOwner {
        val selectedKey = getSelectedWalletAccount().sdkAccount.accountUuid.toStorageKeyId()
        return checkNotNull(migrationWrites.captureSelected()?.takeIf { it.accountKey == selectedKey }) {
            "Migration wallet changed"
        }
    }

    fun onBack() {
        val started = visit ?: return
        closing = started
        visit = null
        navigationRouter.navigateFromVisit(started.entryId, { closing === started }) { NavigationCommand.Back }
    }
}
