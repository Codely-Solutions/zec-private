package co.electriccoin.zcash.ui.screen.common

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.discardResultFrom

/** Retires earlier estimates even when Next is used again for the same month. */
internal class BirthdayEstimateRequest(
    private val navigationRouter: NavigationRouter,
    private val sourceEntryId: String?,
) {
    private var current: Any? = null

    fun start(): () -> Boolean {
        val request = Any()
        current = request
        navigationRouter.discardResultFrom(sourceEntryId)
        return { current === request }
    }

    fun retire() {
        current = null
        navigationRouter.discardResultFrom(sourceEntryId)
    }
}
