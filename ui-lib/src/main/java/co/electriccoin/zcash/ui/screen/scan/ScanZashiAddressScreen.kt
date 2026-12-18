package co.electriccoin.zcash.ui.screen.scan

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.rememberScreenVisitState
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.model.WalletAccount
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

internal fun AccountDataSource.scanOwner(account: WalletAccount, wallet: WalletWriteAccess): () -> Boolean {
    val revision = selectionRevision
    val token = wallet.token()
    val id = account.sdkAccount.accountUuid
    return {
        revision == selectionRevision && wallet.permits(token) &&
            allAccounts.value?.singleOrNull { it.isSelected }?.sdkAccount?.accountUuid == id
    }
}

@Composable
internal fun ScanZashiAddressScreen(args: ScanArgs, entry: NavBackStackEntry) {
    val visit = rememberScreenVisitState(entry)
    val access = koinInject<AppAccessSession>()
    val accounts = koinInject<AccountDataSource>()
    val wallet = koinInject<WalletWriteAccess>()
    val displayed = accounts.selectedAccount.collectAsStateWithLifecycle(null)
    val cameraVisit = visit.value
    var galleryPending by remember { mutableStateOf(false) }
    val canReadCamera = { !galleryPending }
    val captureOrigin = { requestVisit: ScreenVisit, canDeliver: () -> Boolean ->
        val grant = access.capture()
        displayed.value?.let { account ->
            val ownsAccount = accounts.scanOwner(account, wallet)
            val permits = { requestVisit.isCurrent() && canDeliver() && grant?.invoke() == true && ownsAccount() }
            PaymentReviewOrigin(entry.id, account, permits)
        }
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val walletViewModel = koinActivityViewModel<WalletViewModel>()
    val viewModel = koinViewModel<ScanZashiAddressVM> { parametersOf(args) }
    LaunchedEffect(viewModel, cameraVisit) {
        cameraVisit?.let { viewModel.onVisit(it) }
    }
    val synchronizer = walletViewModel.synchronizer.collectAsStateWithLifecycle().value
    val state by viewModel.state.collectAsStateWithLifecycle()
    val navigationRouter = koinInject<NavigationRouter>()
    val onGalleryResult: (ImageToQrCodeResult?) -> Unit = { result ->
        if (result == null) {
            galleryPending = false
        } else {
            galleryPending = true
            scope.launch {
                try {
                    val resumed = snapshotFlow { visit.value }.first { it?.isCurrent() == true } ?: return@launch
                    viewModel.onImageScanned(result, captureOrigin(resumed) { true }, resumed).join()
                } finally {
                    galleryPending = false
                }
            }
        }
    }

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
            cameraVisitKey = cameraVisit.takeUnless { galleryPending },
            onBack = { navigationRouter.back() },
            onScan = {
                if (cameraVisit != null && canReadCamera()) {
                    viewModel.onScanned(it, captureOrigin(cameraVisit, canReadCamera), cameraVisit, canReadCamera)
                }
            },
            onImageScan = onGalleryResult,
            onPickImage = {
                if (galleryPending || visit.value?.isCurrent() != true) {
                    null
                } else {
                    galleryPending = true
                    onGalleryResult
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
    val isScanZip321Enabled: Boolean = true,
    val sendEntryId: String? = null
)

enum class ScanFlow {
    HOMEPAGE,
    SEND,
    ADDRESS_BOOK
}
