package co.electriccoin.zcash.ui.screen.redeemgift

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.walletScreenActionChanges
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.isAtEntry
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.redeemgift.paste.PasteGiftCardLinkArgs
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import co.electriccoin.zcash.ui.screen.scan.ScannerInputOwner
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The first step of the redeem flow: scan a gift card QR code, pick an image of one, or go on to paste its link.
 * The current scanner can admit one navigation while its delivery is pending.
 */
class ScanGiftCardVM(
    args: ScanGiftCardArgs,
    private val navigateToRedeemGiftCard: NavigateToRedeemGiftCardUseCase,
    private val navigationRouter: NavigationRouter,
    private val appAccess: AppAccessSession,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    val inputOwner = sourceEntryId?.let { ScannerInputOwner(navigationRouter, appAccess, it) }

    private val validation = MutableStateFlow(ScanValidationState.NONE)
    private val infoText = if (args.isFromExternalLink) stringRes(R.string.redeemGift_scan_externalLink) else null

    val state =
        combine(validation, navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess)) { current, _ ->
            scanState(current)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, scanState(validation.value))

    private fun scanState(current: ScanValidationState): ScanGiftCardState {
        val ownsVisit = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess) ?: { false }
        return ScanGiftCardState(
            validation = current,
            invalidQrText = stringRes(R.string.redeemGift_scan_invalid),
            infoText = infoText,
            onBack = { onBack(ownsVisit) },
            onPaste = { onPaste(ownsVisit) },
        )
    }

    private var hasBeenScannedSuccessfully = false
    private var isDelivering = false
    private val canAct get() =
        !hasBeenScannedSuccessfully && !isDelivering && navigationRouter.isAtEntry(sourceEntryId)

    fun onScanned(result: String, canDeliver: () -> Boolean = { true }) =
        viewModelScope.launch { handle(result, canDeliver) }

    /**
     * Opens the screen where the user pastes or types the gift card link; the scanner stays below it. Ignored once a
     * scanned link is taking the scanner's place.
     */
    private fun onPaste(ownsVisit: () -> Boolean) {
        viewModelScope.launch {
            if (canAct && ownsVisit()) {
                isDelivering = true
                try {
                    navigationRouter.commitFrom(sourceEntryId, ownsVisit) {
                        NavigationCommand.Forward(listOf(PasteGiftCardLinkArgs))
                    }
                } finally {
                    isDelivering = false
                }
            }
        }
    }

    fun onScannedError() =
        viewModelScope.launch {
            if (canAct) setValidation(ScanValidationState.INVALID)
        }

    fun onImageScanned(result: ImageToQrCodeResult, canDeliver: () -> Boolean = { true }) =
        viewModelScope.launch {
            if (!canAct || !canDeliver()) return@launch
            when (result) {
                is ImageToQrCodeResult.SingleCode -> handle(result.text, canDeliver)
                ImageToQrCodeResult.MultipleCodes -> setValidation(ScanValidationState.SEVERAL_CODES_FOUND)
                ImageToQrCodeResult.NoCode -> setValidation(ScanValidationState.INVALID_IMAGE)
            }
        }

    private fun onBack(ownsVisit: () -> Boolean) {
        viewModelScope.launch {
            if (ownsVisit()) navigationRouter.commitFrom(sourceEntryId, ownsVisit) { NavigationCommand.Back }
        }
    }

    private suspend fun handle(text: String, canDeliver: () -> Boolean) {
        if (!canAct || !canDeliver()) return
        if (navigateToRedeemGiftCard.isGiftCardLink(text)) {
            isDelivering = true
            try {
                hasBeenScannedSuccessfully =
                    navigateToRedeemGiftCard.replaceGiftCardScanWithRedeem(text.trim(), sourceEntryId, canDeliver)
                if (hasBeenScannedSuccessfully) {
                    setValidation(ScanValidationState.VALID)
                } else if (canDeliver()) {
                    setValidation(ScanValidationState.NONE)
                }
            } finally {
                isDelivering = false
            }
        } else {
            setValidation(ScanValidationState.INVALID)
        }
    }

    private fun setValidation(validation: ScanValidationState) {
        this.validation.value = validation
    }
}
