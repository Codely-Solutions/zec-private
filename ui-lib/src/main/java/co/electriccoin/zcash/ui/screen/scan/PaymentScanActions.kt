package co.electriccoin.zcash.ui.screen.scan

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.navigateFromVisit

internal class PaymentScanActions(
    private val router: NavigationRouter,
    private val entryId: String,
    private val visit: ScreenVisit?,
    private val access: AppAccessSession,
    private val grant: AppAccessSession.Grant?,
) {
    fun permits() = visit?.isCurrent() == true && access.permits(grant)

    fun back() = navigate(NavigationCommand.Back)

    fun open(zip321: Boolean) = navigate(
        NavigationCommand.Forward(listOf(ScanArgs(ScanFlow.SEND, zip321, entryId)))
    )

    private fun navigate(command: NavigationCommand) {
        if (permits()) router.navigateFromVisit(entryId, ::permits) { command }
    }
}
