package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.exchangerate.picker.CurrencyConversionPickerArgs
import co.electriccoin.zcash.ui.screen.swap.ab.SelectABSwapRecipientArgs
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerArgs
import co.electriccoin.zcash.ui.screen.swap.picker.SwapBlockchainPickerArgs
import co.electriccoin.zcash.ui.screen.swap.slippage.SwapSlippageArgs
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow

internal class PickerNavigationFixture {
    private val caller = ActiveNavigationEntry("caller", null)
    private val active = MutableStateFlow<ActiveNavigationEntry?>(caller)
    val forwarded = mutableListOf<Any>()
    var backCount = 0
        private set
    var permitBack = true

    val router = mockk<NavigationRouter> {
        every { activeEntry } returns active
        every { custom(any()) } answers {
            val source = active.value?.let { entry ->
                mockk<NavBackStackEntry> { every { id } returns entry.id }
            }
            val scoped = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()(source) as? NavigationCommand.ForEntry
            if (scoped != null) {
                scoped.acknowledge(scoped.isStillAllowed() && execute(scoped.buildCommand()))
            }
        }
    }

    private fun execute(command: NavigationCommand?): Boolean = when (command) {
        is NavigationCommand.Forward -> {
            val route = command.routes.single()
            forwarded.add(route)
            val request = when (route) {
                is CurrencyConversionPickerArgs -> route.requestId
                is SelectABSwapRecipientArgs -> route.requestId
                is SwapAssetPickerArgs -> route.requestId
                is SwapBlockchainPickerArgs -> route.requestId
                is SwapSlippageArgs -> route.requestId
                else -> error("Unexpected picker route")
            }
            active.value = ActiveNavigationEntry("picker-${forwarded.size}", null, pickerRequestId = request)
            true
        }
        NavigationCommand.Back -> {
            if (permitBack) {
                backCount += 1
                active.value = caller
            }
            permitBack
        }
        else -> false
    }
}
