package co.electriccoin.zcash.ui.screen.exportdata

import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.compose.LocalActivity
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.screen.exportdata.view.ExportPrivateData
import co.electriccoin.zcash.ui.util.FileShareUtil
import co.electriccoin.zcash.work.DeleteDiagnosticExportWorker
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun WrapExportPrivateData(entry: NavBackStackEntry) {
    PrivateDataGate(entry) { valid, shared -> ApprovedDataExport(entry, valid, shared) }
}

// The picker pauses the visit. Remember only that the destination must close, never approval.
@Composable
internal fun PrivateDataGate(
    entry: NavBackStackEntry,
    content: @Composable (valid: () -> Boolean, shared: () -> Unit) -> Unit,
) {
    var finished by rememberSaveable(entry.id) { mutableStateOf(false) }
    if (finished) {
        ExitExport(entry)
    } else {
        ExportGate(entry, ExportKind.PRIVATE_DATA) { valid -> content(valid) { finished = true } }
    }
}

@Composable
private fun ApprovedDataExport(entry: NavBackStackEntry, valid: () -> Boolean, shared: () -> Unit) {
    val engines = koinInject<SynchronizerProvider>()
    val engine by engines.synchronizer.collectAsStateWithLifecycle()
    val accounts = koinInject<AccountDataSource>()
    val selected by remember(accounts) { accounts.selectedAccount }.collectAsStateWithLifecycle(null)
    val visit = rememberScreenVisit(entry)
    val router = koinInject<NavigationRouter>()
    val current = { visit?.isCurrent() == true && valid() }
    val back = { router.navigateFromVisit(entry.id, current) { NavigationCommand.Back } }
    BackHandler { back() }

    val owner = selected
    val sync = engine
    if (owner == null || sync == null) {
        CircularScreenProgressIndicator()
    } else if (!owner.isSpendable) {
        ExitExport(entry)
    } else {
        key(visit, valid, sync, owner.sdkAccount.accountUuid) {
            ExportConsent(sync, back, shared) {
                val selection = accounts.confirmSelection(owner)
                val valid = { current() && engines.isCurrentSynchronizer(sync) && selection?.canOperate() == true }
                valid
            }
        }
    }
}

@Composable
private fun ExportConsent(
    engine: Synchronizer,
    back: () -> Unit,
    shared: () -> Unit,
    confirm: suspend () -> (() -> Boolean),
) {
    val context = LocalActivity.current.applicationContext
    val wallet = koinInject<WalletWriteAccess>()
    val token = remember { wallet.token() }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val busy = remember { AtomicBoolean() }
    val consent = remember { java.util.concurrent.atomic.AtomicReference<Any?>() }
    val cancel = {
        consent.set(null)
        back()
    }
    BackHandler { cancel() }
    ExportPrivateData(
        snackbarHostState = snackbar,
        onBack = cancel,
        onAgree = { consent.set(if (it) Any() else null) },
        onConfirm = {
            val agreed = consent.get()
            if (agreed != null && busy.compareAndSet(false, true)) {
                scope.launch {
                    val sent = runCatchingWhileActive {
                        val valid = confirm()
                        shareData(context, engine, wallet, token, shared) { consent.get() === agreed && valid() }
                    }.getOrDefault(false)
                    if (!sent) {
                        busy.set(false)
                        if (consent.get() === agreed) {
                            snackbar.showSnackbar(context.getString(R.string.export_data_unable_to_share))
                        }
                    }
                }
            }
        },
    )
}

private suspend fun shareData(
    context: Context,
    synchronizer: Synchronizer,
    wallet: WalletWriteAccess,
    token: Long,
    shared: () -> Unit,
    current: () -> Boolean,
): Boolean {
    val export = PrivateDataExport(wallet, File(context.cacheDir, DeleteDiagnosticExportWorker.DIRECTORY)) {
        DeleteDiagnosticExportWorker.schedule(context, it)
    }
    return export.share(token, current, source = {
        File(synchronizer.getExistingDataDbFilePath(context = context, network = ZcashNetwork.fromResources(context)))
    }) { file ->
        val intent = FileShareUtil.newShareContentIntent(
            context = context,
            file = file,
            sharePickerText = context.getString(R.string.export_data_export_data_chooser_title),
            versionInfo = VersionInfo.new(context)
        )
        val launch = {
            context.startActivity(intent)
            shared()
        }
        launch
    }
}
