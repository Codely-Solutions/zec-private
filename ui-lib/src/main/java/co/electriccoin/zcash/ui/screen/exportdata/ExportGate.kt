package co.electriccoin.zcash.ui.screen.exportdata

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricRequest
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.rememberScreenVisitState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import org.koin.compose.koinInject

// An interrupted SDK operation must not leave a live export screen waiting forever.
internal suspend inline fun <T> exportAttempt(action: () -> T): Result<T> =
    try {
        runCatchingRecoverable(action)
    } catch (interrupted: CancellationException) {
        currentCoroutineContext().ensureActive()
        Result.failure(interrupted)
    }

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
        exportAttempt {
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
    val router = koinInject<NavigationRouter>()
    val visit = rememberScreenVisitState(entry)
    var allowed by remember(entry) { mutableStateOf<(() -> Boolean)?>(null) }
    val back = {
        val active = visit.value
        router.navigateFromVisit(entry.id, { active?.isCurrent() == true }) { NavigationCommand.Back }
    }
    LaunchedEffect(entry) {
        val start = snapshotFlow { visit.value }.filterNotNull().first()
        val permit = approval.request(kind, start::isCurrent)
        // The biometric activity pauses the caller. Bind navigation to the resumed visit.
        if (permit != null && permit()) {
            allowed = permit
            approval.awaitRevocation(permit)
            allowed = null
        }
        snapshotFlow { visit.value }.filterNotNull().first()
        back()
    }
    val valid = allowed
    if (valid != null && valid()) {
        content(valid)
    } else {
        BackHandler { back() }
        CircularScreenProgressIndicator()
    }
}
