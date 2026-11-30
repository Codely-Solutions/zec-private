package co.electriccoin.zcash.ui.screen.connectledger.openapp

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.exception.LedgerException
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ledger.R
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.LedgerIssue
import co.electriccoin.zcash.ui.common.model.LedgerIssueContext
import co.electriccoin.zcash.ui.common.model.LedgerIssueKind
import co.electriccoin.zcash.ui.common.model.LedgerPairingTimedOutException
import co.electriccoin.zcash.ui.common.usecase.OpenLedgerZcashAppResult
import co.electriccoin.zcash.ui.common.usecase.OpenLedgerZcashAppUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.connectledger.common.ForegroundBluetoothResult
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothRequest
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothPromptState
import co.electriccoin.zcash.ui.screen.connectledger.common.nextAt
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerIssueSheetBuilder
import co.electriccoin.zcash.ui.screen.connectledger.common.toEnrollmentIssue
import co.electriccoin.zcash.ui.screen.connectledger.handshake.LedgerHandshakeArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.showFrom
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Asks the Ledger the scan screen bonded with to open the Zcash app as soon as the screen opens,
 * and moves on to the handshake once the app runs. The user confirms the request on the device.
 *
 * The request runs only once on its own, and not at all when [LedgerOpenAppArgs.autoOpen] is off
 * because the scan screen found the app open and went straight on to the handshake: coming back
 * from the handshake leaves the page idle, so the already open app does not bounce the user forward
 * again, and the page button asks again.
 * Failures open the same sheets as the other enrollment screens; the phone bonded with the device
 * on the scan screen already, so a lost connection here reads as a device that disconnected during
 * setup rather than a failed pairing. When process death has emptied
 * the selected device, the flow falls back to the wallet root. A running request is cancelled on
 * back and in [onCleared].
 */
@Suppress("TooManyFunctions")
class LedgerOpenAppVM(
    args: LedgerOpenAppArgs,
    application: Application,
    private val openLedgerZcashApp: OpenLedgerZcashAppUseCase,
    private val navigateToError: NavigateToErrorUseCase,
    private val navigationRouter: NavigationRouter,
    private val sourceEntryId: String? = null,
) : AndroidViewModel(application) {
    private val internalState =
        MutableStateFlow(
            LedgerOpenAppInternalState(
                phase = if (args.autoOpen) LedgerOpenAppPhase.OPENING else LedgerOpenAppPhase.IDLE
            )
        )

    private var openAppJob: Job? = null
    private var backJob: Job? = null
    private val bluetoothResult =
        ForegroundBluetoothResult(viewModelScope, navigationRouter, sourceEntryId, ::acceptsDeviceCallback)
    private var automaticStart: Job? = null

    val state: StateFlow<LedgerOpenAppState> =
        internalState
            .map { createState(it) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = createState(internalState.value)
            )

    init {
        if (args.autoOpen) {
            if (sourceEntryId == null) {
                startOpenApp()
            } else {
                automaticStart = viewModelScope.launch {
                    navigationRouter.activeEntry.first { it?.id == sourceEntryId && it.hostResumed }
                    startOpenApp()
                }
            }
        }
    }

    override fun onCleared() {
        cancelOpenApp()
        super.onCleared()
    }

    private fun createState(internal: LedgerOpenAppInternalState): LedgerOpenAppState {
        val sheets = issueSheets(internal)
        val issue = internal.issue
        return LedgerOpenAppState(
            primaryButton = createPrimaryButton(internal, sheets),
            errorSheet = if (internal.isSheetShown && issue != null) sheets.sheet(issue) else null,
            permissionRequest = internal.permissionRequest,
            enableBluetoothRequest = internal.enableBluetoothRequest,
            onBack = ::onBack,
        )
    }

    /**
     * The page button stays Continue: it asks the Ledger again after an issue that trying again
     * fixes, and only an issue needing Settings or no Bluetooth at all words it after the sheet's
     * action. An issue that trying again cannot fix leaves only a disabled Continue.
     */
    private fun createPrimaryButton(
        internal: LedgerOpenAppInternalState,
        sheets: LedgerIssueSheetBuilder,
    ): ButtonState {
        val issue = internal.issue
        val isOpening = internal.phase == LedgerOpenAppPhase.OPENING
        return when {
            issue != null && !isOpening && sheets.hasAction(issue) -> {
                ButtonState(
                    text = sheets.actionText(issue, tryAgainText = stringRes(R.string.ledger_connect_continue)),
                    onClick = sheets.action(issue),
                )
            }

            issue != null && !isOpening -> {
                ButtonState(
                    text = stringRes(R.string.ledger_connect_continue),
                    isEnabled = false,
                )
            }

            else -> {
                ButtonState(
                    text = stringRes(R.string.ledger_connect_continue),
                    isEnabled = !isOpening,
                    isLoading = isOpening,
                    onClick = ::startOpenApp,
                )
            }
        }
    }

    private fun issueSheets(internal: LedgerOpenAppInternalState) =
        LedgerIssueSheetBuilder(
            canRequestPermissionsAgain = internal.canRequestPermissionsAgain,
            onTryAgain = ::startOpenApp,
            onRequestPermissionsAgain = ::onRequestPermissionsAgainClick,
            onOpenSettings = ::onOpenSettingsClick,
            onEnableBluetooth = ::onEnableBluetoothClick,
            onClose = ::onBack,
            onDismiss = ::onSheetDismissed,
        )

    /**
     * Restarts only after a permissions issue, never on a plain resume: the screen reports granted
     * permissions on every resume, including the return from the handshake.
     */
    fun onPermissionsGranted() {
        if (!acceptsDeviceCallback()) return
        val internal = internalState.value
        if (internal.phase == LedgerOpenAppPhase.PERMISSION || internal.issue?.kind == LedgerIssueKind.PERMISSIONS) {
            startOpenApp()
        }
    }

    fun onPermissionsDenied(canRequestAgain: Boolean) {
        if (!acceptsDeviceCallback()) return
        cancelOpenApp()
        internalState.update { it.copy(canRequestPermissionsAgain = canRequestAgain) }
        showIssue(LedgerIssue.permissions)
    }

    /**
     * The system dialog turned Bluetooth on, so the request can be tried again.
     */
    fun onBluetoothEnabled() = bluetoothResult.deliver {
        startOpenApp()
    }

    internal val bluetoothPromptState = LedgerBluetoothPromptState()

    internal fun acceptsDeviceCallback() =
        backJob?.isActive != true && navigationRouter.isForegroundAtEntry(sourceEntryId)

    /**
     * The user declined the system dialog, so the Bluetooth sheet it was opened from comes back.
     */
    fun onBluetoothEnableDeclined() = bluetoothResult.deliver {
        internalState.update { it.copy(isSheetShown = it.issue != null) }
    }

    private fun startOpenApp() {
        if (!acceptsDeviceCallback() || openAppJob?.isActive == true) return
        internalState.update {
            it.copy(
                phase = LedgerOpenAppPhase.OPENING,
                issue = null,
                isSheetShown = false,
            )
        }
        openAppJob = viewModelScope.launch { openApp() }
    }

    /**
     * On success the page goes back to idle behind the handshake, so returning to it waits for the
     * user instead of asking the device again. A request that runs out of time reads as a device
     * that disconnected during setup, as on the handshake. A result that arrives after back has
     * cancelled the request is dropped, so it cannot push the handshake over the screen the user
     * went back to.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun openApp() {
        try {
            val result = openLedgerZcashApp()
            currentCoroutineContext().ensureActive()
            when (result) {
                OpenLedgerZcashAppResult.Opened -> {
                    internalState.update { it.copy(phase = LedgerOpenAppPhase.IDLE) }
                    navigationRouter.stageResultFrom(sourceEntryId) {
                        NavigationCommand.Forward(listOf(LedgerHandshakeArgs))
                    }
                }

                OpenLedgerZcashAppResult.NoDevice -> {
                    internalState.update { it.copy(phase = LedgerOpenAppPhase.IDLE) }
                    navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.BackToRoot }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: LedgerPairingTimedOutException) {
            currentCoroutineContext().ensureActive()
            Twig.warn { "Ledger enrollment failed: ${e.javaClass.simpleName}" }
            showIssue(LedgerIssue.disconnectedDuringSetup)
        } catch (e: LedgerException) {
            currentCoroutineContext().ensureActive()
            showIssue(e.toEnrollmentIssue(LedgerIssueContext.ENROLLMENT))
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            internalState.update {
                it.copy(
                    phase = LedgerOpenAppPhase.IDLE,
                    issue = LedgerIssue.unknown,
                    isSheetShown = false,
                )
            }
            navigateToError.showFrom(sourceEntryId, ErrorArgs.General(e))
        }
    }

    private fun cancelOpenApp() {
        navigationRouter.discardResultFrom(sourceEntryId)
        openAppJob?.cancel()
        openAppJob = null
    }

    /**
     * Re-launches the runtime request the screen owns.
     */
    private fun onRequestPermissionsAgainClick() {
        if (!acceptsDeviceCallback()) return
        internalState.update {
            it.copy(
                isSheetShown = false,
                phase = LedgerOpenAppPhase.PERMISSION,
                permissionRequest = it.permissionRequest.nextAt(navigationRouter, sourceEntryId),
            )
        }
    }

    /**
     * Back to [LedgerOpenAppPhase.PERMISSION]: returning from Settings with the permission granted
     * restarts the request through the screen's ON_RESUME hook.
     */
    private fun onOpenSettingsClick() {
        if (!acceptsDeviceCallback()) return
        internalState.update { it.copy(isSheetShown = false, phase = LedgerOpenAppPhase.PERMISSION) }
        getApplication<Application>().startActivity(
            SettingsUtil.newSettingsIntent(getApplication<Application>().packageName)
        )
    }

    private fun onEnableBluetoothClick() {
        if (!acceptsDeviceCallback()) return
        internalState.update {
            it.copy(
                isSheetShown = false,
                enableBluetoothRequest = it.enableBluetoothRequest.nextAt(navigationRouter, sourceEntryId),
            )
        }
    }

    private fun onSheetDismissed() {
        internalState.update { it.copy(isSheetShown = false) }
    }

    private fun onBack() {
        if (backJob?.isActive == true) return
        bluetoothResult.cancel()
        automaticStart?.cancel()
        cancelOpenApp()
        internalState.update { it.copy(phase = LedgerOpenAppPhase.IDLE) }
        backJob = viewModelScope.launch { navigationRouter.commitFrom(sourceEntryId) { NavigationCommand.Back } }
    }

    private fun showIssue(issue: LedgerIssue) {
        internalState.update {
            it.copy(
                phase = LedgerOpenAppPhase.IDLE,
                issue = issue,
                isSheetShown = true,
            )
        }
    }
}

private data class LedgerOpenAppInternalState(
    val phase: LedgerOpenAppPhase = LedgerOpenAppPhase.OPENING,
    val issue: LedgerIssue? = null,
    val isSheetShown: Boolean = false,
    val canRequestPermissionsAgain: Boolean = false,
    val permissionRequest: LedgerBluetoothRequest? = null,
    val enableBluetoothRequest: LedgerBluetoothRequest? = null,
)

private enum class LedgerOpenAppPhase {
    PERMISSION,
    OPENING,
    IDLE,
}
