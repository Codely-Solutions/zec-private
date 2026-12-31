package co.electriccoin.zcash.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.navigation.compose.currentBackStackEntryAsState
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.common.compose.LocalActivity
import co.electriccoin.zcash.ui.screen.tor.settings.TorRestartRequiredView
import co.electriccoin.zcash.ui.util.SettingsUtil
import co.electriccoin.zcash.ui.common.migration.MigrationAppHooks
import co.electriccoin.zcash.ui.common.provider.AppearanceModeStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsOledEnabledStorageProvider
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStore
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.common.viewmodel.WalletViewModel
import co.electriccoin.zcash.ui.design.LocalKeyboardManager
import co.electriccoin.zcash.ui.design.animation.ScreenAnimation.enterTransition
import co.electriccoin.zcash.ui.design.animation.ScreenAnimation.exitTransition
import co.electriccoin.zcash.ui.design.animation.ScreenAnimation.popEnterTransition
import co.electriccoin.zcash.ui.design.animation.ScreenAnimation.popExitTransition
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.screen.warning.viewmodel.StorageCheckViewModel
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.screen.deletewallet.ResumeWalletReset
import co.electriccoin.zcash.ui.screen.deletewallet.UnavailableWalletRecovery
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

/**
 * Also opens the gift card scanner for a gift card link that arrived from outside the app. Such a link can arrive
 * before there is a wallet, or before the wallet graph is shown (cold start, onboarding); MainActivity only records
 * that one arrived (the link itself is discarded), and the scanner opens once the wallet graph is up, so the user
 * scans the card with the app.
 */
@Composable
fun RootNavGraph(
    secretState: SecretState,
    walletViewModel: WalletViewModel,
    storageCheckViewModel: StorageCheckViewModel = koinViewModel(),
    hasAppAccess: () -> Boolean,
) {
    val reset = koinInject<ResetProgressStore>()
    val transportGate = koinInject<WalletSdkTransportGate>()
    val restartForTor by transportGate.restartRequired.collectAsStateWithLifecycle()
    val isResetPending by reset.isPending.collectAsStateWithLifecycle()
    when {
        isResetPending -> ResumeWalletReset { hasAppAccess() && reset.isPending.value }
        restartForTor -> {
            val activity = LocalActivity.current
            TorRestartRequiredView { SettingsUtil.openAppSettings(activity) }
        }
        secretState == SecretState.UNAVAILABLE -> UnavailableWalletRecovery(walletViewModel, reset, hasAppAccess)
        secretState != SecretState.LOADING -> WalletNavHost(
            secretState, walletViewModel, storageCheckViewModel, hasAppAccess
        )
    }
}

@Composable
private fun WalletNavHost(
    secretState: SecretState,
    walletViewModel: WalletViewModel,
    storageCheckViewModel: StorageCheckViewModel,
    hasAppAccess: () -> Boolean,
) {
    val currentAccess = rememberUpdatedState(hasAppAccess)
    val keyboardManager = LocalKeyboardManager.current
    val navigationRouter = koinInject<NavigationRouter>()
    val appearanceModeStorageProvider = koinInject<AppearanceModeStorageProvider>()
    val isOledEnabledStorageProvider = koinInject<IsOledEnabledStorageProvider>()
    val migrationAppHooks = koinInject<MigrationAppHooks>()
    val giftCardLinkStore = koinInject<GiftCardLinkStore>()
    val navigateToRedeemGiftCard = koinInject<NavigateToRedeemGiftCardUseCase>()
    val navController = LocalNavController.current
    val activity = LocalActivity.current
    val navigator =
        remember(
            activity,
            navController,
            keyboardManager,
            appearanceModeStorageProvider,
            isOledEnabledStorageProvider
        ) {
            NavigatorImpl(
                activity = activity,
                navController = navController,
                keyboardManager = keyboardManager,
                appearanceModeStorageProvider = appearanceModeStorageProvider,
                isOledEnabledStorageProvider = isOledEnabledStorageProvider,
                origins = navigationRouter.origins,
            )
        }

    val access = koinInject<AppAccessSession>()
    DisposableEffect(navController, navigationRouter) {
        val stop = navigationRouter.origins?.observe(navController)
        onDispose { stop?.invoke() }
    }
    navController.currentBackStackEntryAsState().value?.let { entry ->
        val visit = rememberScreenVisitState(entry)
        val active = visit.value
        DisposableEffect(navigationRouter, entry, active) {
            val visits = navigationRouter.origins?.enrollmentVisits
            val owner = active?.let {
                NavigationOrigin(entry.id) {
                    it.isCurrent() && currentAccess.value() && navController.currentBackStackEntry === entry
                }
            }
            visits?.value = owner
            onDispose { visits?.compareAndSet(owner, null) }
        }
        DisposableEffect(navigationRouter, entry) {
            val detach = navigationRouter.origins?.bindOrigin { target ->
                val resumed = visit.value ?: return@bindOrigin null
                val permits = access.capture() ?: return@bindOrigin null
                if (navController.currentBackStackEntry !== entry ||
                    (target != null && entry.destination.hasRoute(target))
                ) {
                    null
                } else {
                    NavigationOrigin(entry.id) { resumed.isCurrent() && permits() }
                }
            }
            onDispose { detach?.invoke() }
        }
    }

    LaunchedEffect(navigationRouter) {
        navigationRouter.observePipeline().collect {
            if (!currentAccess.value()) return@collect
            when (it) {
                is CustomNavigationCommand -> navigator.executeCommand(it)
                is NavigationCommand -> navigator.executeCommand(it)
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
            hasAppAccess = { currentAccess.value() },
        )

        this.walletNavGraph(
            storageCheckViewModel = storageCheckViewModel,
            walletViewModel = walletViewModel,
            navigationRouter = navigationRouter,
            navController = navController,
        )
    }

    LaunchedEffect(secretState, navController) {
        if (!currentAccess.value()) return@LaunchedEffect
        navController.showWalletRoot(secretState) { keyboardManager.close() }
    }

    ObserveForegroundMigration(secretState, migrationAppHooks, navigator, currentAccess.value)
    ObserveExternalPaymentScan(secretState, navigator, currentAccess.value)

    LaunchedEffect(secretState, navController) {
        if (secretState != SecretState.READY) return@LaunchedEffect
        navController.currentBackStackEntryFlow.first {
            it.destination.parent?.route == MainAppGraph::class.qualifiedName
        }
        giftCardLinkStore.isInAppScanRequested.filter { it }.collect {
            if (currentAccess.value()) navigateToRedeemGiftCard.openRequestedInAppScan()
        }
    }
}

@Composable
internal fun ObserveExternalPaymentScan(
    secretState: SecretState,
    navigator: NavigatorImpl,
    hasAppAccess: () -> Boolean,
) {
    val requests = koinInject<ExternalPaymentScanRequest>()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val navController = LocalNavController.current
    val currentAccess = rememberUpdatedState(hasAppAccess)
    LaunchedEffect(secretState, lifecycle, navController, navigator, requests) {
        val target = if (secretState == SecretState.READY) MainAppGraph::class else OnboardingGraph::class
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            combine(requests.changes, navController.currentBackStackEntryFlow) { _, _ -> Unit }.collect {
                val canPresent = {
                    currentAccess.value() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                        navController.currentDestination?.parent?.route == target.qualifiedName &&
                        (secretState == SecretState.READY || navController.hasInterruptedSetupRoot())
                }
                requests.present(canPresent) { command, allowed ->
                    navController.currentDestination?.hasRoute<ThirdPartyScan>() == true ||
                        navigator.executeWhen(command, allowed)
                }
            }
        }
    }
}

@Composable
private fun ObserveForegroundMigration(
    secretState: SecretState,
    hooks: MigrationAppHooks,
    navigator: NavigatorImpl,
    hasAppAccess: () -> Boolean,
) {
    val navController = LocalNavController.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentAccess = rememberUpdatedState(hasAppAccess)
    LaunchedEffect(secretState, navController, lifecycle, navigator, hooks) {
        if (secretState != SecretState.READY) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val home = navController.currentBackStackEntryFlow.first {
                it.destination.hasRoute<HomeArgs>()
            }
            val accessAtStart = currentAccess.value
            hooks.checkRecovery(
                canPresent = {
                    accessAtStart() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                        navController.currentBackStackEntry === home
                },
                navigate = navigator::executeWhen,
            )
        }
    }
    LaunchedEffect(secretState, navController, lifecycle, navigator, hooks) {
        if (secretState != SecretState.READY) return@LaunchedEffect
        val canPresent = {
            currentAccess.value() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                navController.currentDestination?.parent?.route == MainAppGraph::class.qualifiedName
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            navController.currentBackStackEntryFlow.first {
                it.destination.parent?.route == MainAppGraph::class.qualifiedName
            }
            hooks.notificationChanges.collect { hooks.presentNotification(canPresent, navigator::executeWhen) }
        }
    }
}

@Serializable
data object OnboardingGraph

@Serializable
data object MainAppGraph
