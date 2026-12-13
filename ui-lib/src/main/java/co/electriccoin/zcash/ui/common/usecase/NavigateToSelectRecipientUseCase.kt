package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.screen.addressbook.SelectABRecipientArgs

class NavigateToSelectRecipientUseCase(
    private val navigationRouter: NavigationRouter
) {
    suspend operator fun invoke(sendEntryId: String, ownsVisit: () -> Boolean) =
        navigationRouter.commitFrom(sendEntryId, ownsVisit) {
            NavigationCommand.Forward(listOf(SelectABRecipientArgs(sendEntryId)))
        }
}
