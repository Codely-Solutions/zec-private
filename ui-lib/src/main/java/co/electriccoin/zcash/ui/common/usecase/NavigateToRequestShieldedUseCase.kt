package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType

class NavigateToRequestShieldedUseCase(
    private val accountDataSource: AccountDataSource,
    private val navigateToRequestZec: NavigateToRequestZecUseCase,
) {
    suspend operator fun invoke(
        requestNewAddress: Boolean = true,
        sourceEntryId: String? = null,
        canNavigate: () -> Boolean = { true },
    ) {
        if (!canNavigate()) return
        val canUseAccount = accountDataSource.captureFundingAccount(sourceEntryId)
        if (requestNewAddress) accountDataSource.requestNextShieldedAddress()
        navigateToRequestZec.openFrom(sourceEntryId, ReceiveAddressType.Unified.ordinal) {
            canNavigate() && canUseAccount()
        }
    }
}
