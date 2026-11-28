package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource

class GetSelectedWalletAccountUseCase(
    private val accountDataSource: AccountDataSource
) {
    suspend operator fun invoke() = accountDataSource.getSelectedAccount()

    fun current() = accountDataSource.allAccounts.value?.firstOrNull { it.isSelected }

    fun observe() = accountDataSource.selectedAccount
}
