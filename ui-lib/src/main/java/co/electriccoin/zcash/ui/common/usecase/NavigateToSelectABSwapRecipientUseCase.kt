package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.screen.swap.ab.SelectABSwapRecipientArgs

class NavigateToSelectABSwapRecipientUseCase(
    navigationRouter: NavigationRouter
) {
    internal val requests = PickerRequests<EnhancedABContact>(navigationRouter)

    suspend operator fun invoke(network: String? = null, sourceEntryId: String? = null): EnhancedABContact? {
        val args = SelectABSwapRecipientArgs(network = network)
        return requests.open(args.requestId, args, sourceEntryId)
    }

    suspend fun onSelectionCancelled(args: SelectABSwapRecipientArgs) = requests.close(args.requestId)

    suspend fun onSelected(contact: EnhancedABContact, args: SelectABSwapRecipientArgs) {
        if (args.network != null && !args.network.equals(contact.blockchain?.chainTicker, ignoreCase = true)) return
        requests.close(args.requestId, contact)
    }
}
