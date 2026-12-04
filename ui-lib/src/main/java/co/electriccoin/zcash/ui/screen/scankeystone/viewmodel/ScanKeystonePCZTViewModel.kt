package co.electriccoin.zcash.ui.screen.scankeystone.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.KeystoneFirmwareBelowMinimumException
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.MissingKeystoneSigningPreparation
import co.electriccoin.zcash.ui.common.repository.ParsePCZTException
import co.electriccoin.zcash.ui.common.usecase.InvalidKeystonePCZTQRException
import co.electriccoin.zcash.ui.common.usecase.KeystoneScanAdmission
import co.electriccoin.zcash.ui.common.usecase.ParseKeystonePCZTUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.scankeystone.ScanKeystonePCZTRequest
import co.electriccoin.zcash.ui.screen.scankeystone.model.ScanKeystoneState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class ScanKeystonePCZTViewModel(
    private val parseKeystonePCZT: ParseKeystonePCZTUseCase,
    private val navigateToError: NavigateToErrorUseCase,
    private val repository: KeystoneProposalRepository,
    private val navigationRouter: NavigationRouter? = null,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val lostPreparation = MutableStateFlow(false)
    private val acceptedSignature = MutableStateFlow(false)
    val isSubmitting = acceptedSignature.asStateFlow()

    fun canLeave() = !acceptedSignature.value

    fun canScan(args: ScanKeystonePCZTRequest) = !lostPreparation.value &&
        repository.signingPreparationId() == args.preparationId

    fun observeCanScan(args: ScanKeystonePCZTRequest) =
        combine(repository.signingPreparationIds, lostPreparation) { _, _ -> canScan(args) }

    val validationState = MutableStateFlow(ScanValidationState.NONE)

    val state =
        MutableStateFlow(
            ScanKeystoneState(
                progress = null,
                message = stringRes(R.string.coinVote_delegationSigning_scanInstructions),
            )
        )

    init {
        if (sourceEntryId != null) {
            viewModelScope.launch {
                navigationRouter?.activeEntry
                    ?.map { entry -> entry?.takeIf { it.id == sourceEntryId && it.hostResumed }?.foregroundActivation }
                    ?.distinctUntilChanged()
                    ?.collect {
                        if (canLeave()) {
                            state.update { it.copy(progress = null) }
                            validationState.value = ScanValidationState.NONE
                        }
                    }
            }
        }
    }

    fun onScanned(result: String, args: ScanKeystonePCZTRequest, origin: ActiveNavigationEntry? = null): Job {
        val ownsVisit = {
            sourceEntryId == null ||
                (origin != null && origin.id == sourceEntryId && origin.hostResumed &&
                    navigationRouter?.isAtActivation(origin, continuousForeground = true) == true)
        }
        val permits = { ownsVisit() && canLeave() && canScan(args) }
        return viewModelScope.launch {
            if (permits()) scan(result, args, origin?.foregroundActivation, ownsVisit, permits)
        }
    }

    private suspend fun scan(
        result: String,
        args: ScanKeystonePCZTRequest,
        foregroundActivation: Long?,
        ownsVisit: () -> Boolean,
        permits: () -> Boolean,
    ) {
        try {
            val scanResult = if (sourceEntryId == null) {
                parseKeystonePCZT(result, args.preparationId)
            } else {
                val admission = KeystoneScanAdmission(
                    sourceEntryId = sourceEntryId,
                    decoderSessionId = "${args.preparationId}:$sourceEntryId:$foregroundActivation",
                    permits = permits,
                    afterSubmission = { acceptedSignature.value = true },
                )
                parseKeystonePCZT.scanFrom(result, args.preparationId, admission)
            }
            if (ownsVisit()) state.update { it.copy(progress = scanResult.progress) }
        } catch (e: KeystoneFirmwareBelowMinimumException) {
            if (!permits()) return
            // MOB-1510: the QR decoded fine but the device firmware is too old — replace the
            // scan screen with the firmware-update sheet so closing it lands back on the sign
            // screen instead of the camera instantly re-scanning the same rejected QR.
            navigateToError(ErrorArgs.KeystoneFirmwareUpdateRequired(e)) { route ->
                stageResultFrom(sourceEntryId, permits) {
                    NavigationCommand.Replace(listOf(route))
                }
            }
        } catch (_: InvalidKeystonePCZTQRException) {
            if (permits()) validationState.value = ScanValidationState.INVALID
        } catch (_: ParsePCZTException) {
            if (permits()) validationState.value = ScanValidationState.INVALID
        } catch (_: MissingKeystoneSigningPreparation) {
            if (ownsVisit()) lostPreparation.value = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // do nothing
        }
    }

    override fun onCleared() {
        navigationRouter?.discardResultFrom(sourceEntryId)
        super.onCleared()
    }
}
