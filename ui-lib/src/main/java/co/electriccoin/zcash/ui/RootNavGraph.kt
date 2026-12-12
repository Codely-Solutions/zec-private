package co.electriccoin.zcash.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavController
import androidx.navigation.FloatingWindow
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.toRoute
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.common.compose.LocalActivity
import co.electriccoin.zcash.ui.common.migration.MigrationAppHooks
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.common.viewmodel.WalletViewModel
import co.electriccoin.zcash.ui.design.LocalKeyboardManager
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.design.animation.ScreenAnimation.enterTransition
import co.electriccoin.zcash.ui.design.animation.ScreenAnimation.exitTransition
import co.electriccoin.zcash.ui.design.animation.ScreenAnimation.popEnterTransition
import co.electriccoin.zcash.ui.design.animation.ScreenAnimation.popExitTransition
import co.electriccoin.zcash.ui.design.theme.LocalAppearanceMode
import co.electriccoin.zcash.ui.design.theme.LocalOledEnabled
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.deletewallet.ResetZashiScreen
import co.electriccoin.zcash.ui.screen.error.SeedRecoveryResetArgs
import co.electriccoin.zcash.ui.screen.deletewallet.ResetFromWalletRecovery
import co.electriccoin.zcash.ui.screen.deletewallet.awaitWalletRecoveryHost
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.ErrorDialog
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.StoredWalletUnavailableView
import co.electriccoin.zcash.ui.screen.scan.ScanGenericAddressArgs
import co.electriccoin.zcash.ui.screen.exchangerate.picker.CurrencyConversionPickerArgs
import co.electriccoin.zcash.ui.screen.swap.ab.SelectABSwapRecipientArgs
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerArgs
import co.electriccoin.zcash.ui.screen.swap.picker.SwapBlockchainPickerArgs
import co.electriccoin.zcash.ui.screen.swap.refundwarning.SwapRefundWarningArgs
import co.electriccoin.zcash.ui.screen.swap.slippage.SwapSlippageArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.BoundTransactionProgressArgs
import co.electriccoin.zcash.ui.screen.warning.viewmodel.StorageCheckViewModel
import co.electriccoin.zcash.ui.screen.tor.settings.TorRestartRequiredView
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@Composable
fun RootNavGraph(
    secretState: SecretState,
    walletViewModel: WalletViewModel,
    storageCheckViewModel: StorageCheckViewModel = koinViewModel(),
    hasAppAccess: () -> Boolean,
) {
    val resetProgress = koinInject<ResetProgressStore>()
    val isResetPending by resetProgress.isPending.collectAsStateWithLifecycle()
    val transportGate = koinInject<WalletSdkTransportGate>()
    val restartForTor by transportGate.restartRequired.collectAsStateWithLifecycle()
    when (walletRootSurface(secretState, isResetPending, restartForTor)) {
        WalletRootSurface.RESET -> ResetZashiScreen()
        WalletRootSurface.TOR_RESTART -> {
            val activity = LocalActivity.current
            TorRestartRequiredView { activity.startActivity(SettingsUtil.newSettingsIntent(activity.packageName)) }
        }
        WalletRootSurface.WAITING -> CircularScreenProgressIndicator()
        WalletRootSurface.RECOVERY -> UnavailableWalletRecovery(walletViewModel, resetProgress, hasAppAccess)
        WalletRootSurface.NAVIGATION -> WalletNavHost(secretState, walletViewModel, storageCheckViewModel, hasAppAccess)
    }
}

internal enum class WalletRootSurface { RESET, TOR_RESTART, WAITING, RECOVERY, NAVIGATION }

internal fun walletRootSurface(
    secretState: SecretState,
    isResetPending: Boolean,
    restartForTor: Boolean = false,
): WalletRootSurface =
    when {
        isResetPending -> WalletRootSurface.RESET
        restartForTor -> WalletRootSurface.TOR_RESTART
        else -> when (secretState) {
            SecretState.LOADING -> WalletRootSurface.WAITING
            SecretState.UNAVAILABLE -> WalletRootSurface.RECOVERY
            SecretState.READY, SecretState.NONE, SecretState.SETTING_UP, SecretState.INCOMPLETE ->
                WalletRootSurface.NAVIGATION
        }
    }

@Composable
private fun WalletNavHost(
    secretState: SecretState,
    walletViewModel: WalletViewModel,
    storageCheckViewModel: StorageCheckViewModel,
    hasAppAccess: () -> Boolean,
) {
    val keyboardManager = LocalKeyboardManager.current
    val navigationRouter = koinInject<NavigationRouter>()
    val migrationAppHooks = koinInject<MigrationAppHooks>()
    val launchNavigation = koinInject<LaunchNavigationRequests>()
    val writeAccess = koinInject<WalletWriteAccess>()
    val completedResets by writeAccess.resetCompletions.collectAsStateWithLifecycle()
    val navController = LocalNavController.current
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentAccess = rememberUpdatedState(hasAppAccess)
    val browserAppearance = rememberUpdatedState(LocalAppearanceMode.current to LocalOledEnabled.current)
    val navigator =
        remember(
            activity,
            lifecycle,
            navController,
            keyboardManager,
        ) {
            NavigatorImpl(
                activity = activity,
                navController = navController,
                keyboardManager = keyboardManager,
                browserAppearance = { browserAppearance.value },
                canCommitOwnedNavigation = {
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && currentAccess.value()
                }
            )
        }

    TrackActiveNavigationEntry(navController, navigationRouter)

    LaunchedEffect(navigationRouter) {
        navigationRouter.observePipeline().collect {
            if (!currentAccess.value()) return@collect
            when (it) {
                is CustomNavigationCommand -> navigator.executeCommand(it)
                is NavigationCommand -> navigator.executeCommand(it)
            }
        }
    }

    LaunchedEffect(navigationRouter, navigator, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            navigationRouter.collectPendingForwards(navigator) {
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && currentAccess.value()
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = OnboardingGraph,
        modifier = Modifier.fillMaxSize(),
        enterTransition = { enterTransition() },
        exitTransition = { exitTransition() },
        popEnterTransition = { popEnterTransition() },
        popExitTransition = { popExitTransition() }
    ) {
        this.onboardingNavGraph(
            activity = activity,
            navigationRouter = navigationRouter,
            walletViewModel = walletViewModel,
            appAccess = currentAccess,
        )

        this.walletNavGraph(
            storageCheckViewModel = storageCheckViewModel,
            walletViewModel = walletViewModel,
            navigationRouter = navigationRouter
        )
    }

    LaunchedEffect(secretState, navController, completedResets) {
        if (!currentAccess.value()) return@LaunchedEffect
        val resetRedirect = secretState == SecretState.NONE && walletViewModel.navigateAfterReset(completedResets) {
            navController.navigate(OnboardingGraph) { popUpTo(navController.graph.id) }
        }
        if (resetRedirect) return@LaunchedEffect
        navController.showWalletRoot(secretState) { keyboardManager.close() }
        if (secretState == SecretState.READY) migrationAppHooks.checkRecovery()
    }

    CollectLaunchRequests(secretState, navController, launchNavigation, navigator, currentAccess.value)
}

@Composable
private fun UnavailableWalletRecovery(
    walletViewModel: WalletViewModel,
    resetProgress: ResetProgressStore,
    hasAppAccess: () -> Boolean,
) {
    val support = koinInject<SendEmailUseCase>()
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val appState = koinInject<ApplicationStateProvider>()
    val appForeground by appState.isInForeground.collectAsStateWithLifecycle(false)
    val retryPending by walletViewModel.isWalletReadPending.collectAsStateWithLifecycle()
    var reviewingReset by remember { mutableStateOf(false) }
    val permits = {
        hasAppAccess() && !resetProgress.isPending.value &&
            walletViewModel.secretState.value == SecretState.UNAVAILABLE
    }
    val canAct = {
        permits() && appForeground && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }
    val canReset = { canAct() && walletViewModel.canResetUnavailableWallet() }
    if (reviewingReset) {
        ResetFromWalletRecovery(
            canReview = { reviewingReset && canReset() },
            awaitHost = {
                awaitWalletRecoveryHost(lifecycle, appState) { reviewingReset && permits() }
            },
            onBack = { reviewingReset = false },
        )
    } else {
        StoredWalletUnavailableView(
            onRetry = { if (canAct()) walletViewModel.retryWalletRead(canAct) },
            onSupport = { support.sendBlankSupport(canAct) },
            onBack = activity::finish,
            isRetrying = retryPending,
            onReset = { if (canReset() && !walletViewModel.isWalletReadPending.value) reviewingReset = true },
        )
    }
}

@Composable
private fun CollectLaunchRequests(
    secretState: SecretState,
    navController: NavController,
    requests: LaunchNavigationRequests,
    navigator: NavigatorImpl,
    hasAppAccess: () -> Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val appAccess = rememberUpdatedState(hasAppAccess)
    val errors = koinInject<NavigateToErrorUseCase>()
    LaunchedEffect(secretState, navController, requests, navigator, lifecycle, errors) {
        if (secretState == SecretState.LOADING) return@LaunchedEffect
        val walletReady = secretState == SecretState.READY
        val targetGraph = if (walletReady) MainAppGraph::class else OnboardingGraph::class
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            navController.currentBackStackEntryFlow.first {
                it.destination.parent?.route == targetGraph.qualifiedName
            }
            requests.deliverOnChanges(
                navController,
                walletReady,
                hasAppAccess = {
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && appAccess.value()
                },
                navigate = navigator::executeLaunchCommand,
                errors = errors,
            )
        }
    }
}

internal suspend fun LaunchNavigationRequests.deliverOnChanges(
    navController: NavController,
    walletReady: Boolean,
    hasAppAccess: () -> Boolean,
    navigate: suspend (NavigationCommand, () -> Boolean) -> Boolean,
    errors: NavigateToErrorUseCase,
) {
    combine(changes, navController.currentBackStackEntryFlow) { _, _ -> Unit }.collect {
        deliver(
            walletReady,
            hasAppAccess = {
                hasAppAccess() && (walletReady || navController.hasInterruptedSetupRoot()) &&
                    !navController.hasSeedRecoveryDestination(errors)
            },
            canPresentRecovery = { navController.currentBackStackEntry?.destination?.hasRoute<HomeArgs>() == true },
            navigate = navigate,
        )
    }
}

private fun NavController.hasSeedRecoveryDestination(errors: NavigateToErrorUseCase): Boolean {
    val entry = currentBackStackEntry ?: return false
    val error = entry.takeIf { it.destination.hasRoute<ErrorDialog>() }
        ?.toRoute<ErrorDialog>()
        ?.let(errors::argsFor)
    return entry.destination.hasRoute<SeedRecoveryResetArgs>() || error is ErrorArgs.SeedRecoveryFailed
}

@Composable
private fun TrackActiveNavigationEntry(navController: NavController, navigationRouter: NavigationRouter) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current
    DisposableEffect(navController, navigationRouter, lifecycle, activity) {
        val stopTracking = navController.trackActiveEntry(navigationRouter, lifecycle) {
            activity.isChangingConfigurations
        }
        onDispose(stopTracking)
    }
}

internal fun NavController.trackActiveEntry(
    navigationRouter: NavigationRouter,
    lifecycle: Lifecycle? = null,
    retainOnConfigurationChange: () -> Boolean = { false },
): () -> Unit {
    val observer = navigationRouter.registerEntryObserver()
    var contentEntryId: String? = null
    fun update() {
        val entry = currentBackStackEntry
        if (entry?.destination !is FloatingWindow) contentEntryId = entry?.id
        val resumed = lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) ?: true
        observer.update(entry?.toActiveNavigationEntry(contentEntryId)?.copy(hostResumed = resumed))
    }
    val listener = NavController.OnDestinationChangedListener { _, _, _ -> update() }
    val lifecycleObserver = LifecycleEventObserver { _, _ -> update() }
    addOnDestinationChangedListener(listener)
    lifecycle?.addObserver(lifecycleObserver)
    return {
        lifecycle?.removeObserver(lifecycleObserver)
        removeOnDestinationChangedListener(listener)
        if (retainOnConfigurationChange()) observer.closeForConfigurationChange() else observer.close()
    }
}

internal fun NavBackStackEntry.toActiveNavigationEntry(contentEntryId: String? = id) = ActiveNavigationEntry(
    contentEntryId = contentEntryId,
    id = id,
    route = destination.route,
    refundWarningRequestId = if (destination.hasRoute<SwapRefundWarningArgs>()) {
        toRoute<SwapRefundWarningArgs>().requestId
    } else null,
    genericScanRequestId = if (destination.hasRoute<ScanGenericAddressArgs>()) {
        toRoute<ScanGenericAddressArgs>().requestId
    } else null,
    submissionProgressId = if (destination.hasRoute<BoundTransactionProgressArgs>()) {
        toRoute<BoundTransactionProgressArgs>().submissionId
    } else null,
    pickerRequestId = when {
        destination.hasRoute<SwapAssetPickerArgs>() -> toRoute<SwapAssetPickerArgs>().requestId
        destination.hasRoute<SwapBlockchainPickerArgs>() -> toRoute<SwapBlockchainPickerArgs>().requestId
        destination.hasRoute<SelectABSwapRecipientArgs>() -> toRoute<SelectABSwapRecipientArgs>().requestId
        destination.hasRoute<CurrencyConversionPickerArgs>() -> toRoute<CurrencyConversionPickerArgs>().requestId
        destination.hasRoute<SwapSlippageArgs>() -> toRoute<SwapSlippageArgs>().requestId
        else -> null
    },
    isFloatingWindow = destination is FloatingWindow,
)

@Serializable
data object OnboardingGraph

@Serializable
data object MainAppGraph
