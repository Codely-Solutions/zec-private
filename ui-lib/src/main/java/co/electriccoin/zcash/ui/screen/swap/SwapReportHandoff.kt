package co.electriccoin.zcash.ui.screen.swap

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.isAtActivation

internal class SwapReportHandoff(
    private val navigationRouter: NavigationRouter,
    private val sourceEntryId: String,
) {
    private var dismissed = false

    fun capture(allowed: () -> Boolean): () -> Boolean {
        val entry = navigationRouter.activeEntry.value?.takeIf { it.id == sourceEntryId && it.hostResumed }
        return {
            !dismissed && entry != null && navigationRouter.isAtActivation(entry, continuousForeground = true) &&
                allowed()
        }
    }

    fun dismiss() {
        if (navigationRouter.activeEntry.value?.id == sourceEntryId) {
            dismissed = true
            navigationRouter.backFrom(sourceEntryId)
        }
    }
}
