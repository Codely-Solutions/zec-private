package co.electriccoin.zcash.ui.screen.connectledger.common

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter

class LedgerBluetoothRequest internal constructor(
    val sequence: Int,
    internal val routeActivation: Long?,
)

internal fun LedgerBluetoothRequest?.nextAt(router: NavigationRouter, sourceEntryId: String?) = LedgerBluetoothRequest(
    sequence = (this?.sequence ?: 0) + 1,
    routeActivation = sourceEntryId?.let { id ->
        router.activeEntry.value?.takeIf { it.id == id }?.routeActivation
    },
)

internal fun NavigationRouter.bluetoothLaunchOwner(
    sourceEntryId: String,
    request: LedgerBluetoothRequest?,
): ActiveNavigationEntry? = activeEntry.value?.takeIf {
    it.id == sourceEntryId && it.hostResumed && (request == null || request.routeActivation == it.routeActivation)
}
