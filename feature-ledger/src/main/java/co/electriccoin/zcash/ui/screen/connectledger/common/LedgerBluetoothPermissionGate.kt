package co.electriccoin.zcash.ui.screen.connectledger.common

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.MultiplePermissionsState
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import com.google.accompanist.permissions.shouldShowRationale
import org.koin.compose.koinInject
import java.util.UUID

/** Dispatches Bluetooth system requests only for the Ledger entry that owns them. */
@Composable
internal fun LedgerBluetoothPermissionGate(
    sourceEntryId: String,
    prompts: LedgerBluetoothPromptState,
    canUsePrompt: () -> Boolean,
    permissionRequest: LedgerBluetoothRequest?,
    enableBluetoothRequest: LedgerBluetoothRequest?,
    onPermissionsGranted: () -> Unit,
    onPermissionsDenied: (canRequestAgain: Boolean) -> Unit,
    onBluetoothEnabled: () -> Unit,
    onBluetoothEnableDeclined: () -> Unit,
    navigationRouter: NavigationRouter? = null,
) {
    if (LocalInspectionMode.current) return

    val router = navigationRouter ?: koinInject<NavigationRouter>()
    val activeEntry by router.activeEntry.collectAsState()
    val canUse by rememberUpdatedState(canUsePrompt)
    val granted by rememberUpdatedState(onPermissionsGranted)
    val denied by rememberUpdatedState(onPermissionsDenied)
    val enabled by rememberUpdatedState(onBluetoothEnabled)
    val declined by rememberUpdatedState(onBluetoothEnableDeclined)

    BluetoothPermissions(router, sourceEntryId, activeEntry, prompts, permissionRequest, { canUse() }) {
        val canAskAgain = it.canAskAgain
        if (canAskAgain == null) granted() else denied(canAskAgain)
    }
    BluetoothEnable(router, sourceEntryId, activeEntry, prompts.enable, enableBluetoothRequest, { canUse() }) {
        if (it) enabled() else declined()
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun BluetoothPermissions(
    router: NavigationRouter,
    sourceEntryId: String,
    activeEntry: ActiveNavigationEntry?,
    prompts: LedgerBluetoothPromptState,
    request: LedgerBluetoothRequest?,
    canUse: () -> Boolean,
    onOutcome: (PermissionOutcome) -> Unit,
) {
    val prompt = prompts.permission
    val registration = rememberSaveable { UUID.randomUUID().toString() }
    val required = remember { bluetoothPermissions() }
    val permissions = rememberMultiplePermissionsState(
        permissions = required,
        onPermissionsResult = { result -> prompt.recordAnswer(registration, required.all { result[it] == true }) },
    )

    val allGranted = permissions.allPermissionsGranted
    val denial = if (permissions.canRequestAgain()) PermissionOutcome.ASK_AGAIN else PermissionOutcome.OPEN_SETTINGS
    LaunchedEffect(registration, activeEntry, request, prompt.answer, allGranted, denial) {
        prompt.attach(registration)
        val entry = router.activeEntry.value
        val foreground = router.bluetoothLaunchOwner(sourceEntryId, null)?.takeIf { canUse() }
        val answer = prompt.takeAnswer(entry, sourceEntryId, foreground != null)
        if (foreground == null || prompt.isInFlight) return@LaunchedEffect

        val outcome = if (answer != null) {
            if (answer) PermissionOutcome.GRANTED else denial
        } else if (launchPermissionsIfRequested(router, sourceEntryId, prompt, request, permissions)) {
            null
        } else {
            changedPermission(prompts.reported, foreground.foregroundActivation, allGranted, denial)
        }
        if (outcome != null) {
            prompts.reported = PermissionObservation(outcome, foreground.foregroundActivation)
            onOutcome(outcome)
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
private fun launchPermissionsIfRequested(
    router: NavigationRouter,
    sourceEntryId: String,
    prompt: PendingBluetoothPrompt,
    request: LedgerBluetoothRequest?,
    permissions: MultiplePermissionsState,
): Boolean {
    val owner = router.bluetoothLaunchOwner(sourceEntryId, request)
    val shouldLaunch = !permissions.allPermissionsGranted && owner != null &&
        prompt.claimLaunch(owner, request?.sequence ?: 0)
    if (shouldLaunch) permissions.launchMultiplePermissionRequest()
    return shouldLaunch
}

@Composable
private fun BluetoothEnable(
    router: NavigationRouter,
    sourceEntryId: String,
    activeEntry: ActiveNavigationEntry?,
    prompt: PendingBluetoothPrompt,
    request: LedgerBluetoothRequest?,
    canUse: () -> Boolean,
    onOutcome: (Boolean) -> Unit,
) {
    val registration = rememberSaveable { UUID.randomUUID().toString() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        prompt.recordAnswer(registration, result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(registration, activeEntry, request, prompt.answer) {
        prompt.attach(registration)
        val entry = router.activeEntry.value
        val inForeground = router.bluetoothLaunchOwner(sourceEntryId, null) != null && canUse()
        val answer = prompt.takeAnswer(entry, sourceEntryId, inForeground)
        if (answer != null) {
            onOutcome(answer)
        } else if (inForeground && request != null) {
            val owner = router.bluetoothLaunchOwner(sourceEntryId, request)
            if (owner != null && prompt.claimLaunch(owner, request.sequence)) {
                launcher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }
        }
    }
}

/** A screen ViewModel keeps launched work through Activity recreation in the same process. */
internal class LedgerBluetoothPromptState {
    val permission = PendingBluetoothPrompt()
    val enable = PendingBluetoothPrompt()
    var reported: PermissionObservation? = null
}

internal class PendingBluetoothPrompt {
    private var registration: String? = null
    private var lastLaunch: Pair<Long, Int>? = null
    private var launchedAt: Long? = null
    var answer by mutableStateOf<Boolean?>(null)
        private set

    val isInFlight get() = launchedAt != null

    fun attach(registration: String) {
        if (this.registration == registration) return
        // Rotation restores the launcher key. A new wallet host cannot receive that key's result.
        this.registration = registration
        lastLaunch = null
        launchedAt = null
        answer = null
    }

    fun claimLaunch(owner: ActiveNavigationEntry, sequence: Int): Boolean {
        val launch = owner.routeActivation to sequence
        if (isInFlight || launch == lastLaunch) return false
        launchedAt = owner.routeActivation
        lastLaunch = launch
        return true
    }

    fun recordAnswer(registration: String, accepted: Boolean) {
        if (this.registration == registration && isInFlight && answer == null) answer = accepted
    }

    fun takeAnswer(entry: ActiveNavigationEntry?, sourceEntryId: String, inForeground: Boolean): Boolean? {
        val result = answer
        if (result == null || entry == null) return null
        val sameVisit = entry.id == sourceEntryId && entry.routeActivation == launchedAt
        if (!sameVisit || inForeground) {
            launchedAt = null
            answer = null
        }
        return result.takeIf { sameVisit && inForeground }
    }
}

internal enum class PermissionOutcome(val canAskAgain: Boolean?) {
    GRANTED(null),
    ASK_AGAIN(true),
    OPEN_SETTINGS(false),
}

internal data class PermissionObservation(val outcome: PermissionOutcome, val foregroundActivation: Long)

private fun changedPermission(
    previous: PermissionObservation?,
    foregroundActivation: Long,
    allGranted: Boolean,
    denial: PermissionOutcome,
): PermissionOutcome? {
    val outcome = when {
        allGranted -> PermissionOutcome.GRANTED
        previous?.outcome?.canAskAgain != null -> denial
        else -> return null
    }
    return outcome.takeUnless { previous == PermissionObservation(it, foregroundActivation) }
}

/** Android reports a rationale for a denial that can still be requested in the app. */
@OptIn(ExperimentalPermissionsApi::class)
private fun MultiplePermissionsState.canRequestAgain(): Boolean =
    revokedPermissions.any { it.status.shouldShowRationale }

private fun bluetoothPermissions(): List<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
