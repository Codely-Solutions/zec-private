package co.electriccoin.zcash.ui.screen.viewingkey.importvk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.queueFromVisit
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.repository.ViewOnlyPendingImportRepository
import co.electriccoin.zcash.ui.common.compose.FieldPaste
import co.electriccoin.zcash.ui.common.usecase.ClearClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.PasteOwner
import co.electriccoin.zcash.ui.screen.viewingkey.nextRoute
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateUfvkUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyKeyCheckException
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.viewingkey.scan.ScanVKArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
 * Only a clip read by the field and matched to its next edit is eligible for cleanup.
 *
 * When the SDK fails to read the key, the general error screen opens instead of the invalid-key
 * sheet, since nothing is known about the key then, and Continue can be tried again.
 */
internal class ImportVKVM(
    private val entryId: String,
    private val submitViewOnlyKey: SubmitViewOnlyKeyUseCase,
    private val clearClipboard: ClearClipboardUseCase,
    private val pendingImportRepository: ViewOnlyPendingImportRepository,
    private val navigationRouter: NavigationRouter,
    private val navigateToError: NavigateToErrorUseCase,
) : ViewModel() {
    private val root = pendingImportRepository.begin()
    private val text = MutableStateFlow("")

    private val isSubmitting = MutableStateFlow(false)

    private val isInvalidKeySheetVisible = MutableStateFlow(false)

    internal val fieldPaste = FieldPaste()
    private var pasteOwner: PasteOwner? = null

    private var revision = 0L
    private var submitJob: Job? = null

    private var sheetJob: Job? = null

    val state: StateFlow<ImportVKState> =
        combine(text, isSubmitting, ::createState)
            .stateIn(viewModel = this, initialValue = createState(text.value, isSubmitting.value))

    val invalidKeySheet: StateFlow<ZashiConfirmationState?> =
        isInvalidKeySheetVisible
            .map { isVisible ->
                InvalidVKSheet
                    .create(
                        keyPrefix = ValidateUfvkUseCase.keyPrefixOf(VersionInfo.NETWORK),
                        onScanClick = ::onInvalidKeyScanClick,
                        onEditClick = ::hideInvalidKeySheet,
                    ).takeIf { isVisible }
            }.stateIn(viewModel = this, initialValue = null)

    /**
     * The paste screen is the root of the import flow: every later screen (scan, birthday, name,
     * keep-open, success) is opened on top of it, so this view model is cleared only once the whole
     * flow has left the back stack. The pending key goes with it, whichever way the flow ended.
     */
    override fun onCleared() {
        pendingImportRepository.end(root)
        super.onCleared()
    }

    private fun createState(
        text: String,
        isSubmitting: Boolean,
    ) = ImportVKState.create(
        text = text,
        isSubmitting = isSubmitting,
        onValueChange = ::onValueChange,
        onScanClick = ::onScanClick,
        onContinueClick = ::onContinueClick,
        onBack = ::onBack,
    )

    private fun onValueChange(value: String) {
        revision++
        fieldPaste.take(value)?.let { owner ->
            pasteOwner = owner.takeIf { ValidateUfvkUseCase.resemblesViewingKey(value) }
        }
        text.update { value }
    }

    private fun onScanClick() {
        val origin = navigationRouter.origins?.captureVisit(entryId) ?: return
        val version = ++revision
        navigationRouter.queueFromVisit(viewModelScope, entryId, { revision == version && origin.isCurrent() }) {
            clearPasted()
            NavigationCommand.Forward(listOf(ScanVKArgs))
        }
    }

    private fun onContinueClick() {
        if (submitJob?.isActive == true || text.value.isBlank()) return
        val origin = navigationRouter.origins?.captureVisit(entryId) ?: return
        val version = ++revision
        val submitted = text.value
        val permits = {
            revision == version && origin.isCurrent() && pendingImportRepository.snapshot().root === root
        }
        submitJob =
            viewModelScope.launch {
                isSubmitting.update { true }
                try {
                    val result = submitViewOnlyKey(submitted, permits = permits)
                    if (!permits()) return@launch
                    val route = result.nextRoute()
                    if (route == null) {
                        isInvalidKeySheetVisible.update { true }
                    } else {
                        clearPasted()
                        navigationRouter.queueFromVisit(viewModelScope, entryId, permits) {
                            NavigationCommand.Forward(listOf(route))
                        }
                    }
                } catch (e: ViewOnlyKeyCheckException) {
                    if (permits()) {
                        navigateToError.queueFromVisit(viewModelScope, entryId, permits, ErrorArgs.General(e))
                    }
                } finally {
                    isSubmitting.update { false }
                }
            }
    }

    private fun hideInvalidKeySheet() = isInvalidKeySheetVisible.update { false }

    /**
     * Hides the sheet first and opens the scanner once it has animated away.
     */
    private fun onInvalidKeyScanClick() {
        if (sheetJob?.isActive == true) return
        val origin = navigationRouter.origins?.captureVisit(entryId) ?: return
        val version = ++revision
        sheetJob =
            viewModelScope.launch {
                hideInvalidKeySheet()
                delay(350.milliseconds)
                if (revision == version && origin.isCurrent()) onScanClick()
            }
    }

    /**
     * Leaves the import: the running check is cancelled, the pending key forgotten and the
     * clipboard cleared when the key was pasted.
     */
    private fun onBack() {
        val origin = navigationRouter.origins?.captureVisit(entryId) ?: return
        val version = ++revision
        sheetJob?.cancel()
        submitJob?.cancel()
        navigationRouter.queueFromVisit(viewModelScope, entryId, { revision == version && origin.isCurrent() }) {
            clearPasted()
            val pending = pendingImportRepository.snapshot()
            if (pending.root === root) pending.value?.let { pendingImportRepository.replace(it, null) }
            NavigationCommand.Back
        }
    }

    private fun clearPasted() {
        fieldPaste.onRead(null)
        val owner = pasteOwner ?: return
        pasteOwner = null
        clearClipboard(owner)
    }
}
