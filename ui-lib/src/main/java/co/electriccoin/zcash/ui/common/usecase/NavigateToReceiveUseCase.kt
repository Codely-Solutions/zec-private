package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.receive.ReceiveArgs
import co.electriccoin.zcash.ui.screen.request.RequestArgs
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.reflect.KClass

class NavigateToReceiveUseCase(
    private val navigationRouter: NavigationRouter,
    private val accountDataSource: AccountDataSource,
    private val navigateToRequestZec: NavigateToRequestZecUseCase,
    private val showError: ShowErrorUseCase,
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
        try {
            accountDataSource.requestNextShieldedAddress()
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (origin.isCurrent()) showError(stringRes(R.string.receive_address_unavailable))
            return
        }
        if (origin.isCurrent()) open(origin)
    }
}
