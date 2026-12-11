package co.electriccoin.zcash.ui.screen.accountlist

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import io.mockk.every
import io.mockk.mockk

internal const val WALLET_TEST_ENTRY_ID = "wallets"

internal fun NavigationRouter.deliverWalletTestCommands() {
    val entry = mockk<NavBackStackEntry> { every { id } returns WALLET_TEST_ENTRY_ID }
    every { custom(any()) } answers {
        val route = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()(entry)
        when (val command = (route as? NavigationCommand.FromEntry)?.resolve?.invoke(entry)) {
            NavigationCommand.Back -> back()
            is NavigationCommand.Forward -> forward(*command.routes.toTypedArray())
            is NavigationCommand.Replace -> replace(*command.routes.toTypedArray())
            else -> Unit
        }
    }
}
