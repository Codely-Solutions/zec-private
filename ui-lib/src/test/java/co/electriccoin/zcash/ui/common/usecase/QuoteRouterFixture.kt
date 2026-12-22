package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationOrigins
import co.electriccoin.zcash.ui.NavigationRouter
import io.mockk.every
import io.mockk.mockk

internal fun NavigationRouter.collectQuoteCommands(current: () -> Boolean = { true }) {
    val entry = mockk<NavBackStackEntry> { every { id } returns "quote-source" }
    val sources = NavigationOrigins().apply { bindOrigin { NavigationOrigin(entry.id, current) } }
    every { origins } returns sources
    every { custom(any()) } answers {
        val command = firstArg<(NavBackStackEntry?) -> NavigationCommand?>().invoke(entry)
        val delivery = (command as? NavigationCommand.FromEntry)?.resolve(entry)
        if (delivery is NavigationCommand.Forward) forward(*delivery.routes.toTypedArray())
    }
}
