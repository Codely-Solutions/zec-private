package co.electriccoin.zcash.ui.screen.scan

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.rememberScreenVisitState
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.viewmodel.WalletViewModel
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
internal fun ScanZashiAddressScreen(args: ScanArgs, entry: NavBackStackEntry) {
    val visit = rememberScreenVisitState(entry)
    val access = koinInject<AppAccessSession>()
    val accounts = koinInject<AccountDataSource>()
    val displayed = accounts.selectedAccount.collectAsStateWithLifecycle(null)
    val cameraVisit = visit.value
    val captureOrigin = { requestVisit: ScreenVisit? ->
        val grant = access.capture()
        val permits = { requestVisit?.isCurrent() == true && grant?.invoke() == true }
        displayed.value?.takeIf { permits() }?.let { PaymentReviewOrigin(entry.id, it, permits) }
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val walletViewModel = koinActivityViewModel<WalletViewModel>()
    val viewModel = koinViewModel<ScanZashiAddressVM> { parametersOf(args) }
    val synchronizer = walletViewModel.synchronizer.collectAsStateWithLifecycle().value
    val state by viewModel.state.collectAsStateWithLifecycle()
    val navigationRouter = koinInject<NavigationRouter>()

    BackHandler {
        navigationRouter.back()
    }

    if (synchronizer == null) {
        // TODO [#1146]: Consider moving CircularScreenProgressIndicator from Android layer to View layer
        // TODO [#1146]: Improve this by allowing screen composition and updating it after the data is available
        // TODO [#1146]: https://github.com/Electric-Coin-Company/zashi-android/issues/1146
        CircularScreenProgressIndicator()
    } else {
        ScanView(
            snackbarHostState = snackbarHostState,
            onBack = { navigationRouter.back() },
            onScan = {
                viewModel.onScanned(it, captureOrigin(cameraVisit))
            },
            onImageScan = { result ->
                scope.launch {
                    val resumed = snapshotFlow { visit.value }.first { it?.isCurrent() == true }
                    viewModel.onImageScanned(result, captureOrigin(resumed))
                }
            },
            onOpenSettings = {
                runCatching {
                    context.startActivity(SettingsUtil.newSettingsIntent(context.packageName))
                }.onFailure {
                    // This case should not really happen, as the Settings app should be available on every
                    // Android device, but rather handle it.
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            message = context.getString(R.string.scan_settings_open_failed)
                        )
                    }
                }
            },
            onScanStateChange = {},
            validationResult = state,
        )
    }
}

@Serializable
data class ScanArgs(
    val flow: ScanFlow,
    val isScanZip321Enabled: Boolean = true
)

enum class ScanFlow {
    HOMEPAGE,
    SEND,
    ADDRESS_BOOK
}
