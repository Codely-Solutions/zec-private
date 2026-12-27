package co.electriccoin.zcash.ui.screen.scankeystone.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import kotlinx.coroutines.CancellationException
import co.electriccoin.zcash.ui.common.repository.KeystoneFirmwareBelowMinimumException
import co.electriccoin.zcash.ui.common.usecase.ParseKeystonePCZTUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.scankeystone.model.ScanKeystoneState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration.Companion.seconds

internal class ScanKeystonePCZTViewModel(
    private val parseKeystonePCZT: ParseKeystonePCZTUseCase,
    private val navigateToError: NavigateToErrorUseCase,
    private val approvalId: String,
    private val entryId: String,
) : ViewModel() {
    val validationState = MutableStateFlow(ScanValidationState.NONE)

    val state =
        MutableStateFlow(
            ScanKeystoneState(
                progress = null,
                message = stringRes(R.string.coinVote_delegationSigning_scanInstructions),
            )
        )

    fun isUnavailable() = approvalId.isBlank() || !parseKeystonePCZT.isCurrent(approvalId)

    // Expiry can occur while the camera has no frames and the synchronizer is idle.
    val unavailable = flow {
        while (!isUnavailable()) {
            emit(false)
            delay(1.seconds)
        }
        emit(true)
    }

    fun onScanned(result: String, visit: ScreenVisit?) =
        viewModelScope.launch {
            val current = { visit?.isCurrent() == true && !isUnavailable() }
            if (!current()) return@launch
            try {
                val scanResult = parseKeystonePCZT.scanApproved(result, approvalId, entryId, current)
                if (current()) state.update { it.copy(progress = scanResult.progress) }
            } catch (e: KeystoneFirmwareBelowMinimumException) {
                navigateToError.replaceFirmwareFromScan(entryId, current, e)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (current()) validationState.value = ScanValidationState.INVALID
            }
        }
}
