package co.electriccoin.zcash.ui.screen.viewingkey.scan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.walletScreenActionChanges
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyResult
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyKeyCheckException
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.showFrom
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.scan.ScannerInputOwner
import co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported.AlreadyImportedVKArgs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.milliseconds

/**
 * Scans a full viewing key QR code, or picks an image of one. A code that is not an importable key
 * opens the invalid-code sheet, and the camera's further results are ignored while it is up. An
 * importable key replaces the scanner with the birthday date screen, so back from there returns to
 * the paste screen. The key is never logged.
 *
 * When the SDK fails to read a key, nothing is known about it, so the invalid-code sheet would be
 * wrong: the scanner stops taking results, returns to the paste screen and opens the general error
 * screen there, from where the user can scan again.
 *
 * The scanner takes one input at a time. Back and Paste instead stop admission while leaving, and
 * pending results retain the original foreground visit and authorization through navigation.
 */
internal class ScanVKVM(
    private val submitViewOnlyKey: SubmitViewOnlyKeyUseCase,
    private val navigationRouter: NavigationRouter,
    private val navigateToError: NavigateToErrorUseCase,
    private val appAccess: AppAccessSession,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }

    private val validation = MutableStateFlow(ScanValidationState.NONE)

    private val isInvalidQrSheetVisible = MutableStateFlow(false)

    val inputOwner = sourceEntryId?.let { ScannerInputOwner(navigationRouter, appAccess, it) }

    private var hasBeenScannedSuccessfully = false
    private var hasCheckFailed = false
    private var leavingJob: Job? = null
    private var leavingFromSheet = false
    private val inputLock = Mutex()
    private var input: PendingScan? = null

    private val ownsScreen: () -> Boolean
        get() = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess) ?: { false }

    private val ownership = navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess).map { ownsScreen }

    val state: StateFlow<ScanVKState> = combine(validation, ownership, ::createState)
        .stateIn(viewModel = this, initialValue = createState(validation.value, ownsScreen))

    val invalidQrSheet: StateFlow<ZashiConfirmationState?> =
        combine(isInvalidQrSheetVisible, ownership) { visible, owns ->
            InvalidVKQrSheet.create(
                onPasteClick = { leave(owns, animateSheet = true) },
                onScanAgainClick = { if (owns()) isInvalidQrSheetVisible.value = false },
            ).takeIf { visible }
        }.stateIn(viewModel = this, initialValue = null)

    private fun createState(validation: ScanValidationState, owns: () -> Boolean) =
        ScanVKState.create(validation = validation, onBack = { leave(owns) })

    fun onScanned(result: String, canDeliver: () -> Boolean = ownsScreen) =
        offerInput(canDeliver) { handle(result, canDeliver) }

    fun onImageScanned(result: ImageToQrCodeResult, canDeliver: () -> Boolean = ownsScreen) =
        offerInput(canDeliver, isGallery = true) {
            when (result) {
                is ImageToQrCodeResult.SingleCode -> handle(result.text, canDeliver)
                ImageToQrCodeResult.MultipleCodes -> setValidation(ScanValidationState.SEVERAL_CODES_FOUND)
                ImageToQrCodeResult.NoCode -> setValidation(ScanValidationState.INVALID_IMAGE)
            }
        }

    private fun offerInput(
        canDeliver: () -> Boolean,
        isGallery: Boolean = false,
        block: suspend () -> Unit,
    ): Job? {
        val previous = input
        val stillProcessing = previous?.let {
            it.job.isActive && it.canDeliver() && (!isGallery || it.isGallery)
        } == true
        val blocked = hasBeenScannedSuccessfully || hasCheckFailed || isInvalidQrSheetVisible.value ||
            leavingJob?.isActive == true || stillProcessing
        if (blocked || !canDeliver()) return null
        previous?.job?.cancel()
        val next = viewModelScope.launch(start = CoroutineStart.LAZY) {
            inputLock.withLock { if (canDeliver()) block() }
        }
        input = PendingScan(next, canDeliver, isGallery)
        next.start()
        return next
    }

    private suspend fun handle(text: String, canDeliver: () -> Boolean) {
        try {
            submitViewOnlyKey.deliverReviewedKey(text, canDeliver) { result, committed ->
                if (result == SubmitViewOnlyKeyResult.Invalid) {
                    setValidation(ScanValidationState.NONE)
                    isInvalidQrSheetVisible.value = true
                } else {
                    val route = if (result == SubmitViewOnlyKeyResult.Accepted) {
                        HWDateArgs(HWWalletEnrollment.ViewOnly)
                    } else {
                        AlreadyImportedVKArgs
                    }
                    navigationRouter.commitFrom(sourceEntryId, canDeliver, onCommitted = {
                        committed()
                        hasBeenScannedSuccessfully = true
                        if (result == SubmitViewOnlyKeyResult.Accepted) setValidation(ScanValidationState.VALID)
                    }) { NavigationCommand.Replace(listOf(route)) }
                }
            }
        } catch (e: ViewOnlyKeyCheckException) {
            currentCoroutineContext().ensureActive()
            if (!canDeliver()) return
            val args = ErrorArgs.General(e)
            hasCheckFailed = if (sourceEntryId == null) {
                navigationRouter.back()
                navigateToError.showFrom(null, args)
                true
            } else {
                navigateToError.replaceFrom(sourceEntryId, args, canDeliver)
            }
        }
    }

    private fun leave(canDeliver: () -> Boolean, animateSheet: Boolean = false) {
        val closing = leavingJob?.isActive == true && (animateSheet || !leavingFromSheet)
        if (!canDeliver() || closing) return
        leavingJob?.cancel()
        input?.job?.cancel()
        val leave = viewModelScope.launch(start = CoroutineStart.LAZY) {
            if (animateSheet) {
                isInvalidQrSheetVisible.value = false
                delay(350.milliseconds)
            }
            if (!navigationRouter.commitFrom(sourceEntryId, canDeliver) { NavigationCommand.Back } && canDeliver()) {
                hasBeenScannedSuccessfully = false
                hasCheckFailed = false
                setValidation(ScanValidationState.NONE)
            }
        }
        leavingJob = leave
        leavingFromSheet = animateSheet
        leave.start()
    }

    private fun setValidation(validation: ScanValidationState) = this.validation.update { validation }

    private data class PendingScan(val job: Job, val canDeliver: () -> Boolean, val isGallery: Boolean)
}
