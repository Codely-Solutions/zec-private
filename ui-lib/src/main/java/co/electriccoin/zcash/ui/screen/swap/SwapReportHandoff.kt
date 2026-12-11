package co.electriccoin.zcash.ui.screen.swap

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.stageResultFrom

internal class SwapReportHandoff(
    private val navigationRouter: NavigationRouter,
    private val sourceEntryId: String,
) {
    private var dismissed = false

    fun capture(displayed: ActiveNavigationEntry?, allowed: () -> Boolean): () -> Boolean {
        val entry = displayed?.takeIf { it.id == sourceEntryId && it.hostResumed }
        return {
            !dismissed && entry != null && navigationRouter.isAtActivation(entry, continuousForeground = true) &&
                allowed()
        }
    }

    fun clear() = navigationRouter.discardResultFrom(sourceEntryId)

    fun dismiss() {
        if (navigationRouter.activeEntry.value?.id == sourceEntryId) {
            dismissed = true
            navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.Back }
        }
    }
}
