package co.electriccoin.zcash.ui.screen.exportdata

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.io.File

internal fun dismissPrivateDataExport(
    scope: CoroutineScope,
    navigationRouter: NavigationRouter,
    entryId: String,
) {
    scope.cancel()
    navigationRouter.stageResultFrom(entryId) { NavigationCommand.Back }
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
    val dismiss = { dismissPrivateDataExport(scope, navigationRouter, entryId) }
    BackHandler(onBack = dismiss)
    if (synchronizer == null || accounts == null) {
        CircularScreenProgressIndicator()
    } else if (accounts.firstOrNull { it.isSelected }?.isSpendable != true) {
        LaunchedEffect(entryId) { dismiss() }
    } else {
        val snackbar = remember { SnackbarHostState() }
        ExportPrivateData(
            snackbarHostState = snackbar,
            onBack = dismiss,
            onAgree = {},
            onConfirm = {
                scope.launch {
                    try {
                        sharePrivateDataFromVisit(navigationRouter, origin) {
                            export(entryId) {
                                val network = ZcashNetwork.fromResources(context)
                                File(synchronizer.getExistingDataDbFilePath(context, network))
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
