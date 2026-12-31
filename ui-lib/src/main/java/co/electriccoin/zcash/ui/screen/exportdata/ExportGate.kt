package co.electriccoin.zcash.ui.screen.exportdata

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.rememberScreenVisitState
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import org.koin.compose.koinInject

internal enum class ExportKind(val message: Int) {
    HISTORY(R.string.authentication_use_case_tax_export),
    PRIVATE_DATA(R.string.authentication_use_case_export_data),
}

internal class ExportApproval(
    private val access: AppAccessSession,
    private val accounts: AccountDataSource,
    private val wallet: WalletWriteAccess,
    private val biometrics: BiometricRepository,
) {
    suspend fun request(kind: ExportKind, current: () -> Boolean): (() -> Boolean)? =
        runCatchingWhileActive {
            val grant = access.capture() ?: return null
            val version = wallet.token()
            val account = accounts.allAccounts.value?.singleOrNull { it.isSelected } ?: return null
            if (kind == ExportKind.PRIVATE_DATA && !account.isSpendable) return null
            val owner = accounts.confirmSelection(account) ?: return null
            val valid = { grant() && wallet.permits(version) && owner.canOperate() }
            if (!valid() || !current()) return null
            biometrics.requestBiometrics(
                BiometricRequest(stringRes(R.string.authentication_system_ui_subtitle, stringRes(kind.message)))
            )
            valid.takeIf { valid() }
        }.getOrNull()

    suspend fun awaitRevocation(valid: () -> Boolean) {
        merge(
            access.grantChanges(),
            accounts.selectionChecks,
            accounts.allAccounts.map { Unit },
            wallet.admissionChanges,
        ).first { !valid() }
    }
}

/** Restoring a navigation destination must never restore its authorization. */
@Composable
internal fun ExportGate(entry: NavBackStackEntry, kind: ExportKind, content: @Composable (() -> Boolean) -> Unit) {
    val approval = koinInject<ExportApproval>()
    var finished by remember(entry) { mutableStateOf(false) }
    if (finished) {
        ExitExport(entry)
        return
    }
    val visit = rememberScreenVisitState(entry)
    var allowed by remember(entry) { mutableStateOf<(() -> Boolean)?>(null) }
    LaunchedEffect(entry) {
        val start = snapshotFlow { visit.value }.filterNotNull().first()
        val permit = approval.request(kind, start::isCurrent)
        if (permit != null && permit()) {
            allowed = permit
            approval.awaitRevocation(permit)
            allowed = null
        }
        finished = true
    }
    val valid = allowed
    if (valid != null && valid()) {
        content(valid)
    } else {
        BackHandler { finished = true }
        CircularScreenProgressIndicator()
    }
}

/** Leave after cancellation, revocation or sharing. A missed exit never reopens sensitive content. */
@Composable
internal fun ExitExport(entry: NavBackStackEntry) {
    val router = koinInject<NavigationRouter>()
    val visit = rememberScreenVisit(entry)
    var retry by remember(entry, visit) { mutableStateOf(false) }
    LaunchedEffect(entry, visit, retry) {
        if (visit != null && !retry) {
            retry = !router.deliverFromVisit(entry.id, visit::isCurrent, waitForHost = true) {
                NavigationCommand.Back
            }
        }
    }
    BackHandler { retry = false }
    if (retry) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ZashiButton(
                state = ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_back),
                    onClick = { retry = false },
                ),
            )
        }
    } else {
        CircularScreenProgressIndicator()
    }
}
