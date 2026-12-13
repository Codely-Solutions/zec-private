package co.electriccoin.zcash.ui.screen.scan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.isAtEntry
import co.electriccoin.zcash.ui.whileAtEntry
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToScanGenericAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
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
    private val navigationRouter: NavigationRouter,
    appAccess: AppAccessSession,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    val state = MutableStateFlow(ScanValidationState.NONE)
    val inputOwner = sourceEntryId?.let { ScannerInputOwner(navigationRouter, appAccess, it) }
    val isOwned = navigateToScanAddress.observeOwnership(args).stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(),
        navigateToScanAddress.owns(args),
    )

    private val mutex = Mutex()

    private var hasBeenScannedSuccessfully = false
    private val acceptsScan get() = !hasBeenScannedSuccessfully && navigationRouter.isAtEntry(sourceEntryId)

    /**
     * A gift card link opens the redeem flow and resolves the pending scan as cancelled: a link carries a spending
     * secret, so it is never handed to the caller as an address.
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
            val parsed = navigationRouter.whileAtEntry(sourceEntryId) { parseZip321(result) }
            if (canDeliver()) {
                when (parsed) {
                    null -> Unit
                    is Zip321ParseUriValidation.Valid -> onZip321Scanned(parsed, result, canDeliver)
                    is Zip321ParseUriValidation.SingleAddress ->
                        onZip321SingleAddressScanned(parsed, result, canDeliver)
                    else -> onAddressScanned(result, canDeliver)
                }
            }
        }
    }

    private suspend fun onGiftCardScanned(link: String, canDeliver: () -> Boolean) {
        if (sourceEntryId == null) navigateToScanAddress.onScanRedirected(args)
        val delivered = navigateToRedeemGiftCard.replaceWithRedeem(link.trim(), sourceEntryId, canDeliver)
        updateResult(delivered, canDeliver)
    }

    private suspend fun onAddressScanned(result: String, canDeliver: () -> Boolean) {
        val delivered = navigateToScanAddress.onScanned(
            address = result,
            amount = null,
            args = args,
            sourceEntryId = sourceEntryId,
            canDeliver = canDeliver,
        )
        updateResult(delivered, canDeliver)
    }

    private suspend fun onZip321SingleAddressScanned(
        result: Zip321ParseUriValidation.SingleAddress,
        raw: String,
        canDeliver: () -> Boolean,
    ) {
        val delivered = navigateToScanAddress.onScanned(
            address = result.address,
            amount = null,
            args = args,
            rawInput = raw,
            sourceEntryId = sourceEntryId,
            canDeliver = canDeliver,
        )
        updateResult(delivered, canDeliver)
    }

    private suspend fun onZip321Scanned(
        result: Zip321ParseUriValidation.Valid,
        raw: String,
        canDeliver: () -> Boolean,
    ) {
        val address =
            result.payment.payments[0]
                .recipientAddress.value
        val amount =
            result.payment.payments[0]
                .nonNegativeAmount
                ?.toZecValueString()
                ?.toBigDecimal() ?: BigDecimal.ZERO
        val delivered = navigateToScanAddress.onScanned(address, amount, args, raw, sourceEntryId, canDeliver)
        updateResult(delivered, canDeliver)
    }

    private fun updateResult(delivered: Boolean, canDeliver: () -> Boolean) {
        hasBeenScannedSuccessfully = delivered
        if (delivered || canDeliver()) {
            state.value = if (delivered) ScanValidationState.VALID else ScanValidationState.NONE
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

    fun onBack() {
        val ownsVisit = navigationRouter.captureForegroundAction(sourceEntryId) ?: return
        viewModelScope.launch { navigateToScanAddress.onScanCancelled(args, sourceEntryId, ownsVisit) }
    }
}
