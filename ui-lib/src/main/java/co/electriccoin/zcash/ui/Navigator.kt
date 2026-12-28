package co.electriccoin.zcash.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.widget.Toast
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.NavOptionsBuilder
import androidx.navigation.serialization.generateHashCode
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.common.provider.AppearanceModeStorageProvider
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
    private val appearanceModeStorageProvider: AppearanceModeStorageProvider,
    private val isOledEnabledStorageProvider: IsOledEnabledStorageProvider,
    private val origins: NavigationOrigins? = null,
) : Navigator {
    override suspend fun executeCommand(command: NavigationCommand) {
        executeWhen(command) { true }
    }

    internal suspend fun executeWhen(command: NavigationCommand, canNavigate: () -> Boolean): Boolean {
        val origin = origins?.let { source -> navController.currentBackStackEntry?.let { source.captureVisit(it.id) } }
        keyboardManager.close()
        val admitted = when {
            !canNavigate() -> null
            command is NavigationCommand.FromEntry -> command.resolve(navController.currentBackStackEntry)
            else -> command
        }
        when (admitted) {
            null, is NavigationCommand.FromEntry -> return false
            is NavigationCommand.Forward -> forward(admitted, origin)
            is NavigationCommand.Replace -> replace(admitted, origin)
            is NavigationCommand.ReplaceAll -> replaceAll(admitted, origin)
            is NavigationCommand.ReplaceFrom -> replaceFrom(admitted, origin)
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

    private suspend fun replaceAll(command: NavigationCommand.ReplaceAll, origin: NavigationOrigin?) {
        val open = prepareLinks(command.routes, origin) ?: return
        command.routes.forEachIndexed { index, route ->
            when (route) {

                is ExternalUrl -> {
                    requireLastRoute(index, command.routes)
                    if (open(route) && index == 0) {
                        navController.currentDestination?.parent?.startDestinationId?.let {
                            navController.popBackStack(
                                destinationId = it,
                                inclusive = false
                            )
                        }
                    }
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
    private suspend fun replaceFrom(command: NavigationCommand.ReplaceFrom, origin: NavigationOrigin?) {
        val open = prepareLinks(command.routes, origin) ?: return
        val popUpToId = command.route.serializer().generateHashCode()
        command.routes.forEachIndexed { index, route ->
            when (route) {

                is ExternalUrl -> {
                    requireLastRoute(index, command.routes)
                    if (open(route) && index == 0) {
                        navController.popBackStack(destinationId = popUpToId, inclusive = true)
                    }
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

    private suspend fun replace(command: NavigationCommand.Replace, origin: NavigationOrigin?) {
        val open = prepareLinks(command.routes, origin) ?: return
        command.routes.forEachIndexed { index, route ->
            when (route) {

                is ExternalUrl -> {
                    requireLastRoute(index, command.routes)
                    if (open(route) && index == 0) {
                        navController.popBackStack()
                    }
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

    private suspend fun forward(command: NavigationCommand.Forward, origin: NavigationOrigin?) {
        val open = prepareLinks(command.routes, origin) ?: return
        command.routes.forEach { route ->
            when (route) {
                is ExternalUrl -> open(route)
                is ScanGiftCardArgs -> if (!repeatsExternalGiftScan(route)) navController.executeNavigation(route)
                else -> navController.executeNavigation(route = route)
            }
        }
    }

    private fun repeatsExternalGiftScan(route: ScanGiftCardArgs): Boolean =
        route.isFromExternalLink && navController.currentBackStackEntry
            ?.takeIf { it.destination.hasRoute<ScanGiftCardArgs>() }
            ?.toRoute<ScanGiftCardArgs>() == route

    private fun requireLastRoute(index: Int, routes: List<Any>) {
        if (index != routes.lastIndex) {
            throw UnsupportedOperationException("External url can be opened as last screen only")
        }
    }

    // Resolve preferences and check the initiating visit before any route in this command changes it.
    private suspend fun prepareLinks(routes: List<Any>, origin: NavigationOrigin?): ((ExternalUrl) -> Boolean)? {
        if (routes.none { it is ExternalUrl }) return { false }
        val mode = appearanceModeStorageProvider.getOrSystem()
        val oled = isOledEnabledStorageProvider.get() == true
        val current = origin != null && origin.isCurrent() && navController.currentBackStackEntry?.id == origin.entryId
        val launch: (ExternalUrl) -> Boolean = { route ->
            val opened = WebBrowserUtil.startActivity(activity, route.url, mode, oled)
            if (!opened) Toast.makeText(activity, R.string.private_link_failed, Toast.LENGTH_LONG).show()
            opened
        }
        return launch.takeIf { current }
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
