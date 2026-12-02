package co.electriccoin.zcash.ui.screen.connectledger.handshake

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.exception.LedgerException
import cash.z.ecc.android.sdk.ledger.LedgerBluetoothDevice
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ledger.R
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.LedgerIssue
import co.electriccoin.zcash.ui.common.model.LedgerIssueContext
import co.electriccoin.zcash.ui.common.model.LedgerIssueKind
import co.electriccoin.zcash.ui.common.model.LedgerPairingTimedOutException
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletEnrollmentAccess
import co.electriccoin.zcash.ui.common.provider.WalletEnrollmentToken
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepository
import co.electriccoin.zcash.ui.common.repository.LedgerSelectedDeviceRepository
import co.electriccoin.zcash.ui.common.usecase.PairLedgerDeviceResult
import co.electriccoin.zcash.ui.common.usecase.PairLedgerDeviceUseCase
import co.electriccoin.zcash.ui.common.usecase.SelectWalletAccountUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.neworactive.HWNewOrActiveArgs
import co.electriccoin.zcash.ui.screen.connectledger.common.ForegroundBluetoothResult
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothRequest
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothPromptState
import co.electriccoin.zcash.ui.screen.connectledger.common.nextAt
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerErrorSheetState
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerIssueSheetBuilder
import co.electriccoin.zcash.ui.screen.connectledger.common.ledgerAlreadyAddedSheet
import co.electriccoin.zcash.ui.screen.connectledger.common.toEnrollmentIssue
import co.electriccoin.zcash.ui.screen.connectledger.connected.LedgerConnectedArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.showFrom
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Asks the Ledger the scan screen bonded with for its account, over a fresh link, once the user
 * has opened the Zcash app on it. The handshake starts as soon as the screen opens.
 *
 * The device, and the account the user chose for it on the scan screen, come from
 * [LedgerSelectedDeviceRepository]; when process death has emptied it, the flow falls back to the
 * wallet root. The transport each attempt opens is closed by the data
 * source before [PairLedgerDeviceUseCase] returns, and a running attempt is cancelled on back
 * and in [onCleared].
 */
@Suppress("TooManyFunctions")
class LedgerHandshakeVM(
    application: Application,
    private val pairLedgerDevice: PairLedgerDeviceUseCase,
    private val selectWalletAccount: SelectWalletAccountUseCase,
    private val ledgerSelectedDeviceRepository: LedgerSelectedDeviceRepository,
    private val navigateToError: NavigateToErrorUseCase,
    private val navigationRouter: NavigationRouter,
    private val walletEnrollment: WalletEnrollmentAccess,
    private val appAccess: AppAccessSession,
    private val repairTargetRepository: LedgerRepairTargetRepository,
    private val sourceEntryId: String? = null,
) : AndroidViewModel(application) {
    private val internalState = MutableStateFlow(LedgerHandshakeInternalState())

    private var handshakeJob: Job? = null
    private var selectAccountJob: Job? = null
    private val accountSelectionAction = MutableStateFlow<Any?>(null)
    private var backJob: Job? = null
    private val bluetoothResult =
        ForegroundBluetoothResult(viewModelScope, navigationRouter, sourceEntryId, ::acceptsDeviceCallback)
    private var automaticStart: Job? = null

    val state: StateFlow<LedgerHandshakeState> =
        combine(
            internalState,
            appAccess.grantChanges(),
            walletEnrollment.ownershipChanges,
            repairTargetRepository.repairTarget,
            if (sourceEntryId != null) navigationRouter.activeEntry else flowOf(null),
        ) { internal, _, _, _, _ ->
            createState(internal)
        }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = createState(internalState.value)
            )

    init {
        if (sourceEntryId == null) {
            startHandshake()
        } else {
            automaticStart = viewModelScope.launch {
                navigationRouter.activeEntry.first { it?.id == sourceEntryId && it.hostResumed }
                startHandshake()
            }
        }
    }

    override fun onCleared() {
        cancelHandshake()
        super.onCleared()
    }

    private fun createState(snapshot: LedgerHandshakeInternalState): LedgerHandshakeState {
        val internal = if (snapshot.issue != null && snapshot.retryPermission?.permits() == false) {
            snapshot.copy(issue = LedgerIssue.unknownWithoutRetry)
        } else {
            snapshot
        }
        val sheets = issueSheets(snapshot)
        val isConnecting = internal.phase == LedgerHandshakePhase.CONNECTING
        val completion = internal.completion
        val completed = completion?.permits?.invoke() == true
        val unavailable = completion != null && !completed
        return LedgerHandshakeState(
            title = stringRes(
                when {
                    completed -> R.string.ledger_handshake_completed_title
                    unavailable -> R.string.ledger_handshake_unavailable_title
                    else -> R.string.ledger_handshake_title
                }
            ),
            message = stringRes(
                when {
                    completed -> R.string.ledger_handshake_completed_message
                    unavailable -> R.string.ledger_handshake_unavailable_message
                    else -> R.string.ledger_handshake_message
                }
            ),
            isConnecting = isConnecting,
            primaryButton = completion?.let { completionButton(it, completed) }
                ?: createPrimaryButton(internal, sheets),
            errorSheet = if (internal.isSheetShown) createErrorSheet(internal, sheets) else null,
            permissionRequest = internal.permissionRequest,
            enableBluetoothRequest = internal.enableBluetoothRequest,
            onBack = ::onBack,
            showApprovalCallout = completion == null,
        )
    }

    /**
     * The Figma CTA slot: a disabled Connect while the Ledger is asked, and Retry, which pairs the
     * same device again, once an issue has stopped it. An issue only Settings or a missing radio can
     * fix words the button after the sheet's action, one that trying again cannot fix leaves the
     * disabled Connect, and an account already in the wallet offers Go to Account.
     */
    private fun createPrimaryButton(
        internal: LedgerHandshakeInternalState,
        sheets: LedgerIssueSheetBuilder,
    ): ButtonState {
        val alreadyAdded = internal.alreadyAdded
        val issue = internal.issue
        return when {

            alreadyAdded != null -> {
                ButtonState(
                    text = stringRes(R.string.ledger_error_alreadyAdded_primary),
                    onClick = { onGoToAccountClick(alreadyAdded) },
                )
            }

            issue != null && sheets.hasAction(issue) -> {
                ButtonState(
                    text = sheets.actionText(issue, tryAgainText = stringRes(R.string.ledger_handshake_retry)),
                    onClick = sheets.action(issue),
                )
            }

            else -> {
                ButtonState(
                    text = stringRes(R.string.ledger_scan_select_cta),
                    isEnabled = false,
                )
            }
        }
    }

    private fun completionButton(completion: LedgerSetupCompletion, permitsContinue: Boolean) = ButtonState(
        text = stringRes(
            if (permitsContinue) R.string.ledger_connect_continue else R.string.ledger_handshake_recovery_back
        ),
        onClick = { actOnCompletion(completion, permitsContinue) },
    )

    private fun createErrorSheet(
        internal: LedgerHandshakeInternalState,
        sheets: LedgerIssueSheetBuilder,
    ): LedgerErrorSheetState? {
        val alreadyAdded = internal.alreadyAdded
        val issue = internal.issue
        return when {
            alreadyAdded != null -> {
                ledgerAlreadyAddedSheet(
                    onGoToAccount = { onGoToAccountClick(alreadyAdded) },
                    onDismiss = ::onSheetDismissed,
                )
            }

            issue != null -> {
                sheets.sheet(issue)
            }

            else -> {
                null
            }
        }
    }

    private fun issueSheets(internal: LedgerHandshakeInternalState) =
        LedgerIssueSheetBuilder(
            canRequestPermissionsAgain = internal.canRequestPermissionsAgain,
            onTryAgain = {
                if (internal.issueToken != null && internalState.value.issueToken === internal.issueToken) {
                    startHandshake()
                }
            },
            onRequestPermissionsAgain = ::onRequestPermissionsAgainClick,
            onOpenSettings = ::onOpenSettingsClick,
            onEnableBluetooth = ::onEnableBluetoothClick,
            onClose = ::onBack,
            onDismiss = ::onSheetDismissed,
        )

    /**
     * Also restarts after a permissions issue: permissions revoked since the scan make the
     * handshake fail while the system dialog is still up, and granting them should not need
     * another tap.
     */
    fun onPermissionsGranted() {
        if (!acceptsDeviceCallback()) return
        val internal = internalState.value
        if (internal.phase == LedgerHandshakePhase.PERMISSION || internal.issue?.kind == LedgerIssueKind.PERMISSIONS) {
            startHandshake()
        }
    }

    fun onPermissionsDenied(canRequestAgain: Boolean) {
        if (!acceptsDeviceCallback()) return
        val retryPermission = internalState.value.retryPermission
        cancelHandshake()
        internalState.update { it.copy(canRequestPermissionsAgain = canRequestAgain) }
        showIssue(LedgerIssue.permissions, retryPermission)
    }

    /**
     * The system dialog turned Bluetooth on, so the handshake can be tried again.
     */
    fun onBluetoothEnabled() = bluetoothResult.deliver {
        startHandshake()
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

    /**
     * Each attempt opens a fresh transport to the device the scan screen bonded with. A running
     * attempt is left alone before the device is looked up, so a restart can never unwind the flow
     * under it.
     */
    private fun startHandshake() {
        val pending = internalState.value
        val canContinueSetup = pending.completion?.permits?.invoke() == true
        if (!acceptsDeviceCallback() || handshakeJob?.isActive == true || canContinueSetup) return
        startAuthorizedHandshake(pending.retryPermission)
    }

    private fun startAuthorizedHandshake(retryPermission: LedgerRetryAuthority?) {
        if (retryPermission?.permits() == false) {
            showIssue(LedgerIssue.unknownWithoutRetry)
            return
        }
        val ownerEntry = sourceEntryId?.let { navigationRouter.activeEntry.value }
        val appGrant = appAccess.captureCurrentGrant()
        val originalTarget = repairTargetRepository.repairTarget.value
        val owner = walletEnrollment.capture()?.takeIf { appGrant() }
        val device = ledgerSelectedDeviceRepository.get()
        val zip32AccountIndex = ledgerSelectedDeviceRepository.getZip32AccountIndex()
        if (owner == null || device == null || zip32AccountIndex == null) {
            if (owner != null) {
                navigationRouter.stageResultFrom(sourceEntryId, appGrant) { NavigationCommand.BackToRoot }
            } else {
                showIssue(LedgerIssue.unknownWithoutRetry)
            }
            return
        }
        val retainedPermission = retryPermission ?: LedgerRetryAuthority(ownsIntent = {
            appGrant() && walletEnrollment.permits(owner) &&
                repairTargetRepository.repairTarget.value === originalTarget
        })
        internalState.update {
            it.copy(
                phase = LedgerHandshakePhase.CONNECTING,
                issue = null,
                issueToken = null,
                alreadyAdded = null,
                completion = null,
                retryPermission = retainedPermission,
                isSheetShown = false,
            )
        }
        handshakeJob = viewModelScope.launch {
            handshake(device, zip32AccountIndex, ownerEntry, appGrant, owner, retainedPermission)
        }
    }

    /**
     * On success this screen is replaced, so backing out of the birthday screens lands on the
     * open-the-app screen rather than on a finished handshake. An account that was only missing its
     * binding, or is being paired again, needs no birthday: it is connected again at once. The wrong
     * Ledger shows its issue, and Try again pairs the same device again, which may have switched
     * seeds since.
     *
     * The phone bonded with the device on the scan screen, so a lost connection here, including the
     * handshake running out of time, reads as a device that disconnected during setup.
     *
     * A result that arrives after back has cancelled the attempt is dropped, so it cannot navigate
     * over the screen the user went back to.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun handshake(
        device: LedgerBluetoothDevice,
        zip32AccountIndex: Zip32AccountIndex,
        origin: ActiveNavigationEntry?,
        originalGrant: () -> Boolean,
        owner: WalletEnrollmentToken,
        retryPermission: LedgerRetryAuthority,
    ) {
        val job = currentCoroutineContext().job
        val stillAuthorized = { originalGrant() && walletEnrollment.permits(owner) }
        val ownsAttempt = {
            stillAuthorized() && retryPermission.permits() &&
                navigationRouter.isAtActivation(origin, continuousForeground = true)
        }
        if (!retryPermission.permits()) {
            showIssue(LedgerIssue.unknownWithoutRetry)
            return
        }
        val admittedIntent = retryPermission.afterAdmission()
        try {
            val result = pairLedgerDevice(device, zip32AccountIndex) { job.isActive && ownsAttempt() }
            currentCoroutineContext().ensureActive()
            val originalRetryStillValid = result is PairLedgerDeviceResult.Rebound || retryPermission.permits()
            if (stillAuthorized() && originalRetryStillValid) {
                showPairingResult(result, owner, origin, stillAuthorized, ownsAttempt, admittedIntent)
            } else {
                showIssue(LedgerIssue.unknownWithoutRetry)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (ownsAttempt()) showHandshakeFailure(e, admittedIntent) else showIssue(LedgerIssue.unknownWithoutRetry)
        }
    }

    private fun showPairingResult(
        result: PairLedgerDeviceResult,
        owner: WalletEnrollmentToken,
        origin: ActiveNavigationEntry?,
        stillAuthorized: () -> Boolean,
        ownsAttempt: () -> Boolean,
        retryPermission: LedgerRetryAuthority,
    ) {
        when (result) {
            PairLedgerDeviceResult.Paired ->
                finishSetup(
                    origin,
                    LedgerSetupCompletion(HWNewOrActiveArgs(HWWalletEnrollment.Ledger), stillAuthorized),
                )

            is PairLedgerDeviceResult.Rebound ->
                finishSetup(origin, LedgerSetupCompletion(LedgerConnectedArgs, stillAuthorized))

            PairLedgerDeviceResult.Superseded -> showIssue(LedgerIssue.unknownWithoutRetry)
            is PairLedgerDeviceResult.Interrupted -> {
                val interrupted = retryPermission.afterInterruption {
                    result.permitsRetry() && navigationRouter.isAtActivation(origin)
                }
                showIssue(LedgerIssue.unknown, interrupted)
            }
            is PairLedgerDeviceResult.AlreadyAdded -> {
                if (ownsAttempt()) showAlreadyAdded(ExistingLedgerAccount(result.account, owner))
                else showIssue(LedgerIssue.unknownWithoutRetry)
            }
            PairLedgerDeviceResult.WrongLedger -> {
                Twig.warn { "Ledger enrollment: the Ledger is not the account's" }
                if (ownsAttempt()) showIssue(LedgerIssue.wrongDevice, retryPermission)
                else showIssue(LedgerIssue.unknownWithoutRetry)
            }
        }
    }

    private fun finishSetup(origin: ActiveNavigationEntry?, completion: LedgerSetupCompletion) {
        internalState.update { it.copy(phase = LedgerHandshakePhase.IDLE, completion = completion) }
        stageCompletion(origin, completion)
    }

    private fun actOnCompletion(completion: LedgerSetupCompletion, permitsContinue: Boolean) {
        if (!acceptsDeviceCallback() || internalState.value.completion !== completion) return
        if (completion.permits() != permitsContinue) return
        if (permitsContinue) {
            stageCompletion(sourceEntryId?.let { navigationRouter.activeEntry.value }, completion)
        } else {
            onBack()
        }
    }

    private fun stageCompletion(origin: ActiveNavigationEntry?, completion: LedgerSetupCompletion) {
        val canDeliver = {
            internalState.value.completion === completion &&
                completion.permits() &&
                navigationRouter.isAtActivation(origin)
        }
        navigationRouter.stageResultFrom(sourceEntryId, canDeliver) {
            NavigationCommand.Replace(listOf(completion.destination))
        }
    }

    private fun showHandshakeFailure(failure: Exception, retryPermission: LedgerRetryAuthority) {
        when (failure) {
            is LedgerPairingTimedOutException -> {
                Twig.warn { "Ledger enrollment failed: ${failure.javaClass.simpleName}" }
                showIssue(LedgerIssue.disconnectedDuringSetup, retryPermission)
            }

            is LedgerException -> showIssue(failure.toEnrollmentIssue(LedgerIssueContext.ENROLLMENT), retryPermission)

            else -> {
                internalState.update {
                    it.copy(
                        phase = LedgerHandshakePhase.IDLE,
                        issue = LedgerIssue.unknown,
                        issueToken = Any(),
                        retryPermission = retryPermission,
                        isSheetShown = false,
                    )
                }
                navigateToError.showFrom(sourceEntryId, ErrorArgs.General(failure))
            }
        }
    }

    private fun onGoToAccountClick(existing: ExistingLedgerAccount) {
        if (!acceptsDeviceCallback() || selectAccountJob?.isActive == true) return
        val grant = appAccess.captureCurrentGrant()
        if (!grant()) return
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        val action = Any()
        accountSelectionAction.value = action
        val ownsAction = { accountSelectionAction.value === action && internalState.value.alreadyAdded == existing }
        val canDeliver = { ownsAction() && grant() && walletEnrollment.permits(existing.owner) }
        selectAccountJob = viewModelScope.launch {
            val selectionJob = currentCoroutineContext().job
            val originalVisit = { navigationRouter.isAtActivation(origin, continuousForeground = true) }
            val canSelect = { selectionJob.isActive && originalVisit() && canDeliver() }
            val selected = writeSelection(existing, canSelect, canDeliver)
            if (selected == true) {
                navigationRouter.stageResultFrom(sourceEntryId, canDeliver) {
                    NavigationCommand.BackToRoot
                }
            } else if (selected == null && canDeliver() && acceptsDeviceCallback()) {
                showIssue(LedgerIssue.unknownWithoutRetry)
            }
        }
    }

    private suspend fun writeSelection(
        existing: ExistingLedgerAccount,
        canSelect: () -> Boolean,
        canDeliver: () -> Boolean,
    ): Boolean? = try {
        walletEnrollment.write(existing.owner) {
            selectWalletAccount.selectIfAllowed(existing.account, canSelect)
        }
    } catch (failure: IOException) {
        navigateToError.showFrom(sourceEntryId, ErrorArgs.General(failure), isStillAllowed = canDeliver)
        false
    }

    /**
     * Re-launches the runtime request the screen owns.
     */
    private fun onRequestPermissionsAgainClick() {
        if (!acceptsDeviceCallback()) return
        internalState.update {
            it.copy(
                isSheetShown = false,
                phase = LedgerHandshakePhase.PERMISSION,
                permissionRequest = it.permissionRequest.nextAt(navigationRouter, sourceEntryId),
            )
        }
    }

    /**
     * Back to [LedgerHandshakePhase.PERMISSION]: returning from Settings with the permission
     * granted restarts the handshake through the screen's ON_RESUME hook.
     */
    private fun onOpenSettingsClick() {
        if (!acceptsDeviceCallback()) return
        internalState.update { it.copy(isSheetShown = false, phase = LedgerHandshakePhase.PERMISSION) }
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
        if (internalState.value.alreadyAdded != null) cancelAccountSelection()
        internalState.update { it.copy(isSheetShown = false) }
    }

    /**
     * A handshake still waiting on the device is dropped at once rather than when the screen is
     * disposed, so the device is not left holding an export nobody will read.
     */
    private fun onBack() {
        if (backJob?.isActive == true) return
        bluetoothResult.cancel()
        cancelAccountSelection()
        automaticStart?.cancel()
        cancelHandshake()
        backJob = viewModelScope.launch { navigationRouter.commitFrom(sourceEntryId) { NavigationCommand.Back } }
    }

    private fun cancelAccountSelection() {
        accountSelectionAction.value = null
        selectAccountJob?.cancel()
        selectAccountJob = null
    }

    private fun cancelHandshake() {
        navigationRouter.discardResultFrom(sourceEntryId)
        handshakeJob?.cancel()
        handshakeJob = null
    }

    private fun showIssue(issue: LedgerIssue, retryPermission: LedgerRetryAuthority? = null) {
        internalState.update {
            it.copy(
                phase = LedgerHandshakePhase.IDLE,
                issue = issue,
                issueToken = Any(),
                alreadyAdded = null,
                completion = null,
                retryPermission = retryPermission,
                isSheetShown = true,
            )
        }
    }

    private fun showAlreadyAdded(account: ExistingLedgerAccount) {
        internalState.update {
            it.copy(
                phase = LedgerHandshakePhase.IDLE,
                issue = null,
                alreadyAdded = account,
                isSheetShown = true,
            )
        }
    }
}

private class LedgerRetryAuthority(
    private val ownsIntent: () -> Boolean,
    private val ownsInterruption: (() -> Boolean)? = null,
) {
    fun permits() = ownsIntent() && ownsInterruption?.invoke() != false

    fun afterAdmission() = LedgerRetryAuthority(ownsIntent)

    fun afterInterruption(permitsRetry: () -> Boolean) = LedgerRetryAuthority(ownsIntent, permitsRetry)
}

private data class LedgerHandshakeInternalState(
    val phase: LedgerHandshakePhase = LedgerHandshakePhase.CONNECTING,
    val issue: LedgerIssue? = null,
    val issueToken: Any? = null,
    val alreadyAdded: ExistingLedgerAccount? = null,
    val completion: LedgerSetupCompletion? = null,
    val retryPermission: LedgerRetryAuthority? = null,
    val isSheetShown: Boolean = false,
    val canRequestPermissionsAgain: Boolean = false,
    val permissionRequest: LedgerBluetoothRequest? = null,
    val enableBluetoothRequest: LedgerBluetoothRequest? = null,
)

private class LedgerSetupCompletion(val destination: Any, val permits: () -> Boolean)

private data class ExistingLedgerAccount(val account: WalletAccount, val owner: WalletEnrollmentToken)

private enum class LedgerHandshakePhase {
    PERMISSION,
    CONNECTING,
    IDLE,
}
