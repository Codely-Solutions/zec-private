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
        val ownsRequest = { canNavigate() && canUseAccount() }
        accountDataSource.requestNextShieldedAddress(canRotate = ownsRequest.takeIf { sourceEntryId != null })
        navigationRouter.commitFrom(sourceEntryId, ownsRequest) {
            NavigationCommand.Forward(listOf(ReceiveArgs))
        }
    }
}

internal fun AccountDataSource.captureFundingAccount(sourceEntryId: String?): () -> Boolean {
    if (sourceEntryId == null) return { true }
    val origin = allAccounts.value?.firstOrNull { it.isSelected }?.sdkAccount?.accountUuid
    return { origin == null || allAccounts.value?.firstOrNull { it.isSelected }?.sdkAccount?.accountUuid == origin }
}
