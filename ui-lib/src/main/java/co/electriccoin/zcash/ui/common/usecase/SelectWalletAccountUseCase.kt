package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount

class SelectWalletAccountUseCase(
    private val accountDataSource: AccountDataSource
) {
    val selectionRevision: Long get() = accountDataSource.selectionRevision

    suspend fun selectIfAllowed(account: WalletAccount, generation: Long, canCommit: () -> Boolean) =
        accountDataSource.selectAccountIfAllowed(account, generation, canCommit)
}
