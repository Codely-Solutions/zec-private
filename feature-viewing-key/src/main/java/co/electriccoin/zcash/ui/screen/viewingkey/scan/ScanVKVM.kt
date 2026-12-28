package co.electriccoin.zcash.ui.screen.viewingkey.scan

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.screen.scan.ScanImageRequest
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.queueFromVisit
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.screen.viewingkey.nextRoute
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyKeyCheckException
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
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
 * Checking a key suspends, so the scanned-once guard runs under a mutex. Every check runs under one
 * parent job that back cancels, so a check still running when the user leaves navigates nowhere.
 */
internal class ScanVKVM(
    private val entryId: String,
    private val submitViewOnlyKey: SubmitViewOnlyKeyUseCase,
    private val navigationRouter: NavigationRouter,
    private val navigateToError: NavigateToErrorUseCase,
) : ViewModel() {
    private val validation = MutableStateFlow(ScanValidationState.NONE)

    private val isInvalidQrSheetVisible = MutableStateFlow(false)

    val gallery = ScanImageRequest()
    private val mutex = Mutex()

    private val accepting
        get() = exitJob?.isActive != true && !hasBeenScannedSuccessfully &&
            !hasCheckFailed && !isInvalidQrSheetVisible.value
    val canPickImage get() = !mutex.isLocked && accepting && checkJob.isActive

    private var hasBeenScannedSuccessfully = false

    private var hasCheckFailed = false

    private var exitJob: Job? = null

    private val checkJob = SupervisorJob(viewModelScope.coroutineContext.job)
    private val checkScope = CoroutineScope(viewModelScope.coroutineContext + checkJob)

    val state: StateFlow<ScanVKState> =
        validation
            .map(::createState)
            .stateIn(viewModel = this, initialValue = createState(validation.value))

    val invalidQrSheet: StateFlow<ZashiConfirmationState?> =
        isInvalidQrSheetVisible
            .map { isVisible ->
                InvalidVKQrSheet
                    .create(
                        onPasteClick = ::onPasteClick,
                        onScanAgainClick = ::hideInvalidQrSheet,
                    ).takeIf { isVisible }
            }.stateIn(viewModel = this, initialValue = null)

    private fun createState(validation: ScanValidationState) =
        ScanVKState.create(validation = validation, onBack = ::onBack)

    fun onScanned(result: String, permits: () -> Boolean = gallery.cameraPermission()) =
        checkScope.launch { handle(result, permits) }

    fun onImageScanned(result: ImageToQrCodeResult) =
        checkScope.launch {
            when (result) {
                is ImageToQrCodeResult.SingleCode -> handle(result.text)
                ImageToQrCodeResult.MultipleCodes -> setValidation(ScanValidationState.SEVERAL_CODES_FOUND)
                ImageToQrCodeResult.NoCode -> setValidation(ScanValidationState.INVALID_IMAGE)
            }
        }

    private suspend fun handle(text: String, permits: () -> Boolean = { true }) {
        val origin = navigationRouter.origins?.captureVisit(entryId) ?: return
        mutex.withLock {
            if (!origin.isCurrent() || !permits() || !accepting) {
                return@withLock
            }
            val attempt = currentCoroutineContext().job
            val active = { attempt.isActive && origin.isCurrent() && permits() }
            val result =
                try {
                    submitViewOnlyKey(text, permits = active)
                } catch (e: ViewOnlyKeyCheckException) {
                    if (!active()) return@withLock
                    hasCheckFailed = navigateToError.replaceFromScan(origin.entryId, active, ErrorArgs.General(e))
                    return@withLock
                }
            if (!active()) return@withLock
            val route = result.nextRoute()
            if (route == null) {
                setValidation(ScanValidationState.NONE)
                isInvalidQrSheetVisible.update { true }
            } else {
                navigationRouter.deliverFromVisit(origin.entryId, active) {
                    hasBeenScannedSuccessfully = true
                    setValidation(ScanValidationState.VALID)
                    NavigationCommand.Replace(listOf(route))
                }
            }
        }
    }

    private fun hideInvalidQrSheet() = isInvalidQrSheetVisible.update { false }

    /**
     * Hides the sheet, then returns to the paste screen, which is what opened the scanner.
     */
    private fun onPasteClick() {
        if (exitJob?.isActive == true) return
        val origin = navigationRouter.origins?.captureVisit(entryId) ?: return
        exitJob =
            viewModelScope.launch {
                hideInvalidQrSheet()
                delay(350.milliseconds)
                navigationRouter.queueFromVisit(this, entryId, origin.isCurrent) { NavigationCommand.Back }.join()
            }
    }

    /**
     * Leaves the scanner: the running check is cancelled first, so it cannot navigate afterwards.
     */
    private fun onBack() {
        val origin = navigationRouter.origins?.captureVisit(entryId) ?: return
        exitJob?.cancel()
        checkJob.cancelChildren()
        exitJob = navigationRouter.queueFromVisit(viewModelScope, entryId, origin.isCurrent) { NavigationCommand.Back }
    }

    private fun setValidation(validation: ScanValidationState) = this.validation.update { validation }
}
