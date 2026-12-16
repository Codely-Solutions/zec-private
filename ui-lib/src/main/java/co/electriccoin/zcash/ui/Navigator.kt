package co.electriccoin.zcash.ui

import android.annotation.SuppressLint
import android.app.Activity
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.NavOptionsBuilder
import androidx.navigation.serialization.generateHashCode
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.common.provider.AppearanceModeStorageProvider
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.provider.IsOledEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.getOrSystem
import co.electriccoin.zcash.ui.design.KeyboardManager
import co.electriccoin.zcash.ui.screen.ExternalUrl
import co.electriccoin.zcash.ui.screen.about.util.WebBrowserUtil
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.serializer

interface Navigator {
    suspend fun executeCommand(command: NavigationCommand)

    suspend fun executeCommand(command: CustomNavigationCommand)
}

@Suppress("TooManyFunctions")
class NavigatorImpl(
    private val activity: Activity,
    private val navController: NavHostController,
    private val keyboardManager: KeyboardManager,
    private val applicationStateProvider: ApplicationStateProvider,
    private val appearanceModeStorageProvider: AppearanceModeStorageProvider,
    private val isOledEnabledStorageProvider: IsOledEnabledStorageProvider,
) : Navigator {
    override suspend fun executeCommand(command: NavigationCommand) {
        executeWhen(command) { true }
    }

    internal suspend fun executeWhen(command: NavigationCommand, canNavigate: () -> Boolean): Boolean {
        keyboardManager.close()
        val admitted = when {
            !canNavigate() -> null
            command is NavigationCommand.FromEntry -> command.resolve(navController.currentBackStackEntry)
            else -> command
        }
        when (admitted) {
            null, is NavigationCommand.FromEntry -> return false
            is NavigationCommand.Forward -> forward(admitted)
            is NavigationCommand.Replace -> replace(admitted)
            is NavigationCommand.ReplaceAll -> replaceAll(admitted)
            is NavigationCommand.ReplaceFrom -> replaceFrom(admitted)
            NavigationCommand.Back -> navController.popBackStack()
            is NavigationCommand.BackTo -> backTo(admitted)
            NavigationCommand.BackToRoot -> backToRoot()
        }
        return true
    }

    override suspend fun executeCommand(command: CustomNavigationCommand) {
        val current = navController.currentBackStackEntry
        val new = command.block(current)
        if (new != null) {
            executeCommand(new)
        }
    }

    @SuppressLint("RestrictedApi")
    @OptIn(InternalSerializationApi::class)
    private fun backTo(command: NavigationCommand.BackTo) {
        navController.popBackStack(
            destinationId = command.route.serializer().generateHashCode(),
            inclusive = false
        )
    }

    private fun backToRoot() {
        navController.currentDestination?.parent?.startDestinationId?.let {
            navController.popBackStack(
                destinationId = it,
                inclusive = false
            )
        }
    }

    private suspend fun replaceAll(command: NavigationCommand.ReplaceAll) {
        command.routes.forEachIndexed { index, route ->
            when (route) {

                is ExternalUrl -> {
                    if (index == 0) {
                        navController.currentDestination?.parent?.startDestinationId?.let {
                            navController.popBackStack(
                                route = it,
                                inclusive = false
                            )
                        }
                    }

                    if (index != command.routes.lastIndex) {
                        throw UnsupportedOperationException("External url can be opened as last screen only")
                    }

                    applicationStateProvider.onThirdPartyUiShown()
                    startWebBrowser(route)
                }

                else -> {
                    navController.executeNavigation(route = route) {
                        if (index == 0) {
                            navController.currentDestination?.parent?.startDestinationId?.let {
                                popUpTo(it) {
                                    inclusive = false
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("RestrictedApi")
    @OptIn(InternalSerializationApi::class)
    private suspend fun replaceFrom(command: NavigationCommand.ReplaceFrom) {
        val popUpToId = command.route.serializer().generateHashCode()
        command.routes.forEachIndexed { index, route ->
            when (route) {

                is ExternalUrl -> {
                    if (index == 0) {
                        navController.popBackStack(destinationId = popUpToId, inclusive = true)
                    }

                    if (index != command.routes.lastIndex) {
                        throw UnsupportedOperationException("External url can be opened as last screen only")
                    }

                    applicationStateProvider.onThirdPartyUiShown()
                    startWebBrowser(route)
                }

                else -> {
                    navController.executeNavigation(route = route) {
                        if (index == 0) {
                            popUpTo(popUpToId) {
                                inclusive = true
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun replace(command: NavigationCommand.Replace) {
        command.routes.forEachIndexed { index, route ->
            when (route) {

                is ExternalUrl -> {
                    if (index == 0) {
                        navController.popBackStack()
                    }

                    if (index != command.routes.lastIndex) {
                        throw UnsupportedOperationException("External url can be opened as last screen only")
                    }

                    applicationStateProvider.onThirdPartyUiShown()
                    startWebBrowser(route)
                }

                else -> {
                    navController.executeNavigation(route = route) {
                        if (index == 0) {
                            popUpTo(navController.currentBackStackEntry?.destination?.id ?: 0) {
                                inclusive = true
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun forward(command: NavigationCommand.Forward) {
        command.routes.forEach { route ->
            when (route) {
                is ExternalUrl -> startWebBrowser(route)
                is ScanGiftCardArgs -> if (!repeatsExternalGiftScan(route)) navController.executeNavigation(route)
                else -> navController.executeNavigation(route = route)
            }
        }

        if (command.routes.lastOrNull() is ExternalUrl) {
            applicationStateProvider.onThirdPartyUiShown()
        }
    }

    private fun repeatsExternalGiftScan(route: ScanGiftCardArgs): Boolean =
        route.isFromExternalLink && navController.currentBackStackEntry
            ?.takeIf { it.destination.hasRoute<ScanGiftCardArgs>() }
            ?.toRoute<ScanGiftCardArgs>() == route

    private suspend fun startWebBrowser(route: ExternalUrl) {
        WebBrowserUtil.startActivity(
            activity = activity,
            url = route.url,
            appearanceMode = appearanceModeStorageProvider.getOrSystem(),
            isOledEnabled = isOledEnabledStorageProvider.get() == true
        )
    }

    private fun NavHostController.executeNavigation(
        route: Any,
        builder: (NavOptionsBuilder.() -> Unit)? = null
    ) {
        if (route is String) {
            if (builder == null) {
                navigate(route)
            } else {
                navigate(route, builder)
            }
        } else {
            if (builder == null) {
                navigate(route)
            } else {
                navigate(route, builder)
            }
        }
    }

}
