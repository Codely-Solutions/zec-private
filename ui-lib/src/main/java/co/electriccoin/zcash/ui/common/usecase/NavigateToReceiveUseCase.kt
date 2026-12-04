package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.screen.receive.ReceiveArgs

class NavigateToReceiveUseCase(
    private val navigationRouter: NavigationRouter,
    private val accountDataSource: AccountDataSource
) {
    suspend operator fun invoke(sourceEntryId: String? = null, canNavigate: () -> Boolean = { true }) {
        if (!canNavigate()) return
        val canUseAccount = accountDataSource.captureFundingAccount(sourceEntryId)
        accountDataSource.requestNextShieldedAddress()
        navigationRouter.commitFrom(sourceEntryId, { canNavigate() && canUseAccount() }) {
            NavigationCommand.Forward(listOf(ReceiveArgs))
        }
    }
}

internal fun AccountDataSource.captureFundingAccount(sourceEntryId: String?): () -> Boolean {
    if (sourceEntryId == null) return { true }
    val origin = allAccounts.value?.firstOrNull { it.isSelected }?.sdkAccount?.accountUuid
    return { origin == null || allAccounts.value?.firstOrNull { it.isSelected }?.sdkAccount?.accountUuid == origin }
}
