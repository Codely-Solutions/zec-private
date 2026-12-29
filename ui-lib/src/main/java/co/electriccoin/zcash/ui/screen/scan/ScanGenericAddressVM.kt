package co.electriccoin.zcash.ui.screen.scan

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import co.electriccoin.zcash.ui.screen.redeemgift.GallerySession
import co.electriccoin.zcash.ui.common.usecase.PickerVisit
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToScanGenericAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal

internal class ScanGenericAddressVM(
    private val args: ScanGenericAddressArgs,
    private val parseZip321: Zip321ParseUriValidationUseCase,
    private val navigateToScanAddress: NavigateToScanGenericAddressUseCase,
    private val navigateToRedeemGiftCard: NavigateToRedeemGiftCardUseCase,
) : ViewModel() {
    val gallery = GallerySession { image, owner, allowed ->
        val visit = PickerVisit(owner.entryId) { owner.permits() && allowed() }
        if (image is ImageToQrCodeResult.SingleCode) onScanned(image.text, visit) else onInvalidImage(image, visit)
    }
    val requests = navigateToScanAddress.requests
    val state = MutableStateFlow(ScanValidationState.NONE)

    private val mutex = Mutex()

    private var hasBeenScannedSuccessfully = false

    /**
     * A gift card link opens the redeem flow and resolves the pending scan as cancelled: a link carries a spending
     * secret, so it is never handed to the caller as an address.
     */
    fun onScanned(result: String, visit: PickerVisit) =
        viewModelScope.launch {
            mutex.withLock {
                if (!hasBeenScannedSuccessfully && visit.current()) {
                    if (navigateToRedeemGiftCard.isGiftCardLink(result)) {
                        onGiftCardScanned(result)
                        return@withLock
                    }
                    runCatchingWhileActive {
                        val zip321Result = parseZip321(result)
                        currentCoroutineContext().ensureActive()
                        if (!visit.current()) return@withLock
                        when (zip321Result) {
                            is Zip321ParseUriValidation.Valid -> onZip321Scanned(zip321Result, result)
                            is Zip321ParseUriValidation.SingleAddress ->
                                onZip321SingleAddressScanned(zip321Result, result)
                            else -> onAddressScanned(result)
                        }
                    }.onFailure { if (visit.current()) state.value = ScanValidationState.UNAVAILABLE }
                }
            }
        }.also { visit.resumed?.cancelOnEnd(it) }

    private fun onGiftCardScanned(link: String) {
        accepted(navigateToScanAddress.onScanRedirected(args) { navigateToRedeemGiftCard.redeemArgs(link.trim()) })
    }

    private fun accepted(delivered: Boolean) {
        if (delivered) {
            hasBeenScannedSuccessfully = true
            state.update { ScanValidationState.VALID }
        }
    }

    private fun onAddressScanned(result: String) =
        accepted(navigateToScanAddress.onScanned(result, null, args))

    private fun onZip321SingleAddressScanned(result: Zip321ParseUriValidation.SingleAddress, raw: String) =
        accepted(navigateToScanAddress.onScanned(result.address, null, args, rawInput = raw))

    private fun onZip321Scanned(result: Zip321ParseUriValidation.Valid, raw: String) {
        val amount = result.amount ?: BigDecimal.ZERO
        accepted(navigateToScanAddress.onScanned(result.recipient, amount, args, rawInput = raw))
    }

    private fun onInvalidImage(result: ImageToQrCodeResult, visit: PickerVisit) =
        viewModelScope.launch {
            mutex.withLock {
                if (!hasBeenScannedSuccessfully && visit.current()) {
                    state.value = if (result == ImageToQrCodeResult.MultipleCodes) {
                        ScanValidationState.SEVERAL_CODES_FOUND
                    } else {
                        ScanValidationState.INVALID_IMAGE
                    }
                }
            }
        }

    fun onBack() = viewModelScope.launch { navigateToScanAddress.onScanCancelled(args) }
}
