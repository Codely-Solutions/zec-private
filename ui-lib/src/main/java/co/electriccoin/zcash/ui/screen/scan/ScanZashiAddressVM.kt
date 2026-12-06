package co.electriccoin.zcash.ui.screen.scan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.isAtEntry
import co.electriccoin.zcash.ui.whileAtEntry
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.common.usecase.OnAddressScannedUseCase
import co.electriccoin.zcash.ui.common.usecase.OnZip321ScannedUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ScanZashiAddressVM(
    private val args: ScanArgs,
    private val synchronizerProvider: SynchronizerProvider,
    private val zip321ParseUriValidationUseCase: Zip321ParseUriValidationUseCase,
    private val onAddressScanned: OnAddressScannedUseCase,
    private val zip321Scanned: OnZip321ScannedUseCase,
    private val navigateToRedeemGiftCard: NavigateToRedeemGiftCardUseCase,
    private val navigationRouter: NavigationRouter,
    appAccess: AppAccessSession,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    val state = MutableStateFlow(ScanValidationState.NONE)
    val inputOwner = sourceEntryId?.let { ScannerInputOwner(navigationRouter, appAccess, it) }

    private val mutex = Mutex()

    private var hasBeenScannedSuccessfully = false
    private var awaitingOverlayDismissal = false

    fun onResumed() {
        if (!awaitingOverlayDismissal) return
        awaitingOverlayDismissal = false
        state.value = ScanValidationState.NONE
    }

    private val acceptsScan get() =
        !hasBeenScannedSuccessfully && !awaitingOverlayDismissal && navigationRouter.isAtEntry(sourceEntryId)

    /**
     * Gift card links are handled first and open the redeem flow: a link carries a spending secret, so it must never
     * reach the ZIP-321 or address parsers, nor their logging.
     */
    fun onScanned(result: String, canDeliver: () -> Boolean = { true }) =
        viewModelScope.launch {
            mutex.withLock { handleScan(result, canDeliver) }
        }

    private suspend fun handleScan(result: String, canDeliver: () -> Boolean) {
        if (!acceptsScan || !canDeliver()) return
        if (navigateToRedeemGiftCard.isGiftCardLink(result)) {
            onGiftCardScanned(result, canDeliver)
            return
        }
        runCatchingRecoverable {
            val parsed = navigationRouter.whileAtEntry(sourceEntryId) { zip321ParseUriValidationUseCase(result) }
            if (canDeliver()) {
                when (parsed) {
                    null -> Unit
                    is Zip321ParseUriValidation.Valid -> onZip321Scanned(parsed, canDeliver)
                    is Zip321ParseUriValidation.SingleAddress -> validateAndDispatchAddress(parsed.address, canDeliver)
                    else -> validateAndDispatchAddress(result, canDeliver)
                }
            }
        }
    }

    private suspend fun onGiftCardScanned(link: String, canDeliver: () -> Boolean) {
        hasBeenScannedSuccessfully = navigateToRedeemGiftCard.replaceWithRedeem(link.trim(), sourceEntryId, canDeliver)
        if (hasBeenScannedSuccessfully || canDeliver()) updateScanState()
    }

    private suspend fun onAddressScanned(
        result: String,
        addressValidationResult: AddressType,
        canDeliver: () -> Boolean,
    ) {
        hasBeenScannedSuccessfully = onAddressScanned(result, addressValidationResult, args, sourceEntryId, canDeliver)
        if (hasBeenScannedSuccessfully || canDeliver()) updateScanState()
    }

    private suspend fun validateAndDispatchAddress(address: String, canDeliver: () -> Boolean) {
        val validation = navigationRouter.whileAtEntry(sourceEntryId) {
            synchronizerProvider.getSynchronizer().validateAddress(address)
        } ?: return
        if (!canDeliver()) return
        if (validation is AddressType.Valid) {
            onAddressScanned(address, validation, canDeliver)
        } else {
            hasBeenScannedSuccessfully = false
            state.update { ScanValidationState.INVALID }
        }
    }

    private suspend fun onZip321Scanned(
        zip321ValidationResult: Zip321ParseUriValidation.Valid,
        canDeliver: () -> Boolean,
    ) {
        hasBeenScannedSuccessfully = zip321Scanned(zip321ValidationResult, args, sourceEntryId, canDeliver)
        if (!hasBeenScannedSuccessfully && !canDeliver() && navigationRouter.isAtEntry(sourceEntryId)) return
        awaitingOverlayDismissal = !hasBeenScannedSuccessfully &&
            (sourceEntryId == null || !navigationRouter.isAtEntry(sourceEntryId))
        updateScanState()
    }

    private fun updateScanState() {
        state.value = if (hasBeenScannedSuccessfully || awaitingOverlayDismissal) {
            ScanValidationState.VALID
        } else {
            ScanValidationState.NONE
        }
    }

    fun onScannedError() =
        viewModelScope.launch {
            mutex.withLock {
                if (acceptsScan) {
                    state.update { ScanValidationState.INVALID }
                }
            }
        }

    fun onImageScanned(result: ImageToQrCodeResult, canDeliver: () -> Boolean = { true }) =
        viewModelScope.launch {
            mutex.withLock {
                if (acceptsScan && canDeliver()) {
                    when (result) {
                        is ImageToQrCodeResult.SingleCode -> {
                            handleScan(result.text, canDeliver)
                        }

                        ImageToQrCodeResult.MultipleCodes -> {
                            hasBeenScannedSuccessfully = false
                            state.update { ScanValidationState.SEVERAL_CODES_FOUND }
                        }

                        ImageToQrCodeResult.NoCode -> {
                            hasBeenScannedSuccessfully = false
                            state.update { ScanValidationState.INVALID_IMAGE }
                        }
                    }
                }
            }
        }
}
