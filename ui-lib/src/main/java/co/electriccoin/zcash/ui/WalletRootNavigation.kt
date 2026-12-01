package co.electriccoin.zcash.ui

import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.screen.onboarding.Onboarding
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan

internal inline fun NavController.showWalletRoot(secretState: SecretState, closeKeyboard: () -> Unit) {
    val destination = currentDestination
    val parent = destination?.parent
    val settingUp = secretState == SecretState.NONE || secretState == SecretState.SETTING_UP
    when {
        secretState == SecretState.INCOMPLETE && !hasInterruptedSetupRoot() -> {
            closeKeyboard()
            navigate(OnboardingGraph) { popUpTo(graph.id) }
        }
        secretState == SecretState.READY && parent?.hasRoute<MainAppGraph>() != true -> {
            closeKeyboard()
            navigate(MainAppGraph) { popUpTo(OnboardingGraph) { inclusive = true } }
        }
        settingUp && parent?.hasRoute<OnboardingGraph>() != true -> {
            closeKeyboard()
            navigate(OnboardingGraph) { popUpTo(MainAppGraph) { inclusive = true } }
        }
    }
}

internal fun NavController.hasInterruptedSetupRoot(): Boolean =
    currentDestination?.hasRoute<Onboarding>() == true ||
        (currentDestination?.hasRoute<ThirdPartyScan>() == true &&
            previousBackStackEntry?.destination?.hasRoute<Onboarding>() == true)
