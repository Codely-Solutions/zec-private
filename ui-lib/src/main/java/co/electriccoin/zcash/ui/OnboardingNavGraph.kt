package co.electriccoin.zcash.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.navigation.toRoute
import cash.z.ecc.android.sdk.fixture.WalletFixture
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.common.viewmodel.WalletViewModel
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.screen.error.AndroidErrorBottomSheet
import co.electriccoin.zcash.ui.screen.error.AndroidErrorDialog
import co.electriccoin.zcash.ui.screen.error.ErrorBottomSheet
import co.electriccoin.zcash.ui.screen.error.ErrorDialog
import co.electriccoin.zcash.ui.screen.onboarding.Onboarding
import co.electriccoin.zcash.ui.screen.onboarding.persistExistingWalletWithSeedPhrase
import co.electriccoin.zcash.ui.screen.onboarding.view.Onboarding
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateArgs
import co.electriccoin.zcash.ui.screen.restore.date.RestoreDateScreen
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationArgs
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationScreen
import co.electriccoin.zcash.ui.screen.restore.height.AndroidRestoreHeight
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeight
import co.electriccoin.zcash.ui.screen.restore.info.AndroidSeedInfo
import co.electriccoin.zcash.ui.screen.restore.info.SeedInfo
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedArgs
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedScreen
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedVM
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorArgs
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorScreen
import co.electriccoin.zcash.ui.screen.scan.thirdparty.AndroidThirdPartyScan
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import kotlinx.coroutines.flow.first
import org.koin.androidx.compose.koinViewModel

fun NavGraphBuilder.onboardingNavGraph(
    activity: ComponentActivity,
    navigationRouter: NavigationRouter,
    walletViewModel: WalletViewModel,
    hasAppAccess: () -> Boolean,
) {
    navigation<OnboardingGraph>(
        startDestination = Onboarding,
    ) {
        composable<Onboarding> { entry ->
            val initialization by walletViewModel.walletInitialization.collectAsStateWithLifecycle()
            val secretState by walletViewModel.secretState.collectAsStateWithLifecycle()
            val navController = LocalNavController.current
            val canStart = {
                hasAppAccess() && navController.currentBackStackEntry === entry &&
                    entry.lifecycle.currentState == Lifecycle.State.RESUMED
            }
            val continuing = secretState == SecretState.INCOMPLETE || secretState == SecretState.SETTING_UP
            val continueSetup: (() -> Unit)? = if (continuing) {
                { if (canStart()) walletViewModel.continueWalletSetup() }
            } else {
                null
            }
            Onboarding(
                initialization = initialization,
                continueWalletSetup = continueSetup,
                onImportWallet = importWallet@{
                    if (!canStart()) return@importWallet
                    if (VersionInfo.testLabFixturesEnabled(activity)) {
                        persistExistingWalletWithSeedPhrase(
                            activity.applicationContext,
                            walletViewModel,
                            SeedPhrase.Companion.new(WalletFixture.Alice.seedPhrase),
                            WalletFixture.Alice
                                .getBirthday(ZcashNetwork.Companion.fromResources(activity.applicationContext))
                        )
                    } else {
                        navigationRouter.forward(RestoreSeedArgs)
                    }
                },
                onCreateWallet = createWallet@{
                    if (!canStart()) return@createWallet
                    if (VersionInfo.testLabFixturesEnabled(activity)) {
                        persistExistingWalletWithSeedPhrase(
                            activity.applicationContext,
                            walletViewModel,
                            SeedPhrase.Companion.new(WalletFixture.Alice.seedPhrase),
                            WalletFixture.Alice.getBirthday(
                                ZcashNetwork.Companion.fromResources(
                                    activity.applicationContext
                                )
                            )
                        )
                    } else {
                        walletViewModel.createNewWallet()
                    }
                }
            )
        }
        restoreScreens({ walletViewModel.secretState.value }, hasAppAccess)
        composable<ThirdPartyScan> { entry -> AndroidThirdPartyScan(entry, walletRoutesAllowed = false) }
        dialogComposable<ErrorDialog> { AndroidErrorDialog(it) }
        dialogComposable<ErrorBottomSheet> { AndroidErrorBottomSheet(it) }
    }
}

internal fun NavGraphBuilder.restoreScreens(
    secretState: () -> SecretState,
    hasAppAccess: () -> Boolean,
) {
    composable<RestoreSeedArgs> { entry ->
        RestoreSeedScreen(koinViewModel(viewModelStoreOwner = entry))
    }
    composable<RestoreHeight> { entry ->
        val args = entry.toRoute<RestoreHeight>()
        WithRestoreSession(entry, args.sessionId, secretState, hasAppAccess) { AndroidRestoreHeight(args) }
    }
    composable<RestoreDateArgs> { entry ->
        val args = entry.toRoute<RestoreDateArgs>()
        WithRestoreSession(entry, args.sessionId, secretState, hasAppAccess) { RestoreDateScreen(args) }
    }
    composable<RestoreEstimationArgs> { entry ->
        val args = entry.toRoute<RestoreEstimationArgs>()
        WithRestoreSession(entry, args.sessionId, secretState, hasAppAccess) { RestoreEstimationScreen(args) }
    }
    dialogComposable<SeedInfo> { AndroidSeedInfo() }
    dialogComposable<RestoreTorArgs> { entry ->
        val args = entry.toRoute<RestoreTorArgs>()
        WithRestoreSession(entry, args.sessionId, secretState, hasAppAccess) { RestoreTorScreen(args, it) }
    }
}

@Composable
private fun WithRestoreSession(
    entry: NavBackStackEntry,
    sessionId: String,
    secretState: () -> SecretState,
    hasAppAccess: () -> Boolean,
    content: @Composable (RestoreSeedVM) -> Unit,
) {
    val controller = LocalNavController.current
    val owner = controller.restoreSeedEntry()
    val seedEntry = owner?.let { koinViewModel<RestoreSeedVM>(viewModelStoreOwner = it) }
    if (seedEntry?.restoreSession?.resolve(sessionId) != null) {
        content(seedEntry)
    } else {
        LaunchedEffect(entry, sessionId) {
            fun ownsRecovery(current: NavBackStackEntry) =
                current.id == entry.id ||
                    (current.destination.hasRoute<SeedInfo>() && controller.previousBackStackEntry?.id == entry.id)
            controller.currentBackStackEntryFlow.first { ownsRecovery(it) }
            if (hasAppAccess() && controller.currentBackStackEntry?.let(::ownsRecovery) == true) {
                val state = secretState()
                if (state == SecretState.NONE) seedEntry?.discardDraft()
                controller.recoverMissingRestoreSession(state)
            }
        }
    }
}

private fun NavHostController.restoreSeedEntry(): NavBackStackEntry? = try {
    getBackStackEntry<RestoreSeedArgs>()
} catch (_: IllegalArgumentException) {
    null
}

internal fun NavHostController.recoverMissingRestoreSession(secretState: SecretState) {
    when (secretState) {
        SecretState.NONE -> {
            // An unresolvable session has no phrase authorized for continued Restore.
            navigate(OnboardingGraph) { popUpTo(graph.id) }
            navigate(RestoreSeedArgs)
        }

        SecretState.INCOMPLETE, SecretState.SETTING_UP -> {
            if (!popBackStack(Onboarding, inclusive = false)) {
                navigate(OnboardingGraph) { popUpTo(graph.id) }
            }
        }

        SecretState.LOADING, SecretState.UNAVAILABLE, SecretState.READY -> Unit
    }
}
