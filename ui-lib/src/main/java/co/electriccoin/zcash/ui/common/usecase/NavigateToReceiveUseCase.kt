package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.FreshShieldedAddressUnavailableException
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.receive.ReceiveArgs
import co.electriccoin.zcash.ui.screen.receive.info.AddressReuseArgs
import co.electriccoin.zcash.ui.screen.request.RequestArgs
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.CancellationException
import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import kotlin.reflect.KClass

class NavigateToReceiveUseCase(
    private val navigationRouter: NavigationRouter,
    private val accountDataSource: AccountDataSource,
    private val navigateToRequestZec: NavigateToRequestZecUseCase,
    private val showError: ShowErrorUseCase,
) {
    suspend operator fun invoke() = rotateFor(ReceiveArgs::class) { origin, warn ->
        navigationRouter.navigateFromVisit(origin.entryId, origin.isCurrent) {
            NavigationCommand.Forward(listOfNotNull(ReceiveArgs, AddressReuseArgs.takeIf { warn }))
        }
    }

    suspend fun requestShielded() = rotateFor(RequestArgs::class) { origin, warn ->
        navigateToRequestZec.openFrom(origin.entryId, ReceiveAddressType.Unified.ordinal, origin.isCurrent, warn)
    }

    private suspend fun rotateFor(destination: KClass<*>, open: (NavigationOrigin, Boolean) -> Unit) {
        val visit = navigationRouter.origins?.captureOrigin(destination) ?: return
        val revision = accountDataSource.selectionRevision
        val origin = NavigationOrigin(visit.entryId) {
            visit.isCurrent() && revision == accountDataSource.selectionRevision
        }
        if (!origin.isCurrent()) return
        val result = runCatchingWhileActive { accountDataSource.requestNextShieldedAddress() }
        val failure = result.exceptionOrNull()
        if (origin.isCurrent()) {
            when (failure) {
                null -> open(origin, false)
                is FreshShieldedAddressUnavailableException -> open(origin, true)
                is CancellationException -> showError(stringRes(R.string.receive_address_unavailable))
                else -> throw failure
            }
        }
    }
}
