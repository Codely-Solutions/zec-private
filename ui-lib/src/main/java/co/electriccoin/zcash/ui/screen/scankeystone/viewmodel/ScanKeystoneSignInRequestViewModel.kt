package co.electriccoin.zcash.ui.screen.scankeystone.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.InvalidKeystoneSignInQRException
import co.electriccoin.zcash.ui.common.usecase.ParseKeystoneSignInRequestUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.scankeystone.model.ScanKeystoneState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class ScanKeystoneSignInRequestViewModel(
    private val parser: ParseKeystoneSignInRequestUseCase,
    private val access: AppAccessSession,
) : ViewModel() {
    val validationState = MutableStateFlow(ScanValidationState.NONE)

    val state =
        MutableStateFlow(
            ScanKeystoneState(
                progress = null,
                message = stringRes(R.string.scan_keystone_info),
            )
        )

    @Suppress("TooGenericExceptionCaught")
    fun onScanned(result: String, entryId: String, session: String, visit: ScreenVisit) {
        val grant = access.capture() ?: return
        val permits = { visit.isCurrent() && grant() }
        viewModelScope.launch {
            try {
                val scan = parser.scanEnrollment(result, entryId, session, permits)
                if (permits()) state.update { it.copy(progress = scan.progress) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: InvalidKeystoneSignInQRException) {
                if (permits()) validationState.value = ScanValidationState.INVALID
            } catch (_: Exception) {
                if (permits()) state.update { it.copy(progress = null) }
            }
        }
    }
}
