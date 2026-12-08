package co.electriccoin.zcash.ui.screen.exportdata

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.retainsVisit
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.compose.LocalActivity
import co.electriccoin.zcash.ui.common.usecase.ExportPrivateDataUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.viewmodel.WalletViewModel
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.screen.exportdata.view.ExportPrivateData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.io.File

internal suspend fun dismissPrivateDataExport(
    sharing: Job?,
    navigationRouter: NavigationRouter,
    origin: ActiveNavigationEntry,
): Boolean {
    val ownsVisit = { navigationRouter.isAtActivation(origin, continuousForeground = true) }
    if (!ownsVisit()) return false
    sharing?.cancel()
    return navigationRouter.commitFrom(origin.id, ownsVisit) { NavigationCommand.Back }
}

internal suspend fun sharePrivateDataFromVisit(
    navigationRouter: NavigationRouter,
    origin: ActiveNavigationEntry?,
    share: suspend () -> Boolean,
) {
    if (origin == null || !navigationRouter.isAtActivation(origin, continuousForeground = true)) return
    if (share()) {
        navigationRouter.stageResultFrom(origin.id, { navigationRouter.retainsVisit(origin) }) {
            NavigationCommand.Back
        }
    }
}

@Composable
internal fun WrapExportPrivateData(entryId: String) {
    val walletViewModel = koinActivityViewModel<WalletViewModel>()
    val synchronizer = walletViewModel.synchronizer.collectAsStateWithLifecycle().value
    val navigationRouter = koinInject<NavigationRouter>()
    val origin = navigationRouter.activeEntry.collectAsStateWithLifecycle().value
        ?.takeIf { it.id == entryId && it.hostResumed }
    val export = koinInject<ExportPrivateDataUseCase>()
    val accounts = koinInject<GetWalletAccountsUseCase>().observe().collectAsStateWithLifecycle().value
    val context = LocalActivity.current.applicationContext

    val scope = rememberCoroutineScope()
    var sharing by remember(entryId) { mutableStateOf<Job?>(null) }
    var leaving by remember(entryId) { mutableStateOf(false) }
    val dismiss: () -> Unit = dismiss@{
        val visit = origin ?: return@dismiss
        if (leaving || !navigationRouter.isAtActivation(visit, continuousForeground = true)) return@dismiss
        leaving = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            leaving = dismissPrivateDataExport(sharing, navigationRouter, visit)
        }
    }
    BackHandler(onBack = dismiss)
    if (synchronizer == null || accounts == null) {
        CircularScreenProgressIndicator()
    } else if (accounts.firstOrNull { it.isSelected }?.isSpendable != true) {
        LaunchedEffect(origin) { dismiss() }
    } else {
        val snackbar = remember { SnackbarHostState() }
        ExportPrivateData(
            snackbarHostState = snackbar,
            onBack = dismiss,
            onAgree = {},
            onConfirm = confirm@{
                if (leaving || sharing?.isActive == true) return@confirm
                sharing = scope.launch {
                    try {
                        sharePrivateDataFromVisit(navigationRouter, origin) {
                            export(entryId) {
                                val network = ZcashNetwork.fromResources(context)
                                val engine = checkNotNull(walletViewModel.synchronizer.value)
                                val path = engine.getExistingDataDbFilePath(context, network)
                                check(walletViewModel.synchronizer.value === engine) { "Wallet engine changed" }
                                File(path)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        snackbar.showSnackbar(context.getString(R.string.export_data_unable_to_share))
                    }
                }
            },
        )
    }
}
