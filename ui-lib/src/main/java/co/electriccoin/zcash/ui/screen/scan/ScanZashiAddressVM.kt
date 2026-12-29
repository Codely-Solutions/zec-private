package co.electriccoin.zcash.ui.screen.scan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.screen.redeemgift.GiftScreenOrigin
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.common.usecase.OnAddressScannedUseCase
import co.electriccoin.zcash.ui.common.usecase.OnZip321ScannedUseCase
import co.electriccoin.zcash.ui.common.usecase.OnZip321ScannedUseCase.Delivery
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
) : ViewModel() {
    val state = MutableStateFlow(ScanValidationState.NONE)

    val gallery = ScanImageRequest()
    private val mutex = Mutex()

    private var hasBeenScannedSuccessfully = false
    private var overlayVisit: ScreenVisit? = null

    fun onVisit(visit: ScreenVisit) =
        viewModelScope.launch {
            mutex.withLock { acceptsScan(visit) }
        }

    private fun acceptsScan(visit: ScreenVisit?): Boolean {
        if (visit?.isCurrent() == false) return false
        if (visit != null && overlayVisit != null && visit !== overlayVisit) {
            overlayVisit = null
            state.value = ScanValidationState.NONE
        }
        return !hasBeenScannedSuccessfully && overlayVisit == null
    }

    /**
     * Gift card links are handled first and open the redeem flow: a link carries a spending secret, so it must never
     * reach the ZIP-321 or address parsers, nor their logging.
     */
    fun onScanned(
        result: String,
        origin: PaymentReviewOrigin? = null,
        visit: ScreenVisit? = null,
        canDeliver: () -> Boolean = { true },
        gift: GiftScreenOrigin? = null,
    ) =
        viewModelScope.launch {
            mutex.withLock {
                handleScan(result, origin, visit, canDeliver, gift)
            }
        }.also { visit?.cancelOnEnd(it) }

    internal fun pastePayment(
        origin: PaymentReviewOrigin,
        visit: ScreenVisit,
        readLink: () -> String?,
        onInvalid: () -> Unit,
    ) = viewModelScope.launch {
        // A queued tap must not read a later clipboard or compete with another delivery.
        if (!args.acceptsPaymentLink || !mutex.tryLock()) return@launch
        try {
            if (!acceptsScan(visit) || !origin.isCurrent()) return@launch
            val current = { visit.isCurrent() && origin.isCurrent() }
            val handled = runCatchingWhileActive {
                val link = readLink()
                link != null && acceptPaste(link, origin, visit, current)
            }
            if (current()) {
                when (handled.getOrNull()) {
                    null -> state.value = ScanValidationState.UNAVAILABLE
                    false -> onInvalid()
                    true -> Unit
                }
            }
        } finally {
            mutex.unlock()
        }
    }.also(visit::cancelOnEnd)

    private suspend fun acceptPaste(
        link: String,
        origin: PaymentReviewOrigin,
        visit: ScreenVisit,
        current: () -> Boolean,
    ): Boolean {
        val payment = zip321ParseUriValidationUseCase(link)
        currentCoroutineContext().ensureActive()
        if (!current()) return false
        return when (payment) {
            is Zip321ParseUriValidation.Valid -> {
                onZip321Scanned(payment, origin, visit)
                true
            }
            // Never drop an amount or memo to turn a failed payment request into a plain address.
            is Zip321ParseUriValidation.SingleAddress -> {
                link == "zcash:" + payment.address && validateAddress(payment.address, origin, current)
            }
            Zip321ParseUriValidation.Invalid -> false
        }
    }

    private suspend fun handleScan(
        result: String,
        origin: PaymentReviewOrigin?,
        visit: ScreenVisit?,
        canDeliver: () -> Boolean,
        gift: GiftScreenOrigin?,
    ) {
        val isCurrent = { canDeliver() && visit?.isCurrent() != false && origin?.isCurrent?.invoke() != false }
        if (!acceptsScan(visit) || !isCurrent()) return
        if (navigateToRedeemGiftCard.isGiftCardLink(result)) {
            onGiftCardScanned(result, gift, isCurrent)
            return
        }
        runCatchingWhileActive {
            if (args.flow == ScanFlow.SEND && origin == null) return@runCatchingWhileActive
            val validation = zip321ParseUriValidationUseCase(result)
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) return@runCatchingWhileActive
            when (validation) {
                is Zip321ParseUriValidation.Valid -> onZip321Scanned(validation, origin, visit)
                is Zip321ParseUriValidation.SingleAddress -> validateAddress(validation.address, origin, isCurrent)
                else -> validateAddress(result, origin, isCurrent)
            }
        }.onFailure { if (isCurrent()) state.value = ScanValidationState.UNAVAILABLE }
    }

    private suspend fun onGiftCardScanned(link: String, gift: GiftScreenOrigin?, isCurrent: () -> Boolean) {
        if (gift == null) return
        val permits = { isCurrent() && gift.permits() }
        navigateToRedeemGiftCard.replaceWithRedeem(link.trim(), viewModelScope, gift.entryId, permits) {
            state.value = ScanValidationState.VALID
            hasBeenScannedSuccessfully = true
        }.join()
    }

    private suspend fun validateAddress(
        address: String,
        origin: PaymentReviewOrigin?,
        isCurrent: () -> Boolean,
    ): Boolean {
        val validation = synchronizerProvider.getSynchronizer().validateAddress(address)
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return false
        if (validation !is AddressType.Valid) {
            state.value = ScanValidationState.INVALID
            return false
        }
        if (onAddressScanned(address, validation, args, origin)) {
            state.value = ScanValidationState.VALID
            hasBeenScannedSuccessfully = true
        } else if (isCurrent()) {
            state.value = ScanValidationState.UNAVAILABLE
        }
        return true
    }

    private suspend fun onZip321Scanned(
        zip321ValidationResult: Zip321ParseUriValidation.Valid,
        origin: PaymentReviewOrigin?,
        visit: ScreenVisit?,
    ) {
        val requiresPayment = args.flow == ScanFlow.HOMEPAGE ||
            args.flow == ScanFlow.SEND && args.isScanZip321Enabled
        if (requiresPayment && origin == null) return
        when (zip321Scanned(zip321ValidationResult, args, origin)) {
            Delivery.SCANNER_CLOSED -> {
                hasBeenScannedSuccessfully = true
                state.value = ScanValidationState.VALID
            }

            Delivery.OVERLAY_OPENED -> {
                overlayVisit = visit
                state.value = ScanValidationState.VALID
            }

            Delivery.REFUSED -> if (origin?.isCurrent?.invoke() == true && visit?.isCurrent() != false) {
                state.value = ScanValidationState.UNAVAILABLE
            }
        }
    }

    fun onImageScanned(
        result: ImageToQrCodeResult,
        origin: PaymentReviewOrigin? = null,
        visit: ScreenVisit? = null,
        gift: GiftScreenOrigin? = null,
    ) =
        viewModelScope.launch {
            mutex.withLock {
                if (acceptsScan(visit)) {
                    when (result) {
                        is ImageToQrCodeResult.SingleCode -> {
                            handleScan(result.text, origin, visit, { true }, gift)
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
        }.also { visit?.cancelOnEnd(it) }
}
