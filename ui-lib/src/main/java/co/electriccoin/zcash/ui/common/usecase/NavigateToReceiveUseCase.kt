package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.receive.ReceiveArgs
import co.electriccoin.zcash.ui.screen.request.RequestArgs
import kotlin.reflect.KClass

class NavigateToReceiveUseCase(
    private val navigationRouter: NavigationRouter,
    private val accountDataSource: AccountDataSource,
    private val navigateToRequestZec: NavigateToRequestZecUseCase,
) {
    suspend operator fun invoke() = rotateFor(ReceiveArgs::class) { origin ->
        navigationRouter.navigateFromVisit(origin.entryId, origin.isCurrent) {
            NavigationCommand.Forward(listOf(ReceiveArgs))
        }
    }

    suspend fun requestShielded() = rotateFor(RequestArgs::class) { origin ->
        navigateToRequestZec.openFrom(origin.entryId, ReceiveAddressType.Unified.ordinal, origin.isCurrent)
    }

    private suspend fun rotateFor(destination: KClass<*>, open: (NavigationOrigin) -> Unit) {
        val visit = navigationRouter.origins?.captureOrigin(destination) ?: return
        val revision = accountDataSource.selectionRevision
        val origin = NavigationOrigin(visit.entryId) {
            visit.isCurrent() && revision == accountDataSource.selectionRevision
        }
        if (!origin.isCurrent()) return
        accountDataSource.requestNextShieldedAddress()
        if (origin.isCurrent()) open(origin)
    }
}
