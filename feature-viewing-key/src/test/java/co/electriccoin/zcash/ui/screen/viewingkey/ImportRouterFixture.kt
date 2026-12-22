package co.electriccoin.zcash.ui.screen.viewingkey

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationOrigins
import co.electriccoin.zcash.ui.NavigationRouter
import io.mockk.every
import io.mockk.mockk

internal fun NavigationRouter.collectImportCommands(permits: () -> Boolean = { true }) {
    val entry = mockk<NavBackStackEntry> { every { id } returns "import-source" }
    val sources = NavigationOrigins().apply { bindOrigin { NavigationOrigin(entry.id, permits) } }
    every { origins } returns sources
    every { custom(any()) } answers {
        val command = firstArg<(NavBackStackEntry?) -> NavigationCommand?>().invoke(entry)
        val delivery = (command as? NavigationCommand.FromEntry)?.resolve(entry)
        when (delivery) {
            is NavigationCommand.Forward -> forward(*delivery.routes.toTypedArray())
            is NavigationCommand.Replace -> replace(*delivery.routes.toTypedArray())
            NavigationCommand.Back -> back()
            else -> Unit
        }
    }
}
