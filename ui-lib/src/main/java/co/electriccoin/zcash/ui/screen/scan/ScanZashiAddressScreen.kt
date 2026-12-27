package co.electriccoin.zcash.ui.screen.scan

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.screen.redeemgift.GiftScreenOrigin
import co.electriccoin.zcash.ui.rememberScreenVisitState
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.ui.common.usecase.ReadClipboardTextUseCase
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

// Do not consume a stationary payment code while the screen still lacks its payment owner.
internal fun ScanFlow.readyForCamera(account: WalletAccount?) = this == ScanFlow.ADDRESS_BOOK || account != null

private fun ScanImageRequest.pickPaymentImage(
    actions: PaymentScanActions,
    access: AppAccessSession,
    owner: (() -> Boolean)?,
    consume: (ImageToQrCodeResult, () -> Boolean) -> kotlinx.coroutines.Job,
): ((ImageToQrCodeResult?) -> Unit)? {
    val permits = access.capture()
    return if (actions.permits() && permits != null) {
        begin({ permits() && owner?.invoke() != false }, consume)
    } else {
        null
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
    val captureOrigin = { requestVisit: ScreenVisit, canDeliver: () -> Boolean ->
        val grant = access.capture()
        displayed.value?.let { account ->
            val ownsAccount = accounts.scanOwner(account, wallet)
            val permits = { requestVisit.isCurrent() && canDeliver() && grant?.invoke() == true && ownsAccount() }
            PaymentReviewOrigin(entry.id, account, permits)
        }
    }

    val clipboard = koinInject<ReadClipboardTextUseCase>()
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
    val gallery = viewModel.gallery
    val canReadCamera = gallery.cameraPermission()
    val onGalleryResult: (ImageToQrCodeResult, () -> Boolean) -> kotlinx.coroutines.Job = { result, permits ->
        scope.launch {
            val resumed = snapshotFlow { visit.value }.first { it?.isCurrent() == true } ?: return@launch
            val gift = GiftScreenOrigin(entry.id, permits)
            if (permits()) viewModel.onImageScanned(result, captureOrigin(resumed, permits), resumed, gift).join()
        }
    }

    val actions = PaymentScanActions(
        navigationRouter, entry.id, cameraVisit, access, access.grant.collectAsStateWithLifecycle().value
    )
    BackHandler(onBack = actions::back)

    if (synchronizer == null || !args.flow.readyForCamera(displayed.value)) {
        // TODO [#1146]: Consider moving CircularScreenProgressIndicator from Android layer to View layer
        // TODO [#1146]: Improve this by allowing screen composition and updating it after the data is available
        // TODO [#1146]: https://github.com/Electric-Coin-Company/zashi-android/issues/1146
        CircularScreenProgressIndicator()
    } else {
        ScanView(
            snackbarHostState = snackbarHostState,
            cameraAvailable = context.packageManager.hasScanCamera(),
            cameraVisitKey = cameraVisit.takeUnless { gallery.pending },
            onBack = actions::back,
            onScan = {
                if (cameraVisit != null && canReadCamera()) {
                    val gift = GiftScreenOrigin(entry.id, actions::permits)
                    val origin = captureOrigin(cameraVisit, canReadCamera)
                    viewModel.onScanned(it, origin, cameraVisit, canReadCamera, gift)
                }
            },
            onPaste = args.paymentPaste(actions, cameraVisit, canReadCamera, captureOrigin) { origin, current ->
                viewModel.pastePayment(origin, current, clipboard::paymentLink) {
                    scope.launch {
                        snackbarHostState.showSnackbar(context.getString(R.string.scan_payment_link_invalid))
                    }
                }
            },
            onImageScan = {},
            onRestoreImageHandler = { gallery.restore(onGalleryResult) },
            onPickImage = {
                val owner = displayed.value?.let { accounts.scanOwner(it, wallet) }
                gallery.pickPaymentImage(actions, access, owner, onGalleryResult)
            },
            onOpenSettings = settings@{
                if (!actions.permits()) return@settings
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

internal val ScanArgs.acceptsPaymentLink: Boolean
    get() = flow == ScanFlow.HOMEPAGE || (flow == ScanFlow.SEND && isScanZip321Enabled && sendEntryId != null)

private fun ScanArgs.paymentPaste(
    actions: PaymentScanActions,
    visit: ScreenVisit?,
    available: () -> Boolean,
    capture: (ScreenVisit, () -> Boolean) -> PaymentReviewOrigin?,
    paste: (PaymentReviewOrigin, ScreenVisit) -> Unit,
): (() -> Unit)? {
    if (!acceptsPaymentLink || visit == null) return null
    val origin = capture(visit, available)
    return {
        if (origin != null && actions.permits() && origin.isCurrent()) paste(origin, visit)
    }
}
