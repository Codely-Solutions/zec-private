package co.electriccoin.zcash.ui.screen.signledgertransaction

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ledger.R
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.common.model.LedgerIssue
import co.electriccoin.zcash.ui.common.model.LedgerIssueKind
import co.electriccoin.zcash.ui.common.model.LedgerIssueRetry
import co.electriccoin.zcash.ui.common.model.LedgerSigningState
import co.electriccoin.zcash.ui.common.usecase.CancelLedgerSigningUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToLedgerRepairUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveLedgerSigningStateUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.RetryLedgerSigningUseCase
import co.electriccoin.zcash.ui.common.usecase.SelectLedgerSigningDeviceUseCase
import co.electriccoin.zcash.ui.common.usecase.StartLedgerSigningUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerDeviceItemState
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerDeviceRowRole
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothRequest
import co.electriccoin.zcash.ui.screen.connectledger.common.LedgerBluetoothPromptState
import co.electriccoin.zcash.ui.screen.connectledger.common.nextAt
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.design.R as DesignR

/**
 * Drives the Ledger sign sheet. The session itself lives in the repository; this renders its phase,
 * forwards the user's choices and owns only what the screen's Bluetooth gate reports. Device
 * identifiers are used as selection keys only.
 *
 * Signing starts once the gate reports the permissions granted, which it also does on every resume,
 * so coming back from Settings with the permission granted starts the session without a tap.
 *
 * Cancel is disabled once the device has signed, as submission is then under way. System back
 * cancels the transaction only once an issue is shown; while the session is under way it does
 * nothing. A sheet that goes away any other way stops the session it leaves behind.
 *
 * An empty repository at start means the process was recreated under the sheet: there is nothing
 * left to sign, so the wallet root is shown instead.
 */
@Suppress("TooManyFunctions")
class LedgerSignVM(
    application: Application,
    private val observeLedgerSigningState: ObserveLedgerSigningStateUseCase,
    private val observeProposal: ObserveProposalUseCase,
    private val startLedgerSigning: StartLedgerSigningUseCase,
    private val selectLedgerSigningDevice: SelectLedgerSigningDeviceUseCase,
    private val retryLedgerSigning: RetryLedgerSigningUseCase,
    private val cancelLedgerSigning: CancelLedgerSigningUseCase,
    private val navigateToLedgerRepair: NavigateToLedgerRepairUseCase,
    private val navigationRouter: NavigationRouter,
    private val sourceEntryId: String? = null,
) : AndroidViewModel(application) {
    private val contentEntryId = sourceEntryId?.let { source ->
        navigationRouter.activeEntry.value?.takeIf { it.id == source }?.contentEntryId
    }

    private val permissionDenial = MutableStateFlow<PermissionDenial?>(null)

    private val permissionRequest = MutableStateFlow<LedgerBluetoothRequest?>(null)

    private val enableBluetoothRequest = MutableStateFlow<LedgerBluetoothRequest?>(null)

    private val hasProposal = CompletableDeferred<Boolean>()
    private val canceled = MutableStateFlow(false)

    private var repairJob: Job? = null
    private var repairActivation: Long? = null
    private var closing = false

    val state: StateFlow<LedgerSignSheetState?> =
        combine(
            observeLedgerSigningState(),
            permissionDenial,
            permissionRequest,
            enableBluetoothRequest,
            canceled,
        ) { signingState, denial, permissionPrompt, enablePrompt, isCanceled ->
            val content = if (isCanceled) canceledContent() else createContent(signingState, denial)
            LedgerSignSheetState(
                content = content,
                cancelButton =
                    ButtonState(
                        text = stringRes(if (isCanceled) DesignR.string.general_close else R.string.ledger_sign_cancel),
                        isEnabled = isCanceled || signingState != LedgerSigningState.Signed,
                        onClick = ::onCancelClick,
                    ),
                permissionRequest = permissionPrompt.takeUnless { isCanceled },
                enableBluetoothRequest = enablePrompt.takeUnless { isCanceled },
                onBack = { onBack(content) },
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    init {
        viewModelScope.launch {
            val isPresent = observeProposal.observeNullable().first() != null
            hasProposal.complete(isPresent)
            if (!isPresent) {
                navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.BackToRoot }
            }
        }
    }

    /**
     * Starts the session when none has run yet, or restarts one that failed for want of the
     * permissions; a session already under way is left alone.
     */
    fun onPermissionsGranted() {
        if (!acceptsDeviceCallback()) return
        val activation = sourceEntryId?.let { navigationRouter.activeEntry.value?.routeActivation }
        permissionDenial.update { null }
        viewModelScope.launch {
            if (!hasProposal.await() || !acceptsDeviceCallback()) return@launch
            val isSameEntry = sourceEntryId == null || navigationRouter.activeEntry.value?.routeActivation == activation
            if (!isSameEntry) return@launch
            when (val signingState = observeLedgerSigningState().value) {
                null -> {
                    startLedgerSigning(sourceEntryId)
                }

                is LedgerSigningState.Failed -> {
                    if (signingState.issue.kind == LedgerIssueKind.PERMISSIONS) retryLedgerSigning()
                }

                LedgerSigningState.Signed -> return@launch
                else -> startLedgerSigning(sourceEntryId)
            }
        }
    }

    fun onPermissionsDenied(canRequestAgain: Boolean) {
        if (!acceptsDeviceCallback()) return
        permissionDenial.update { PermissionDenial(canRequestAgain) }
    }

    /**
     * The system dialog turned Bluetooth on; the failed session can now look for the device again.
     */
    fun onBluetoothEnabled() = onTryAgainClick()

    internal val bluetoothPromptState = LedgerBluetoothPromptState()

    internal fun acceptsDeviceCallback() =
        !canceled.value && !closing && navigationRouter.isForegroundAtEntry(sourceEntryId)

    /**
     * The user declined the system dialog; the Bluetooth issue is still on the sheet, so there is
     * nothing to restore.
     */
    fun onBluetoothEnableDeclined() = Unit

    private fun canceledContent() = LedgerSignContent.Issue(
        icon = R.drawable.ic_ledger_alert_circle,
        isBadge = true,
        title = stringRes(R.string.ledger_sign_canceled_title),
        message = stringRes(R.string.ledger_sign_canceled_message),
        primary = null,
    )

    private fun createContent(
        signingState: LedgerSigningState?,
        denial: PermissionDenial?,
    ): LedgerSignContent {
        if (denial != null) {
            return issueContent(LedgerIssue.permissions, denial.canRequestAgain)
        }
        val body = body(signingState)
        return when (signingState) {
            null,
            LedgerSigningState.Scanning -> {
                progress(body, R.string.ledger_sign_scanning)
            }

            is LedgerSigningState.Selecting -> {
                devicesContent(body, signingState)
            }

            LedgerSigningState.Connecting -> {
                progress(body, R.string.ledger_sign_connecting)
            }

            LedgerSigningState.OpeningZcashApp -> {
                progress(body, R.string.ledger_sign_openingApp)
            }

            LedgerSigningState.Preparing -> {
                progress(body, R.string.ledger_sign_preparing)
            }

            is LedgerSigningState.Streaming -> {
                progress(body, R.string.ledger_sign_streaming)
            }

            LedgerSigningState.AwaitingReview -> {
                progress(body, R.string.ledger_sign_awaitingReview)
            }

            LedgerSigningState.Signing,
            LedgerSigningState.Signed -> {
                progress(body, R.string.ledger_sign_signing)
            }

            is LedgerSigningState.Failed -> {
                issueContent(signingState.issue, canRequestPermissionsAgain = false)
            }
        }
    }

    /**
     * Once the device shows the transaction, the line under the title asks for its confirmation;
     * before that, it asks to keep the device ready.
     */
    private fun body(signingState: LedgerSigningState?) =
        when (signingState) {
            LedgerSigningState.AwaitingReview,
            LedgerSigningState.Signing,
            LedgerSigningState.Signed -> {
                stringRes(R.string.ledger_sign_body_review)
            }

            else -> {
                stringRes(R.string.ledger_sign_body_beforeReview)
            }
        }

    private fun progress(
        body: StringResource,
        @StringRes status: Int,
    ) = LedgerSignContent.Progress(
        body = body,
        status = stringRes(status),
    )

    /**
     * A tap on a device connects to it; the repository takes only the first one while the picker
     * is open.
     */
    private fun devicesContent(
        body: StringResource,
        selecting: LedgerSigningState.Selecting,
    ) = LedgerSignContent.Devices(
        body = body,
        title = stringRes(R.string.ledger_sign_select_title),
        devices =
            selecting.devices.map { device ->
                LedgerDeviceItemState(
                    name = stringRes(device.name),
                    isSelected = false,
                    isEnabled = true,
                    role = LedgerDeviceRowRole.BUTTON,
                    onClick = { if (acceptsDeviceCallback()) selectLedgerSigningDevice(device.identifier) },
                )
            },
    )

    private fun issueContent(
        issue: LedgerIssue,
        canRequestPermissionsAgain: Boolean,
    ) = LedgerSignContent.Issue(
        icon = issue.icon,
        isBadge = issue.isBadge,
        title = issue.title,
        message = issue.message,
        primary = issuePrimary(issue, canRequestPermissionsAgain),
    )

    /**
     * A permission the system can still ask for is requested again in-app; one denied for good
     * only Settings can grant. Bluetooth that is off is turned on through the system dialog. An
     * account without a Ledger pairing is paired again through the connect flow. Kinds nothing in
     * the app can fix, and every issue that trying again cannot fix, leave Cancel Transaction as
     * the only way on.
     */
    private fun issuePrimary(
        issue: LedgerIssue,
        canRequestPermissionsAgain: Boolean,
    ): ButtonState? =
        when (issue.kind) {
            LedgerIssueKind.PERMISSIONS -> {
                if (canRequestPermissionsAgain) {
                    tryAgain(::onRequestPermissionsAgainClick)
                } else {
                    ButtonState(
                        text = stringRes(R.string.ledger_error_permissions_cta),
                        onClick = ::onOpenSettingsClick,
                    )
                }
            }

            LedgerIssueKind.BLUETOOTH_OFF -> {
                tryAgain(::onEnableBluetoothClick)
            }

            LedgerIssueKind.UNBOUND -> {
                ButtonState(
                    text = stringRes(R.string.ledger_sign_error_unbound_cta),
                    onClick = ::onPairLedgerClick,
                )
            }

            LedgerIssueKind.BLUETOOTH_UNAVAILABLE,
            LedgerIssueKind.NOT_SIGNABLE -> {
                null
            }

            else -> {
                if (issue.retry == LedgerIssueRetry.NONE) null else tryAgain(::onTryAgainClick)
            }
        }

    private fun tryAgain(onClick: () -> Unit) =
        ButtonState(
            text = stringRes(R.string.ledger_error_tryAgain),
            onClick = onClick,
        )

    private fun onTryAgainClick() {
        if (acceptsDeviceCallback()) retryLedgerSigning()
    }

    /**
     * The denial stays on the sheet while the system asks again; the gate reports the answer.
     */
    private fun onRequestPermissionsAgainClick() {
        if (acceptsDeviceCallback()) permissionRequest.update { it.nextAt(navigationRouter, sourceEntryId) }
    }

    private fun onEnableBluetoothClick() {
        if (acceptsDeviceCallback()) enableBluetoothRequest.update { it.nextAt(navigationRouter, sourceEntryId) }
    }

    /**
     * The gate's resume check reports the permissions granted on the way back, which starts the
     * session.
     */
    private fun onOpenSettingsClick() {
        if (!acceptsDeviceCallback()) return
        getApplication<Application>().startActivity(
            SettingsUtil.newSettingsIntent(getApplication<Application>().packageName)
        )
    }

    private fun onCancelClick() {
        if (closing || !navigationRouter.isForegroundAtEntry(sourceEntryId)) return
        if (sourceEntryId == null) {
            cancelLedgerSigning()
        } else {
            val origin = navigationRouter.activeEntry.value
            if (!canceled.value && !cancelLedgerSigning(navigateBack = false)) return
            closing = true
            // Cancellation stays final for this sheet if the navigation host refuses Back.
            canceled.value = true
            repairJob?.cancel()
            viewModelScope.launch {
                val committed =
                    navigationRouter.commitFrom(
                        sourceEntryId,
                        isStillAllowed = { navigationRouter.isAtActivation(origin, continuousForeground = true) },
                    ) { NavigationCommand.Back }
                if (!committed) closing = false
            }
        }
    }

    /**
     * Back closes a canceled session or cancels one with an issue.
     */
    private fun onBack(content: LedgerSignContent) {
        if (canceled.value || content is LedgerSignContent.Issue) onCancelClick()
    }

    override fun onCleared() {
        cancelLedgerSigning.stopSession()
        navigationRouter.discardResultFrom(sourceEntryId, contentEntryId)
        super.onCleared()
    }

    /**
     * Ends the session the way Cancel does, then opens the Ledger connect flow to pair the account
     * again, which stores the pairing with it. Keep one request per foreground visit.
     */
    private fun onPairLedgerClick() {
        if (!acceptsDeviceCallback()) return
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        if (repairJob?.isActive == true && repairActivation == origin?.foregroundActivation) return
        repairJob?.cancel()
        repairActivation = origin?.foregroundActivation
        repairJob = viewModelScope.launch {
            navigateToLedgerRepair(sourceEntryId) {
                acceptsDeviceCallback() && (sourceEntryId == null ||
                    navigationRouter.isAtActivation(origin, continuousForeground = true))
            }
        }
    }
}

private data class PermissionDenial(
    val canRequestAgain: Boolean,
)
