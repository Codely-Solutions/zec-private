package co.electriccoin.zcash.ui

import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider

internal fun NavigationRouter.bindDisclosureAction(
    sourceEntryId: String?,
    access: AppAccessSession,
): WalletDisclosureAction? {
    val origin = sourceEntryId?.let { id ->
        activeEntry.value?.takeIf { it.id == id && it.hostResumed }
    }
    val grant = access.grant.value
    return if (grant == null || (sourceEntryId != null && origin == null)) {
        null
    } else {
        WalletDisclosureAction(grant, origin, this, access)
    }
}

internal class WalletDisclosureAction(
    val grant: AppAccessSession.Grant,
    private val origin: ActiveNavigationEntry?,
    private val router: NavigationRouter,
    private val access: AppAccessSession,
) {
    fun permits(): Boolean = access.permits(grant) && router.isAtActivation(origin, continuousForeground = true)

    suspend fun awaitCredentialReturn(appState: ApplicationStateProvider, ownsData: () -> Boolean): Boolean {
        val canReceive = { access.permits(grant) && ownsData() }
        if (origin == null) return canReceive()
        val returned = router.awaitForegroundAfterAuthentication(
            origin.id, appState.isInForeground, access.grantChanges(), canReceive, expectedVisit = origin,
        )
        return returned && canReceive() && router.retainsVisit(origin) && router.isForegroundAtEntry(origin.id)
    }
}
