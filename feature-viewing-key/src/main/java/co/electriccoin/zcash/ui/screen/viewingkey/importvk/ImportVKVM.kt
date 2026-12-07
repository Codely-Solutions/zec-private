package co.electriccoin.zcash.ui.screen.viewingkey.importvk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.walletScreenActionChanges
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.repository.ViewOnlyPendingImportRepository
import co.electriccoin.zcash.ui.common.usecase.ClearClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.ClipboardTextSample
import co.electriccoin.zcash.ui.common.usecase.ReadClipboardTextUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyResult
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyUseCase
import co.electriccoin.zcash.ui.common.usecase.UfvkValidation
import co.electriccoin.zcash.ui.common.usecase.ValidateUfvkUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyKeyCheckException
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.showFrom
import co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported.AlreadyImportedVKArgs
import co.electriccoin.zcash.ui.screen.viewingkey.scan.ScanVKArgs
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
import kotlin.time.Duration.Companion.milliseconds

/**
 * Takes the full viewing key the user pastes or types and, once it is importable, goes on to ask
 * when the account first transacted, before it is named. The key stays in this view model's memory
 * and in the pending import only: it never goes into a route, the saved instance state or a log.
 *
 * Accepted Continue or Back can clear the original pasted item after validating it as a viewing key.
 *
 * When the SDK fails to read the key, the general error screen opens instead of the invalid-key
 * sheet, since nothing is known about the key then, and Continue can be tried again.
 */
internal class ImportVKVM(
    private val submitViewOnlyKey: SubmitViewOnlyKeyUseCase,
    private val validateUfvk: ValidateUfvkUseCase,
    private val readClipboardText: ReadClipboardTextUseCase,
    private val clearClipboard: ClearClipboardUseCase,
    private val pendingImportRepository: ViewOnlyPendingImportRepository,
    private val navigationRouter: NavigationRouter,
    private val navigateToError: NavigateToErrorUseCase,
    private val appAccess: AppAccessSession,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val text = MutableStateFlow("")

    private val isSubmitting = MutableStateFlow(false)

    private val isInvalidKeySheetVisible = MutableStateFlow(false)

    private var clipboardPaste: ClipboardTextSample? = null

    private var submitJob: Job? = null

    private var sheetJob: Job? = null

    private var backJob: Job? = null

    private val ownsScreen: () -> Boolean
        get() = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess) ?: { false }

    private val ownership = navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess).map { ownsScreen }

    val state: StateFlow<ImportVKState> = combine(text, isSubmitting, ownership, ::createState).stateIn(
        viewModel = this,
        initialValue = createState(text.value, isSubmitting.value, ownsScreen),
    )

    val invalidKeySheet: StateFlow<ZashiConfirmationState?> =
        combine(isInvalidKeySheetVisible, ownership) { isVisible, canScan ->
                InvalidVKSheet
                    .create(
                        keyPrefix = ValidateUfvkUseCase.keyPrefixOf(VersionInfo.NETWORK),
                        onScanClick = { onInvalidKeyScanClick(canScan) },
                        onEditClick = { if (canScan()) hideInvalidKeySheet() },
                    ).takeIf { isVisible }
            }.stateIn(viewModel = this, initialValue = null)

    /**
     * The paste screen is the root of the import flow: every later screen (scan, birthday, name,
     * keep-open, success) is opened on top of it, so this view model is cleared only once the whole
     * flow has left the back stack. The pending key goes with it, whichever way the flow ended.
     */
    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        clipboardPaste = null
        pendingImportRepository.clear()
        super.onCleared()
    }

    private fun createState(
        text: String,
        isSubmitting: Boolean,
        ownsVisit: () -> Boolean,
    ) = ImportVKState.create(
        text = text,
        isSubmitting = isSubmitting,
        onValueChange = { if (ownsVisit()) onValueChange(it) },
        onPasteClick = { if (ownsVisit()) onPasteClick() },
        onScanClick = { onScanClick(ownsVisit) },
        onContinueClick = { onContinueClick(text, ownsVisit) },
        onBack = { onBack(ownsVisit) },
    )

    private fun onValueChange(value: String) {
        text.update { value }
    }

    private fun onPasteClick() {
        if (isSubmitting.value || backJob?.isActive == true) return
        val pasted = readClipboardText() ?: return
        clipboardPaste = pasted.takeIf { it.ownership != null }
        text.value = pasted.text
    }

    private fun onScanClick(canScan: () -> Boolean) {
        if (!canScan() || backJob?.isActive == true || submitJob?.isActive == true) return
        viewModelScope.launch {
            navigationRouter.commitFrom(sourceEntryId, canScan) { NavigationCommand.Forward(listOf(ScanVKArgs)) }
        }
    }

    private fun onContinueClick(input: String, ownsVisit: () -> Boolean) {
        val pasted = clipboardPaste
        val permits = { ownsVisit() && text.value == input && clipboardPaste === pasted }
        val blocked = submitJob?.isActive == true || backJob?.isActive == true || sheetJob?.isActive == true
        if (blocked || input.isBlank() || !permits()) return
        submitJob = viewModelScope.launch {
            isSubmitting.value = true
            try {
                submitViewOnlyKey.deliverReviewedKey(input, permits) { result, committed ->
                    if (result == SubmitViewOnlyKeyResult.Invalid) {
                        isInvalidKeySheetVisible.value = true
                    } else {
                        val validPaste = pasted?.takeIf { it.text == input || validateUfvk.isPastedKey(it.text) }
                        val route = if (result == SubmitViewOnlyKeyResult.Accepted) {
                            HWDateArgs(HWWalletEnrollment.ViewOnly)
                        } else {
                            AlreadyImportedVKArgs
                        }
                        navigationRouter.commitFrom(sourceEntryId, permits, onCommitted = {
                            committed()
                            clearPasted(validPaste)
                        }) { NavigationCommand.Forward(listOf(route)) }
                    }
                }
            } catch (e: ViewOnlyKeyCheckException) {
                currentCoroutineContext().ensureActive()
                navigateToError.showFrom(sourceEntryId, ErrorArgs.General(e), isStillAllowed = permits)
            } finally {
                isSubmitting.value = false
            }
        }
    }

    private fun hideInvalidKeySheet() = isInvalidKeySheetVisible.update { false }

    /**
     * Hides the sheet first and opens the scanner once it has animated away.
     */
    private fun onInvalidKeyScanClick(canScan: () -> Boolean) {
        if (!canScan() || sheetJob?.isActive == true || backJob?.isActive == true) return
        sheetJob =
            viewModelScope.launch {
                hideInvalidKeySheet()
                delay(350.milliseconds)
                navigationRouter.commitFrom(sourceEntryId, canScan) {
                    NavigationCommand.Forward(listOf(ScanVKArgs))
                }
            }
    }

    /**
     * Leaves the import: the running check is cancelled, the pending key forgotten and the
     * clipboard cleared when the key was pasted.
     */
    private fun onBack(ownsVisit: () -> Boolean) {
        if (!ownsVisit() || backJob?.isActive == true) return
        submitJob?.cancel()
        sheetJob?.cancel()
        navigationRouter.discardResultFrom(sourceEntryId)
        val pasted = clipboardPaste
        backJob = viewModelScope.launch {
            val valid = pasted?.takeIf { validateUfvk.isPastedKey(it.text) }
            val permits = { ownsVisit() && clipboardPaste === pasted }
            navigationRouter.commitFrom(sourceEntryId, permits, onCommitted = {
                clearPasted(valid)
                pendingImportRepository.clear()
            }) { NavigationCommand.Back }
        }
    }

    private fun clearPasted(pasted: ClipboardTextSample?) {
        if (pasted != null && clipboardPaste === pasted) {
            clipboardPaste = null
            pasted.ownership?.let(clearClipboard::invoke)
        }
    }
}

private suspend fun ValidateUfvkUseCase.isPastedKey(value: String) = try {
    invoke(value) is UfvkValidation.Valid
} catch (_: ViewOnlyKeyCheckException) {
    false
}
