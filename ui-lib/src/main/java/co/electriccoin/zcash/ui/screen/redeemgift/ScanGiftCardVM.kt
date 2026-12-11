package co.electriccoin.zcash.ui.screen.redeemgift

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.redeemgift.paste.PasteGiftCardLinkArgs
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The first step of the redeem flow: scan a gift card QR code, pick an image of one, or go on to paste its link.
 */
class ScanGiftCardVM(
    args: ScanGiftCardArgs,
    private val navigateToRedeemGiftCard: NavigateToRedeemGiftCardUseCase,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    private val mutableState =
        MutableStateFlow(
            ScanGiftCardState(
                validation = ScanValidationState.NONE,
                invalidQrText = stringRes(R.string.redeemGift_scan_invalid),
                infoText = if (args.isFromExternalLink) stringRes(R.string.redeemGift_scan_externalLink) else null,
            )
        )

    val state: StateFlow<ScanGiftCardState> = mutableState.asStateFlow()

    internal var galleryRequest by mutableStateOf<GiftGalleryRequest?>(null)

    private var hasBeenScannedSuccessfully = false

    internal fun onScanned(result: String, origin: GiftScreenOrigin, canDeliver: () -> Boolean = { true }) =
        viewModelScope.launch { handle(result, origin, canDeliver) }

    internal fun onPaste(origin: GiftScreenOrigin) {
        if (!origin.permits() || hasBeenScannedSuccessfully) return
        val permits = { origin.permits() && !hasBeenScannedSuccessfully }
        navigationRouter.navigateFromGiftVisit(viewModelScope, origin.entryId, permits) {
            NavigationCommand.Forward(listOf(PasteGiftCardLinkArgs))
        }
    }

    internal fun onScannedError(origin: GiftScreenOrigin) =
        viewModelScope.launch {
            if (origin.permits() && !hasBeenScannedSuccessfully) setValidation(ScanValidationState.INVALID)
        }

    internal fun onImageScanned(result: ImageToQrCodeResult, origin: GiftScreenOrigin, canDeliver: () -> Boolean) =
        viewModelScope.launch {
            if (!origin.permits() || !canDeliver() || hasBeenScannedSuccessfully) return@launch
            when (result) {
                is ImageToQrCodeResult.SingleCode -> handle(result.text, origin, canDeliver)
                ImageToQrCodeResult.MultipleCodes -> setValidation(ScanValidationState.SEVERAL_CODES_FOUND)
                ImageToQrCodeResult.NoCode -> setValidation(ScanValidationState.INVALID_IMAGE)
            }
        }

    internal fun onBack(origin: GiftScreenOrigin) {
        if (origin.permits()) {
            navigationRouter.navigateFromGiftVisit(viewModelScope, origin.entryId, origin.permits) {
                NavigationCommand.Back
            }
        }
    }

    private suspend fun handle(text: String, origin: GiftScreenOrigin, canDeliver: () -> Boolean) {
        val permits = { origin.permits() && canDeliver() && !hasBeenScannedSuccessfully }
        if (!permits()) return
        if (navigateToRedeemGiftCard.isGiftCardLink(text)) {
            navigateToRedeemGiftCard.replaceGiftCardScanWithRedeem(
                text.trim(),
                viewModelScope,
                origin.entryId,
                permits,
            ) {
                hasBeenScannedSuccessfully = true
                setValidation(ScanValidationState.VALID)
            }.join()
        } else {
            setValidation(ScanValidationState.INVALID)
        }
    }

    private fun setValidation(validation: ScanValidationState) =
        mutableState.update { it.copy(validation = validation) }
}
