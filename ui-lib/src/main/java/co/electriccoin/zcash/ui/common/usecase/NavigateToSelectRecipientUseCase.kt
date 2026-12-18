package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import co.electriccoin.zcash.ui.screen.addressbook.SelectABRecipientArgs

class NavigateToSelectRecipientUseCase(
    private val navigationRouter: NavigationRouter
) {
    operator fun invoke(entryId: String, isCurrent: () -> Boolean, addAddress: String?) {
        navigationRouter.navigateFromVisit(entryId, isCurrent) {
            val route = if (addAddress == null) SelectABRecipientArgs else AddZashiABContactArgs(addAddress)
            NavigationCommand.Forward(listOf(route))
        }
    }
}
