package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.stageResultFrom

class ContactMutationAccess(
    private val navigation: NavigationRouter,
    private val appAccess: AppAccessSession,
    private val walletWriteAccess: WalletWriteAccess,
) {
    internal fun capture(sourceEntryId: String?, displayedPermit: () -> Boolean): ContactMutation? {
        if (!displayedPermit()) return null
        return navigation.captureWalletScreenAction(sourceEntryId, appAccess)?.let { visit ->
            val wallet = walletWriteAccess.token()
            val permits = { displayedPermit() && visit() && walletWriteAccess.permits(wallet) }
            ContactMutation(permits) {
                navigation.stageResultFrom(sourceEntryId, permits) { NavigationCommand.Back }
            }.takeIf { permits() }
        }
    }
}

internal class ContactMutation(val permits: () -> Boolean, val closeSource: () -> Unit)
