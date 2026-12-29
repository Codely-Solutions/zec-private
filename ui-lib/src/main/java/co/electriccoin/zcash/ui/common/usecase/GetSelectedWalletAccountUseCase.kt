package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource

class GetSelectedWalletAccountUseCase(
    private val accountDataSource: AccountDataSource
) {
    suspend operator fun invoke() = accountDataSource.getSelectedAccount()

    fun currentOrNull() = accountDataSource.allAccounts.value?.singleOrNull { it.isSelected }

    fun observe() = accountDataSource.selectedAccount
}
